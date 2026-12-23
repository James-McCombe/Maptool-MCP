// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.StringValue;
import java.awt.Rectangle;
import java.awt.geom.Area;
import java.util.List;
import net.rptools.maptool.model.TextMessage;
import net.rptools.maptool.server.Mapper;
import net.rptools.maptool.server.ServerPolicy;
import net.rptools.maptool.server.proto.*;
import net.rptools.maptool.server.proto.drawing.AreaDto;

/** Socket-free receiver and native chat audience checks for the generated fixture. */
public final class RestrictedFogChatTests {
    public static void main(String[] args) {
        IsolatedNetworkGuard.requireMode("offline");
        check(args.length == 0);
        fog();
        chat();
        System.out.println("PASS restricted synthetic fog and chat projection");
    }

    private static void fog() {
        var baseline = RestrictedFog.configure(LinkedFixture.initialCampaign());
        var zone = LinkedFixture.zone(baseline, VanillaFixture.MAP_ID);
        var pc = VanillaFixture.token(zone, LinkedFixture.INCOMING_ID);
        var decoy = VanillaFixture.token(zone, ChaseFixture.ACTOR_IDS.getFirst());
        check(zone.getHasFog() && pc.getHasSight() && pc.getOwnerListList().equals(List.of(RestrictedChat.WRITER)));
        var policy = new ServerPolicy();
        RestrictedFog.configurePolicy(policy);
        check(RestrictedFog.validPolicy(policy));
        policy.setUseIndividualFOW(true);
        check(!RestrictedFog.validPolicy(policy));

        var moved = ChaseFixture.envelope(ChaseFixture.initialZone(), 3).getPutTokenMsg().getToken();
        var movedPc = pc.toBuilder().setX(moved.getX()).setY(moved.getY())
                .setLastX(moved.getLastX()).setLastY(moved.getLastY()).setLastPath(moved.getLastPath());
        int index = zone.getTokensList().indexOf(pc);
        var movedCampaign = baseline.toBuilder().setZones(0, zone.toBuilder().setTokens(index, movedPc)).build();
        var geometry = RestrictedFog.envelopes(movedCampaign, pc.getId());
        check(geometry.size() == 3 && geometry.getFirst().getExposeFowMsg().getArea()
                .equals(Mapper.map(new Area(new Rectangle(925, 675, 450, 200))))
                && geometry.getLast().getExposeFowMsg().getArea()
                .equals(Mapper.map(new Area(new Rectangle(1175, 675, 200, 200)))));

        var untouched = area(-400, -400);
        zone = zone.toBuilder().putExposedAreaMeta(decoy.getExposedAreaGuid(), untouched).build();
        baseline = baseline.toBuilder().setZones(0, zone).build();
        var path = area(1000, 800);
        var exposure = Message.newBuilder().setExposeFowMsg(ExposeFowMsg.newBuilder()
                .setZoneGuid(zone.getId()).setArea(path).addTokenGuid(pc.getId())).build();
        var history = Message.newBuilder().setUpdateExposedAreaMetaMsg(UpdateExposedAreaMetaMsg.newBuilder()
                .setZoneGuid(zone.getId()).setTokenGuid(StringValue.of(pc.getExposedAreaGuid())).setArea(path)).build();
        var afterExpose = RestrictedFog.apply(baseline, exposure);
        var projected = LinkedFixture.zone(afterExpose, zone.getId());
        var accumulated = Mapper.map(zone.getExposedArea());
        accumulated.add(Mapper.map(path));
        check(projected.equals(zone.toBuilder().setExposedArea(Mapper.map(accumulated)).build()));
        var afterHistory = RestrictedFog.apply(afterExpose, history);
        var updated = LinkedFixture.zone(afterHistory, zone.getId());
        check(updated.equals(projected.toBuilder().putExposedAreaMeta(pc.getExposedAreaGuid(), path).build()));
        check(afterHistory.getZones(1).equals(baseline.getZones(1))
                && afterHistory.getZones(2).equals(baseline.getZones(2))
                && updated.getExposedAreaMetaMap().get(decoy.getExposedAreaGuid()).equals(untouched));
        check(RestrictedFog.evidence(exposure, 0, pc.getId()).get("type").equals("exposeLastPath"));
        var historyEvidence = RestrictedFog.evidence(history, 1, pc.getId());
        check(historyEvidence.get("type").equals("replaceExposureMetadata")
                && historyEvidence.get("exposureId").equals(pc.getExposedAreaGuid()));
        rejected(() -> RestrictedFog.evidence(history.toBuilder().setUpdateExposedAreaMetaMsg(
                history.getUpdateExposedAreaMetaMsg().toBuilder().setTokenGuid(StringValue.of("invalid"))).build(),
                1, pc.getId()));
        rejected(() -> RestrictedFog.evidence(history.toBuilder().setUpdateExposedAreaMetaMsg(
                history.getUpdateExposedAreaMetaMsg().toBuilder().setTokenGuid(StringValue.of(pc.getId()))).build(),
                1, pc.getId()));
        check(RestrictedFog.evidence(exposure, 2, pc.getId()).get("type").equals("exposeFinal"));
        var source = zone;
        rejected(() -> RestrictedFog.receive(source, exposure.toBuilder()
                .setExposeFowMsg(exposure.getExposeFowMsg().toBuilder().addTokenGuid(decoy.getId())).build()));
        rejected(() -> RestrictedFog.receive(source, history.toBuilder().setUpdateExposedAreaMetaMsg(
                history.getUpdateExposedAreaMetaMsg().toBuilder().setTokenGuid(StringValue.of(pc.getId()))).build()));
        rejected(() -> RestrictedFog.receive(source, exposure.toBuilder().setExposeFowMsg(
                exposure.getExposeFowMsg().toBuilder().setArea(Mapper.map(new Area()))).build()));
    }

