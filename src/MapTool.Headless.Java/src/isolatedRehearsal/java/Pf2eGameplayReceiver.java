// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import static net.rptools.maptool.headless.Pf2eTurns.require;

import com.google.protobuf.StringValue;
import java.awt.EventQueue;
import java.util.List;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.walker.astar.PathPreview;
import net.rptools.maptool.headless.NativeTokenDeltas.Effect;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.InitiativeList;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.InitiativeListDto;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.TokenDto;

/** Offline replay of the state-changing ServerMessageHandler branches on three detached maps. */
final class Pf2eGameplayReceiver {
    private final Zone sender;
    private final Campaign detached = new Campaign();
    private final Zone battlefield;
    private CampaignDto expected;
    private int completed;
    private int received;
    private volatile int verifiedStateFrames;

    Pf2eGameplayReceiver(Zone sender, List<Effect> linked) {
        this.sender = sender;
        requireOffline();
        var maps = linked.stream().map(Effect::zone).distinct().toList();
        require(maps.size() == 3 && maps.contains(sender));
        var baseline = CampaignDto.newBuilder();
        for (var map : maps) {
            require(MapTool.getCampaign().getZone(map.getId()) == map && detached.getZone(map.getId()) == null);
            var copy = Zone.fromDto(map.toDto());
            require(copy != map && copy.getId().equals(map.getId()));
            var list = copy.getInitiativeList();
            require(list.toDto().getZoneId().equals(copy.getId().toString()));
            list.setZone(copy);
            detached.putZone(copy);
            // Baseline after native reconstruction. Include all unrelated map
            // fields and both global fog and exposure histories in each comparison.
            baseline.addZones(copy.toDto());
        }
        battlefield = detached.getZone(sender.getId());
        expected = baseline.build();
        verify(0);
    }

    private void requireOffline() {
        IsolatedNetworkGuard.requireMode("offline");
        require(EventQueue.isDispatchThread() && MapTool.getClient() instanceof NativeFixtureClient.Pursuit
                && MapTool.getServer() == null && !MapTool.getClient().getConnection().isAlive()
                && MapTool.getCampaign() != detached && MapTool.getCampaign().getZone(sender.getId()) == sender);
    }

    static void checkOrder(int step, List<Message> frames) {
        require(step >= 0 && step < 20);
        if (step % 2 == 0) {
            require(frames.size() == 1 && frames.getFirst().hasPutTokenMsg());
        } else {
            int deltas = step % 10 == 1 ? 15 : 9;
            require(frames.size() == deltas + 1 && frames.getLast().hasUpdateInitiativeMsg());
            for (int i = 0; i < deltas; i++) require(frames.get(i).hasUpdateTokenPropertyMsg());
        }
    }

    void replay(int step, List<Message> frames, List<Effect> effects, InitiativeListDto next) {
        verify(step);
        checkOrder(step, frames);
        var projection = expected.toBuilder();
        var map = Pf2eTurns.zone(projection, sender.getId().toString());
        if (step % 2 == 0) {
            require(effects == null && next == null);
            var moved = sender.getInitiativeList().getCurrentToken().toDto();
            var target = Pf2eTurns.token(map, moved.getId());
            var projected = put(frames.getFirst(), moved, target.build());
            target.clear().mergeFrom(projected);
        } else {
            require(effects.size() + 1 == frames.size() && next.equals(sender.getInitiativeList().toDto())
                    && next.equals(Pf2eTurns.advance(map.getInitiative())));
            for (int i = 0; i < effects.size(); i++) {
                var effect = effects.get(i);
                Pf2eTurns.project(projection, effect);
                delta(frames.get(i), effect, projection);
            }
            map.setInitiative(next);
            initiative(frames.getLast(), next);
        }
        expected = projection.build();
        received += frames.size();
        completed++;
        verify(step + 1);
    }

