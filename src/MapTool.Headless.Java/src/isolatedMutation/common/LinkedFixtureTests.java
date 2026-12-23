// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.util.List;
import net.rptools.maptool.server.proto.*;

/** Detached checks of exact all-map, ordered frame and startup-value expectations. */
public final class LinkedFixtureTests {
    public static void main(String[] args) {
        check(args.length == 0);
        var baseline = LinkedFixture.initialCampaign();
        LinkedFixture.assertBaseline(baseline);
        check(baseline.getZonesCount() == 3 && LinkedFixture.framesAfterStep(0) == 0
                && LinkedFixture.framesAfterStep(1) == 1 && LinkedFixture.framesAfterStep(2) == 6);
        var mainMap = zone(baseline, VanillaFixture.MAP_ID);
        var masterMap = zone(baseline, LinkedFixture.MASTER_MAP_ID);
        var copyMap = zone(baseline, LinkedFixture.COPY_MAP_ID);
        check(mainMap.getTokensCount() == 5 && masterMap.getTokensCount() == 1 && copyMap.getTokensCount() == 2);
        check(VanillaFixture.token(mainMap, LinkedFixture.INCOMING_ID).getTokenType().equals("PC"));

        var previous = baseline;
        var mapsInWriteOrder = List.of(VanillaFixture.MAP_ID, VanillaFixture.MAP_ID, VanillaFixture.MAP_ID,
                LinkedFixture.MASTER_MAP_ID, LinkedFixture.COPY_MAP_ID, VanillaFixture.MAP_ID);
        var ids = List.of(LinkedFixture.INCOMING_ID, LinkedFixture.INCOMING_ID, LinkedFixture.MASTER_ID, LinkedFixture.COPY_ID);
        var updates = List.of(TokenUpdateDto.setProperty, TokenUpdateDto.setState, TokenUpdateDto.setProperty, TokenUpdateDto.setState);
        for (int frame = 1; frame <= LinkedFixture.FRAME_COUNT; frame++) {
            var next = LinkedFixture.expectedCampaign(baseline, frame);
            var message = LinkedFixture.envelope(baseline, frame);
            String changedMap = mapsInWriteOrder.get(frame - 1);
            for (String map : LinkedFixture.MAP_IDS) {
                check(zone(previous, map).equals(zone(next, map)) == !changedMap.equals(map));
            }
            check(previous.toBuilder().clearZones().build().equals(next.toBuilder().clearZones().build()));
            if (frame == 1) {
                check(message.hasPutTokenMsg() && message.getPutTokenMsg().getZoneGuid().equals(changedMap));
                var actor = message.getPutTokenMsg().getToken();
                check(actor.equals(VanillaFixture.token(zone(next, changedMap), ChaseFixture.ACTOR_IDS.getFirst())));
                check(actor.getX() == 750 && actor.getY() == 650 && actor.getLastX() == 700 && actor.getLastY() == 250
                        && actor.getLastPath().getCellsList().equals(ChaseFixture.turn(0).cells()));
            } else if (frame == 6) {
                check(message.hasUpdateInitiativeMsg() && message.getUpdateInitiativeMsg().getList()
                        .equals(zone(next, changedMap).getInitiative()));
                check(zone(next, changedMap).getInitiative().getCurrent() == 1
                        && zone(next, changedMap).getInitiative().getRound() == 2
                        && zone(next, changedMap).getTokensList().equals(zone(previous, changedMap).getTokensList()));
            } else {
                var update = message.getUpdateTokenPropertyMsg();
                int index = frame - 2;
                check(update.getZoneGuid().equals(changedMap) && update.getTokenGuid().equals(ids.get(index))
                        && update.getProperty() == updates.get(index) && update.getValuesCount() == 2);
                var pre = VanillaFixture.token(zone(previous, changedMap), ids.get(index));
                var current = VanillaFixture.token(zone(next, changedMap), ids.get(index));
                var expected = pre.toBuilder();
                if (index == 0 || index == 2) {
                    check(update.getValues(0).getStringValue().equals(LinkedFixture.PROPERTY)
                            && update.getValues(1).getStringValue().equals(LinkedFixture.VALUE));
                    expected.putProperties(LinkedFixture.PROPERTY, LinkedFixture.VALUE);
                } else {
                    check(update.getValues(0).getStringValue().equals(LinkedFixture.STATE)
                            && update.getValues(1).getBoolValue() == (index == 1));
                    if (index == 1) expected.putState(LinkedFixture.STATE,
                            TokenDto.State.newBuilder().setBoolValue(true).build());
                    else expected.removeState(LinkedFixture.STATE);
                }
                check(current.equals(expected.build()));
            }
            check(VanillaFixture.token(zone(next, LinkedFixture.COPY_MAP_ID), LinkedFixture.DECOY_ID)
                    .equals(VanillaFixture.token(copyMap, LinkedFixture.DECOY_ID)));
            previous = next;
        }
        var end = previous;
        LinkedFixture.assertCampaign(end, LinkedFixture.expectedCampaign(LinkedFixture.baselineFor(end), 6));
        LinkedFixture.assertCampaign(end, end.toBuilder().clearZones().addAllZones(end.getZonesList().reversed()).build());
        rejected(() -> LinkedFixture.assertBaseline(end));
        rejected(() -> LinkedFixture.expectedCampaign(baseline, 7));
        rejected(() -> LinkedFixture.envelope(baseline, 0));
        rejected(() -> LinkedFixture.assertCampaign(end, end.toBuilder().removeZones(2).build()));
        rejected(() -> LinkedFixture.assertCampaign(end, end.toBuilder().setZones(2, copyMap).build()));
        rejected(() -> LinkedFixture.assertCampaign(end, end.toBuilder().setZones(1, masterMap).build()));
        rejected(() -> LinkedFixture.assertBaseline(baseline.toBuilder().setZones(1, masterMap.toBuilder().setTokens(0,
                masterMap.getTokens(0).toBuilder().setExposedAreaGuid(mainMap.getTokens(0).getExposedAreaGuid()))).build()));

        for (int writes = 0; writes <= LinkedFixture.DATA_COUNT; writes++) {
            var data = LinkedFixture.data(writes);
            LinkedFixture.assertData(data, writes);
            var reordered = data.toBuilder().setData(0, data.getData(0).toBuilder().clearValues()
                    .addAllValues(data.getData(0).getValuesList().reversed())).build();
            LinkedFixture.assertData(reordered, writes);
            check(LinkedFixture.digest(reordered).equals(LinkedFixture.digest(writes)));
        }
        check(!LinkedFixture.digest(0).equals(LinkedFixture.digest(1)) && !LinkedFixture.digest(1).equals(LinkedFixture.digest(2)));
        LinkedFixture.assertUpdate(LinkedFixture.update(1).toByteArray(), 1);
        LinkedFixture.assertUpdate(LinkedFixture.update(2).toByteArray(), 2);
        rejected(() -> LinkedFixture.assertUpdate(LinkedFixture.update(1).toByteArray(), 2));
        rejected(() -> LinkedFixture.assertData(LinkedFixture.data(1), 2));
        var data = LinkedFixture.data(2);
        rejected(() -> LinkedFixture.assertData(data.toBuilder().setData(0, data.getData(0).toBuilder()
                .addValues(data.getData(0).getValues(0))).build(), 2));
        check(!LinkedFixture.assetKey().equals(CombinedFixture.assetKey()));
        System.out.println("PASS linked synthetic campaign and datastore fixture");
    }

    private static ZoneDto zone(CampaignDto campaign, String id) { return LinkedFixture.zone(campaign, id); }

    private static void rejected(Runnable action) {
        try { action.run(); }
        catch (IllegalStateException expected) { return; }
        throw new AssertionError("Unexpected linked fixture allowance");
    }

    private static void check(boolean valid) {
        if (!valid) throw new AssertionError("Unexpected linked fixture state");
    }
}