    private static void chat() {
        String actor = LinkedFixture.INCOMING_ID;
        var frames = RestrictedChat.envelopes(actor);
        check(frames.size() == 2);
        for (int i = 0; i < frames.size(); i++) {
            var text = TextMessage.fromDto(frames.get(i).getMessageMsg().getMessage());
            RestrictedChat.verify(text, actor, i);
            check(RestrictedChat.visible(text, true) == (i == 1)
                    && RestrictedChat.visible(text, false) == (i == 0));
            check(RestrictedChat.evidence(frames.get(i)).get("audience").equals(i == 0 ? "NOTGM" : "GM"));
        }
        var gm = TextMessage.fromDto(frames.getLast().getMessageMsg().getMessage());
        rejected(() -> RestrictedChat.verify(gm, actor, 0));
        rejected(() -> RestrictedChat.verify(new TextMessage(TextMessage.Channel.GM, null, "wrong",
                gm.getMessage(), null), actor, 1));
        rejected(() -> RestrictedChat.verify(new TextMessage(TextMessage.Channel.GM, "extra", gm.getSource(),
                gm.getMessage(), null), actor, 1));
        rejected(() -> RestrictedChat.verify(new TextMessage(TextMessage.Channel.GM, null, gm.getSource(),
                gm.getMessage(), List.of("unexpected")), actor, 1));
        rejected(() -> RestrictedChat.verify(gm, ChaseFixture.ACTOR_IDS.getFirst(), 1));
    }

    private static AreaDto area(int x, int y) { return Mapper.map(new Area(new Rectangle(x, y, 50, 50))); }
    private static void check(boolean valid) { if (!valid) throw new AssertionError("Restricted fog/chat check failed"); }
    private static void rejected(Runnable action) {
        try { action.run(); } catch (IllegalStateException expected) { return; }
        throw new AssertionError("Expected rejected restricted fog/chat effect");
    }
}
