// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.isolatedhost;

import com.google.common.eventbus.Subscribe;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.util.ArrayList;
import java.util.List;
import net.rptools.maptool.client.events.ChatMessageAdded;
import net.rptools.maptool.events.MapToolEventBus;
import net.rptools.maptool.headless.ChaseFixture;
import net.rptools.maptool.headless.LinkedFixture;
import net.rptools.maptool.headless.RestrictedFixture;
import net.rptools.maptool.headless.RestrictedFog;
import net.rptools.maptool.headless.VanillaFixture;
import net.rptools.maptool.model.TextMessage;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.TextMessageDto;
import net.rptools.maptool.server.proto.TokenUpdateDto;

/** Independent receipt and hosting-GM observations in the generated fixture only. */
final class RestrictedHostEvidence {
    private final List<Message> receipts = new ArrayList<>(150);
    private final Targets targets = new Targets();
    private final String exposureId;
    private final JsonArray schedule;
    private final List<CampaignDto> desktop = new ArrayList<>();
    private final List<TextMessageDto> gmMessages = new ArrayList<>();
    private volatile int presented;

    RestrictedHostEvidence(CampaignDto source, List<CampaignDto> server, List<Message> frames,
            RestrictedFixture.Timeline timeline) {
        exposureId = VanillaFixture.token(LinkedFixture.zone(server.getFirst(), VanillaFixture.MAP_ID),
                RestrictedFixture.PC).getExposedAreaGuid();
        schedule = new Gson().toJsonTree(RestrictedFixture.schedule(timeline)).getAsJsonArray();
        if (schedule.size() != 20 || frames.size() != 150 || server.size() != 151) {
            throw new IllegalStateException("Incomplete restricted host timeline");
        }
        desktop.add(source);
        for (int i = 0; i < frames.size(); i++) {
            var frame = frames.get(i);
            if (frame.hasMessageMsg()) {
                var chat = frame.getMessageMsg().getMessage();
                if (TextMessage.fromDto(chat).isGM()) gmMessages.add(chat);
            }
            desktop.add(project(desktop.getLast(), server.get(i + 1), frame));
        }
        if (gmMessages.size() != 10) throw new IllegalStateException("Unexpected restricted GM audience");
        new MapToolEventBus().getMainEventBus().register(this);
    }

    JsonArray schedule() { return schedule; }

    // Count the server's decoded receipts after the exact-byte check. Neither
    // the proposed schedule nor the final map can prove repeated equal deltas.
    synchronized boolean record(int index, Message message) {
        if (index != receipts.size() || index >= 150) return false;
        if (message.hasUpdateExposedAreaMetaMsg()
                && !exposureId.equals(message.getUpdateExposedAreaMetaMsg().getTokenGuid().getValue())) return false;
        if (!targets.record(message)) return false;
        receipts.add(message);
        return true;
    }

    static final class Targets {
        int encounterState, encounterProperty, masterState, copyState, decoy, turns;

        boolean record(Message message) {
            if (message.hasUpdateInitiativeMsg()) {
                turns++;
                return closed();
            }
            if (!message.hasUpdateTokenPropertyMsg()) return true;
            var delta = message.getUpdateTokenPropertyMsg();
            var map = delta.getZoneGuid();
            var token = delta.getTokenGuid();
            var incoming = ChaseFixture.ACTOR_IDS.get((turns + 1) % 5);
            boolean pc = RestrictedFixture.PC.equals(incoming);
            if (RestrictedFixture.DECOY_ID.equals(token)) {
                decoy++;
                return false;
            }
            if (VanillaFixture.MAP_ID.equals(map) && incoming.equals(token)) {
                if (delta.getProperty() == TokenUpdateDto.setProperty) encounterProperty++;
                else if (!pc && delta.getProperty() == TokenUpdateDto.setState) encounterState++;
                else return false;
            } else if (pc && delta.getProperty() == TokenUpdateDto.setState) {
                if (RestrictedFixture.MASTER_MAP_ID.equals(map) && RestrictedFixture.MASTER_ID.equals(token)) masterState++;
                else if (RestrictedFixture.COPY_MAP_ID.equals(map) && RestrictedFixture.COPY_ID.equals(token)) copyState++;
                else return false;
            } else return false;
            return true;
        }

