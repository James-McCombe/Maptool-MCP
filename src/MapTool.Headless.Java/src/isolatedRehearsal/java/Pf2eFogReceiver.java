// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import static net.rptools.maptool.headless.Pf2eTurns.require;

import com.google.protobuf.InvalidProtocolBufferException;
import java.awt.EventQueue;
import java.awt.geom.Area;
import java.util.List;
import java.util.Set;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.ExposedAreaMetaData;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.server.Mapper;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.Message;

/**
 * Socket-free fog-only recipient. The packed model never becomes the acting client.
 * Replay the two ServerMessageHandler model calls on the EDT in native frame order.
 */
final class Pf2eFogReceiver {
    private final Campaign packed;
    private final Zone zone;
    private final GUID tokenId;
    private final GUID exposureId;
    private final ExposedAreaMetaData tokenHistory;
    private final Area senderRawGlobal;
    private final Area senderDecodedGlobal;
    private final Area packedRawGlobal;
    private final Area packedDecodedGlobal;
    private CampaignDto expected;
    private volatile int count;
    private volatile int globalMatches;
    private volatile int historyMatches;
    private volatile int globalProjectionMatches;
    private volatile int globalBaselineOnlyMatches;
    private volatile int globalDecodeOnlyMatches;
    private volatile int historyWireMatches;

    Pf2eFogReceiver(Campaign packed, Zone sender) {
        IsolatedNetworkGuard.requireMode("offline");
        this.packed = packed;
        zone = packed.getZone(sender.getId());
        require(zone != null && zone != sender && packed != MapTool.getCampaign()
                && MapTool.getCampaign().getZone(sender.getId()) == sender);
        // InitiativeList.getZone lazily resolves through the acting campaign.
        // Resolve the detached actor directly from its own zone's token index.
        var initiative = zone.getInitiativeList().toDto();
        require(initiative.equals(sender.getInitiativeList().toDto()) && initiative.getTokensCount() == 5);
        var actor = zone.getToken(GUID.valueOf(initiative.getTokens(1).getTokenId()));
        require(actor != null && actor.getType() == Token.Type.PC);
        tokenId = actor.getId();
        exposureId = actor.getExposedAreaGUID();
        require(!tokenId.equals(exposureId) && actor != sender.getToken(tokenId)
                && exposureId.equals(sender.getToken(tokenId).getExposedAreaGUID()));
        tokenHistory = zone.getExposedAreaMetaData().get(tokenId);
        require(tokenHistory != null && tokenHistory == zone.getExposedAreaMetaData().get(exposureId));
        // The acting sender was reconstructed from the original packed model.
        // The pinned Mapper can change coordinates and contour segmentation.
        require(Pf2eFog.equalAreas(sender.getExposedArea(), Mapper.map(Mapper.map(zone.getExposedArea()))));
        senderRawGlobal = new Area(sender.getExposedArea());
        senderDecodedGlobal = new Area(sender.getExposedArea());
        packedRawGlobal = new Area(zone.getExposedArea());
        packedDecodedGlobal = new Area(zone.getExposedArea());
        expected = packed.toDto();
    }

    int count() { return count; }
    int globalMatches() { return globalMatches; }
    int historyMatches() { return historyMatches; }
    int globalProjectionMatches() { return globalProjectionMatches; }
    int globalBaselineOnlyMatches() { return globalBaselineOnlyMatches; }
    int globalDecodeOnlyMatches() { return globalDecodeOnlyMatches; }
    int historyWireMatches() { return historyWireMatches; }