    private TokenDto put(Message frame, TokenDto moved, TokenDto before) {
        // ServerMessageHandler.handle(PutTokenMsg) and putToken. A new token
        // would take a separate z-order and reply path, outside this fixture.
        var update = frame.getPutTokenMsg();
        var zone = detached.getZone(GUID.valueOf(update.getZoneGuid()));
        require(zone == battlefield && update.getToken().equals(moved));
        var token = Token.fromDto(update.getToken());
        var prior = zone.getToken(token.getId());
        require(prior != null && prior == zone.getInitiativeList().getCurrentToken()
                && prior != sender.getToken(token.getId()) && prior.toDto().equals(before));
        // Derive only x/y, lastX/lastY and lastPath from the approved movement.
        // Every other field, including wrapper presence, comes from the receiver.
        var route = update.getToken().getLastPath().getCellsList().stream()
                .map(cell -> new PathPreview.Cell(cell.getX(), cell.getY())).toList();
        var projected = NativeMoveToken.moved(before, zone.getGrid(), route);
        require(matchesNativeProjection(moved, projected));
        require(token.toDto().equals(projected));
        zone.putToken(token);
        require(zone.getToken(token.getId()) == token && token.toDto().equals(projected));
        return projected;
    }

    static boolean matchesNativeProjection(TokenDto sent, TokenDto projected) {
        // 1.18.9 Token.fromDto lines 3063-3065 materializes these three absent
        // values as empty strings. Token.toDto lines 3199-3207 then emits them.
        // This is one-way and confined to the wire comparison. Never clear a
        // field on the detached baseline or on the actual native result.
        var decoded = sent.toBuilder();
        if (!sent.hasNotes()) decoded.setNotes(StringValue.of(""));
        if (!sent.hasGmNotes()) decoded.setGmNotes(StringValue.of(""));
        if (!sent.hasGmName()) decoded.setGmName(StringValue.of(""));
        return decoded.build().equals(projected);
    }

    private void delta(Message frame, Effect effect, CampaignDto.Builder projection) {
        var change = frame.getUpdateTokenPropertyMsg();
        var mapId = GUID.valueOf(change.getZoneGuid());
        var tokenId = GUID.valueOf(change.getTokenGuid());
        var update = Token.Update.valueOf(change.getProperty().name());
        require(Pf2eTurns.matches(effect, mapId, tokenId, update, change.getValuesList()));
        var zone = detached.getZone(mapId);
        require(zone != null && zone != effect.zone() && MapTool.getCampaign().getZone(mapId) == effect.zone());
        var token = zone.getToken(tokenId);
        require(token != null && token != effect.token());
        token.updateProperty(zone, update, change.getValuesList());
        var target = Pf2eTurns.zone(projection, change.getZoneGuid());
        require(zone.getToken(tokenId) == token
                && token.toDto().equals(Pf2eTurns.token(target, change.getTokenGuid()).build()));
    }

    static void checkList(Message frame, InitiativeListDto next) {
        var update = frame.getUpdateInitiativeMsg();
        require(frame.hasUpdateInitiativeMsg() && update.hasList() && !update.hasOwnerPermission()
                && update.getList().equals(next));
    }

    private void initiative(Message frame, InitiativeListDto next) {
        checkList(frame, next);
        var active = sender.getInitiativeList();
        var list = InitiativeList.fromDto(frame.getUpdateInitiativeMsg().getList());
        // ServerMessageHandler resolves the list via MapTool.getCampaign().
        // Check that lookup, then bind only the new list to the detached owner.
        var resolved = list.getZone();
        require(resolved == sender && detached.getZone(resolved.getId()) == battlefield);
        list.setZone(battlefield);
        battlefield.setInitiativeList(list);
        require(list.getZone() == battlefield && battlefield.getInitiativeList() == list
                && sender.getInitiativeList() == active && active.getZone() == sender && list.toDto().equals(next));
    }

    void verify(int steps) {
        requireOffline();
        require(completed == steps && received <= 122 && (steps != 20 || received == 122)
                && detached.getZones().size() == 3);
        for (var map : expected.getZonesList()) {
            var zone = detached.getZone(GUID.valueOf(map.getId()));
            require(zone != null && zone != MapTool.getCampaign().getZone(zone.getId())
                    && zone.getInitiativeList().getZone() == zone && map.equals(zone.toDto()));
        }
        // Publish only after all three maps match, including on a partial run.
        verifiedStateFrames = received;
    }

    int verifiedStateFrames() { return verifiedStateFrames; }
}