        boolean closed() {
            int pcTurns = (turns + 4) / 5;
            return turns <= 10 && encounterState == 6 * (turns - pcTurns) && encounterProperty == 3 * turns
                    && masterState == 6 * pcTurns && copyState == 6 * pcTurns && decoy == 0;
        }
    }

    // Server startup creates different exposure GUIDs. A put adopts the wire
    // token's GUID, but both the desktop's other identities and its previous
    // history entries survive. Only the three fog frames change exposure.
    static CampaignDto project(CampaignDto previous, CampaignDto server, Message frame) {
        if (frame.hasExposeFowMsg() || frame.hasUpdateExposedAreaMetaMsg()) {
            return RestrictedFog.apply(previous, frame);
        }
        if (frame.hasMessageMsg() || frame.hasUpdateDataMsg()) return previous;
        var projected = server.toBuilder();
        for (var zone : projected.getZonesBuilderList()) {
            var prior = LinkedFixture.zone(previous, zone.getId());
            zone.setExposedArea(prior.getExposedArea()).clearExposedAreaMeta()
                    .putAllExposedAreaMeta(prior.getExposedAreaMetaMap());
            for (var token : zone.getTokensBuilderList()) {
                if (frame.hasPutTokenMsg() && frame.getPutTokenMsg().getZoneGuid().equals(zone.getId())
                        && frame.getPutTokenMsg().getToken().getId().equals(token.getId())) continue;
                token.setExposedAreaGuid(VanillaFixture.token(prior, token.getId()).getExposedAreaGuid());
            }
        }
        return projected.build();
    }

    // Both channels reach the desktop handler. Only GM should reach the
    // event bus after stock filtering. Roster notices originate locally.
    @Subscribe
    public void onChat(ChatMessageAdded event) {
        if (!"mvp2e-writer".equals(event.message().getSource())) return;
        if (!EventQueue.isDispatchThread() || presented >= gmMessages.size()
                || !gmMessages.get(presented).equals(event.message().toDto())) {
            IsolatedHost.abort("unexpected synthetic GM chat event");
        }
        presented++;
    }

    synchronized void verifyDesktop(CampaignDto actual, int writes) {
        LinkedFixture.assertCampaign(desktop.get(writes), actual);
        if (receipts.size() != writes || !targets.closed() || presented != targets.turns) {
            throw new IllegalStateException("Incomplete synthetic target or GM chat receipts");
        }
    }

    synchronized void counts(JsonObject event, int accepted, int received, int verified, int imported, int reads) {
        var prefix = receipts;
        event.addProperty("encounterStateCount", targets.encounterState);
        event.addProperty("encounterPropertyCount", targets.encounterProperty);
        event.addProperty("masterStateCount", targets.masterState);
        event.addProperty("copyStateCount", targets.copyState);
        event.addProperty("decoyCount", targets.decoy);
        event.addProperty("dataWrites", prefix.stream().filter(Message::hasUpdateDataMsg).count());
        event.addProperty("moveCount", prefix.stream().filter(Message::hasPutTokenMsg).count());
        event.addProperty("nextCount", prefix.stream().filter(Message::hasUpdateInitiativeMsg).count());
        event.addProperty("deltaCount", prefix.stream().filter(Message::hasUpdateTokenPropertyMsg).count());
        event.addProperty("fogCount", prefix.stream().filter(m -> m.hasExposeFowMsg() || m.hasUpdateExposedAreaMetaMsg()).count());
        event.addProperty("chatCount", prefix.stream().filter(Message::hasMessageMsg).count());
        event.addProperty("gmChatCount", presented);
        event.addProperty("importedWrites", imported);
        event.addProperty("wireWrites", accepted);
        event.addProperty("desktopWrites", received);
        event.addProperty("verifiedWrites", verified);
        event.addProperty("getZoneCount", reads);
    }

    void close() {
        new MapToolEventBus().getMainEventBus().unregister(this);
    }
}