    void replay(Zone sender, Token actor, List<Message> frames, Area rawPath, Area rawEnd) {
        IsolatedNetworkGuard.requireMode("offline");
        require(EventQueue.isDispatchThread() && MapTool.getClient() instanceof NativeFixtureClient.Pursuit
                && MapTool.getServer() == null && !MapTool.getClient().getConnection().isAlive()
                && !MapTool.getServerPolicy().isUseIndividualFOW() && packed != MapTool.getCampaign()
                && MapTool.getCampaign().getZone(zone.getId()) == sender && sender.getToken(tokenId) == actor
                && exposureId.equals(actor.getExposedAreaGUID()) && zone.getVisionType() == Zone.VisionType.NIGHT
                && frames.size() == 3 && (count == 0 || count == 3));
        for (int i = 0; i < frames.size(); i++) checkTarget(frames.get(i), i, zone.getId(), tokenId, exposureId);
        var rawAreas = List.of(rawPath, rawEnd);
        var wireAreas = List.of(frames.getFirst().getExposeFowMsg().getArea(),
                frames.getLast().getExposeFowMsg().getArea());
        var senderHistory = sender.getExposedAreaMetaData().get(exposureId).getExposedAreaHistory();
        var wireHistory = frames.get(1).getUpdateExposedAreaMetaMsg().getArea();
        require(wireHistory.equals(Mapper.map(senderHistory)));

        // Replay every cumulative combination of the original and round-tripped
        // baseline with the local and wire-decoded operands. The two actual
        // model shapes must independently match their native operation sequences.
        for (int i = 0; i < rawAreas.size(); i++)
            require(wireAreas.get(i).equals(Mapper.map(rawAreas.get(i))) && !rawAreas.get(i).isEmpty());
        for (int i = 0; i < rawAreas.size(); i++) {
            var raw = rawAreas.get(i);
            var decoded = Mapper.map(wireAreas.get(i));
            senderRawGlobal.add(raw);
            senderDecodedGlobal.add(decoded);
            packedRawGlobal.add(raw);
            packedDecodedGlobal.add(decoded);
        }
        require(Pf2eFog.equalAreas(senderRawGlobal, sender.getExposedArea()));
        for (int i = 0; i < frames.size(); i++) {
            try {
                var received = Message.parseFrom(frames.get(i).toByteArray());
                require(received.equals(frames.get(i)));
                apply(received, i);
            } catch (InvalidProtocolBufferException invalid) {
                throw new IllegalStateException("Invalid offline fog frame");
            }
        }
        require(Pf2eFog.equalAreas(packedDecodedGlobal, zone.getExposedArea()));
        globalProjectionMatches++;
        var receivedHistory = zone.getExposedAreaMetaData().get(exposureId).getExposedAreaHistory();
        require(Pf2eFog.equalAreas(receivedHistory, Mapper.map(wireHistory)));
        historyWireMatches++;
        // Control comparisons vary only one of the two native representation
        // changes, keeping both comparisons cumulative across the PC moves.
        if (Pf2eFog.equalAreas(senderRawGlobal, packedRawGlobal)) globalBaselineOnlyMatches++;
        if (Pf2eFog.equalAreas(senderRawGlobal, senderDecodedGlobal)) globalDecodeOnlyMatches++;
        if (Pf2eFog.equalAreas(zone.getExposedArea(), sender.getExposedArea())) globalMatches++;
        if (Pf2eFog.equalAreas(receivedHistory, senderHistory)) historyMatches++;
    }

    private void apply(Message frame, int ordinal) {
        require(expected.equals(packed.toDto()) && zone.getExposedAreaMetaData().get(tokenId) == tokenHistory);
        var result = expected.toBuilder();
        var projected = Pf2eTurns.zone(result, zone.getId().toString());
        checkTarget(frame, ordinal, zone.getId(), tokenId, exposureId);
        if (ordinal == 1) {
            // ServerMessageHandler.handle(UpdateExposedAreaMetaMsg) replaces the
            // addressed entry. Never mutate the token-key copy of the old object.
            var update = frame.getUpdateExposedAreaMetaMsg();
            var previous = zone.getExposedAreaMetaData().get(exposureId);
            require(previous != null && (previous == tokenHistory) == (count == 1));
            projected.putExposedAreaMeta(exposureId.toString(), Mapper.map(Mapper.map(update.getArea())));
            zone.setExposedAreaMetaData(GUID.valueOf(update.getTokenGuid().getValue()),
                    new ExposedAreaMetaData(Mapper.map(update.getArea())));
            require(zone.getExposedAreaMetaData().get(exposureId) != previous);
        } else {
            // ServerMessageHandler.handle(ExposeFowMsg) applies the decoded area
            // with the addressed selection. The confirmed policy uses shared fog.
            var expose = frame.getExposeFowMsg();
            var combined = new Area(zone.getExposedArea());
            var decoded = Mapper.map(expose.getArea());
            require(!decoded.isEmpty());
            combined.add(decoded);
            projected.setExposedArea(Mapper.map(combined));
            zone.exposeArea(Mapper.map(expose.getArea()), Set.of(GUID.valueOf(expose.getTokenGuid(0))));
        }
        expected = result.build();
        require(expected.equals(packed.toDto()) && zone.getExposedAreaMetaData().get(tokenId) == tokenHistory);
        count++;
    }

    static void checkTarget(Message frame, int ordinal, GUID map, GUID token, GUID exposure) {
        require(!token.equals(exposure) && ordinal >= 0 && ordinal <= 2);
        if (ordinal == 1) {
            var update = frame.getUpdateExposedAreaMetaMsg();
            require(frame.hasUpdateExposedAreaMetaMsg() && update.hasArea() && update.hasTokenGuid()
                    && update.getZoneGuid().equals(map.toString())
                    && update.getTokenGuid().getValue().equals(exposure.toString()));
        } else {
            var expose = frame.getExposeFowMsg();
            require(frame.hasExposeFowMsg() && expose.hasArea() && expose.getZoneGuid().equals(map.toString())
                    && expose.getTokenGuidList().equals(List.of(token.toString())));
        }
    }

    void verify() {
        require(count == 6 && expected.equals(packed.toDto())
                && globalProjectionMatches == 2 && historyWireMatches == 2
                && zone.getExposedAreaMetaData().get(tokenId) == tokenHistory
                && zone.getExposedAreaMetaData().get(exposureId) != tokenHistory);
    }
}
