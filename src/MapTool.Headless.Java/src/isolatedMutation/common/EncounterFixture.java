// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.StringValue;
import java.awt.Rectangle;
import java.awt.geom.Area;
import java.util.HashSet;
import java.util.List;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.server.Mapper;
import net.rptools.maptool.server.proto.*;

/** Independent, deterministic oracle for the five-token synthetic two-round trial. */
public final class EncounterFixture {
    public static final String TARGET_ID = "A0000000000000000000000000000009";
    public static final List<String> ACTOR_IDS = List.of(
            VanillaFixture.FIRST_ID, VanillaFixture.SECOND_ID,
            "A0000000000000000000000000000007", "A0000000000000000000000000000008", TARGET_ID);
    public static final int TURN_COUNT = 10;
    public static final int OPERATION_COUNT = 2 * TURN_COUNT;
    public static final int BLOCKED_X = -1;
    public static final int BLOCKED_Y = 0;

    private static final List<String> EXPOSURE_IDS = List.of(
            "A0000000000000000000000000000005", "A0000000000000000000000000000006",
            "A000000000000000000000000000000A", "A000000000000000000000000000000B",
            "A000000000000000000000000000000C");
    private static final List<Integer> BUDGET_CELLS = List.of(2, 1, 2, 1, 1);
    private static final int CELL_SIZE = 50;

    private EncounterFixture() {}

    public record Turn(String tokenId, int startX, int startY, int destinationX, int destinationY,
                       int budgetCells, String targetId) {}

    /** Fixed horizontal one- or two-cell plans. Coordinates are cell indices. */
    public static Turn turn(int index) {
        VanillaFixture.require(index >= 0 && index < TURN_COUNT, "Encounter turn out of range");
        int actor = index % ACTOR_IDS.size();
        int completedRounds = index / ACTOR_IDS.size();
        int budget = BUDGET_CELLS.get(actor);
        int startX = (actor == ACTOR_IDS.size() - 1 ? 8 : 0) + completedRounds * budget;
        int row = 2 * actor;
        String id = ACTOR_IDS.get(actor);
        return new Turn(id, startX, row, startX + budget, row, budget,
                id.equals(TARGET_ID) ? VanillaFixture.FIRST_ID : TARGET_ID);
    }

    public static ZoneDto initialZone() {
        // Block the center of cell (-1, 0). All ten approved routes are disjoint
        // horizontal segments in positive cells and remain clear of this MBL.
        var blocked = Mapper.map(new Area(new Rectangle(-40, 10, 30, 30)));
        var zone = VanillaFixture.initialZone().toBuilder().clearTokens().setTopologyTerrain(blocked);
        var initiative = zone.getInitiative().toBuilder().clearTokens();
        for (int i = 0; i < ACTOR_IDS.size(); i++) {
            var plan = turn(i);
            String name = plan.tokenId().equals(TARGET_ID) ? "Target" : "Pursuer " + (i + 1);
            zone.addTokens(VanillaFixture.actor(plan.tokenId(), EXPOSURE_IDS.get(i), name,
                    plan.startX() * CELL_SIZE, plan.startY() * CELL_SIZE, i + 1));
            initiative.addTokens(TokenInitiativeDto.newBuilder().setTokenId(plan.tokenId())
                    .setState(StringValue.of(Integer.toString(17 - i))));
        }
        return zone.setInitiative(initiative).build();
    }

    public static CampaignDto initialCampaign() {
        return VanillaFixture.initialCampaign().toBuilder().setZones(0, initialZone()).build();
    }

    public static Campaign createCampaign() {
        return VanillaFixture.createCampaign(initialCampaign());
    }

    /** Bind the five native exposure IDs generated during the stock server copy. */
    public static ZoneDto baselineFor(ZoneDto observed) {
        var expected = initialZone().toBuilder();
        var exposureIds = new HashSet<String>();
        for (int i = 0; i < ACTOR_IDS.size(); i++) {
            String exposure = VanillaFixture.token(observed, ACTOR_IDS.get(i)).getExposedAreaGuid();
            VanillaFixture.require(VanillaFixture.canonicalGuid(exposure) && exposureIds.add(exposure),
                    "Expected distinct canonical encounter exposure GUIDs");
            expected.setTokens(i, expected.getTokens(i).toBuilder().setExposedAreaGuid(exposure));
        }
        return expected.build();
    }

    public static void assertBaseline(ZoneDto observed) {
        VanillaFixture.assertZone(baselineFor(observed), observed);
    }

    public static void assertCampaign(CampaignDto campaign, ZoneDto expectedZone) {
        VanillaFixture.assertCampaign(campaign, expectedZone);
    }

    /** Apply exactly the first completedOperations planned writes to a verified baseline.
     *  This uses fixed arithmetic and literal protobuf fields, independent of the
     *  adapter's walker, movement DTO construction and initiative advancement code. */
    public static ZoneDto expectedZone(ZoneDto baseline, int completedOperations) {
        assertBaseline(baseline);
        VanillaFixture.require(completedOperations >= 0 && completedOperations <= OPERATION_COUNT,
                "Encounter operation count out of range");
        var zone = baseline.toBuilder();
        for (int step = 1; step <= completedOperations; step++) {
            int turnIndex = (step - 1) / 2;
            if (step % 2 == 1) {
                var plan = turn(turnIndex);
                var path = PathDto.newBuilder().setPointType(PathDto.PointType.CELL_POINT);
                for (int x = plan.startX(); x <= plan.destinationX(); x++) {
                    path.addCells(VanillaFixture.point(x, plan.startY()));
                }
                path.addWaypoints(VanillaFixture.point(plan.startX(), plan.startY()));
                path.addWaypoints(VanillaFixture.point(plan.destinationX(), plan.destinationY()));
                for (int i = 0; i < zone.getTokensCount(); i++) {
                    var token = zone.getTokens(i);
                    if (plan.tokenId().equals(token.getId())) {
                        zone.setTokens(i, token.toBuilder()
                                .setLastX(plan.startX() * CELL_SIZE).setLastY(plan.startY() * CELL_SIZE)
                                .setX(plan.destinationX() * CELL_SIZE).setY(plan.destinationY() * CELL_SIZE)
                                .setLastPath(path));
                    }
                }
            } else {
                int turns = turnIndex + 1;
                zone.setInitiative(zone.getInitiative().toBuilder()
                        .setCurrent(turns % ACTOR_IDS.size()).setRound(1 + turns / ACTOR_IDS.size()));
            }
        }
        return zone.build();
    }

    /** Exact expected native wire message for one ordered operation, indexed from 1. */
    public static Message envelope(ZoneDto baseline, int step) {
        VanillaFixture.require(step >= 1 && step <= OPERATION_COUNT, "Encounter operation out of range");
        var after = expectedZone(baseline, step);
        if (step % 2 == 1) {
            var plan = turn((step - 1) / 2);
            return Message.newBuilder().setPutTokenMsg(PutTokenMsg.newBuilder()
                    .setZoneGuid(VanillaFixture.MAP_ID).setToken(VanillaFixture.token(after, plan.tokenId()))).build();
        }
        return Message.newBuilder().setUpdateInitiativeMsg(UpdateInitiativeMsg.newBuilder()
                .setList(after.getInitiative())).build();
    }

    public static String zoneSha256(ZoneDto zone) {
        return VanillaFixture.zoneSha256(zone);
    }
}
