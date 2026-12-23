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
import net.rptools.maptool.server.proto.drawing.IntPointDto;

/** Detached synthetic pursuit oracle. Its approved routes are literal test data. */
public final class ChaseFixture {
    public static final int TURN_COUNT = 10;
    public static final int OPERATION_COUNT = 2 * TURN_COUNT;
    public static final List<String> ACTOR_IDS = EncounterFixture.ACTOR_IDS;
    private static final List<String> EXPOSURE_IDS = List.of(
            "A0000000000000000000000000000005", "A0000000000000000000000000000006",
            "A000000000000000000000000000000A", "A000000000000000000000000000000B",
            "A000000000000000000000000000000C");
    private static final List<String> NAMES = List.of(
            "Fast pursuer", "Lead hero", "Pursuer 2", "Pursuer 3", "Pursuer 4");
    private static final int CELL_SIZE = 50;

    private ChaseFixture() {}

    // Ordered cells of the independently checked endpoint preview for each turn.
    private static final int[][] ROUTES = {
        {14,5, 14,6, 14,7, 14,8, 14,9, 14,10, 14,11, 14,12, 15,13},
        {20,15, 21,15, 22,15, 23,15, 24,15, 25,15},
        {14,23, 14,22, 14,21, 14,20, 14,19, 14,18},
        {3,16, 4,16, 5,16, 6,16, 7,16, 8,16},
        {2,18, 3,18, 4,18, 5,17, 6,17, 7,17},
        {15,13, 16,13, 17,13, 18,13, 19,13, 20,14, 21,14, 22,14, 23,14},
        {25,15, 25,14, 25,13, 25,12, 25,11, 25,10},
        {14,18, 15,17, 16,17, 17,16, 18,15},
        {8,16, 9,16, 10,16, 11,15, 12,15, 13,15},
        {7,17, 8,17, 9,17, 10,16, 11,16, 12,16}
    };

    public record Turn(String tokenId, int budgetUnits, List<IntPointDto> cells) {
        public IntPointDto start() { return cells.getFirst(); }
        public IntPointDto destination() { return cells.getLast(); }
    }

    public static Turn turn(int index) {
        VanillaFixture.require(index >= 0 && index < TURN_COUNT, "Chase turn out of range");
        int actor = index % ACTOR_IDS.size();
        var route = ROUTES[index];
        var cells = new java.util.ArrayList<IntPointDto>();
        for (int i = 0; i < route.length; i += 2) {
            cells.add(VanillaFixture.point(route[i], route[i + 1]));
        }
        return new Turn(ACTOR_IDS.get(actor), actor == 0 ? 40 : 25, List.copyOf(cells));
    }

    public static ZoneDto initialZone() {
        // Two synthetic movement-blocking rectangles separated by a five-cell passage.
        var mask = new Area(new Rectangle(15 * CELL_SIZE + 5, CELL_SIZE + 5,
                10 * CELL_SIZE - 10, 12 * CELL_SIZE - 10));
        mask.add(new Area(new Rectangle(15 * CELL_SIZE + 5, 18 * CELL_SIZE + 5,
                10 * CELL_SIZE - 10, 10 * CELL_SIZE - 10)));
        var zone = VanillaFixture.initialZone().toBuilder().clearTokens()
                .setName("Synthetic pursuit map").setTopologyTerrain(Mapper.map(mask));
        var initiative = zone.getInitiative().toBuilder().clearTokens().setRound(2);
        for (int i = 0; i < ACTOR_IDS.size(); i++) {
            var plan = turn(i);
            zone.addTokens(VanillaFixture.actor(plan.tokenId(), EXPOSURE_IDS.get(i), NAMES.get(i),
                    plan.start().getX() * CELL_SIZE, plan.start().getY() * CELL_SIZE, i + 1));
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

    public static ZoneDto baselineFor(ZoneDto observed) {
        var expected = initialZone().toBuilder();
        var exposureIds = new HashSet<String>();
        for (int i = 0; i < ACTOR_IDS.size(); i++) {
            String exposure = VanillaFixture.token(observed, ACTOR_IDS.get(i)).getExposedAreaGuid();
            VanillaFixture.require(VanillaFixture.canonicalGuid(exposure) && exposureIds.add(exposure),
                    "Expected distinct canonical chase exposure GUIDs");
            expected.setTokens(i, expected.getTokens(i).toBuilder().setExposedAreaGuid(exposure));
        }
        return expected.build();
    }

    public static void assertBaseline(ZoneDto observed) {
        VanillaFixture.assertZone(baselineFor(observed), observed);
    }

    /** Expected complete model after the given number of individually armed native writes. */
    public static ZoneDto expectedZone(ZoneDto baseline, int completedOperations) {
        assertBaseline(baseline);
        VanillaFixture.require(completedOperations >= 0 && completedOperations <= OPERATION_COUNT,
                "Chase operation count out of range");
        var zone = baseline.toBuilder();
        for (int operation = 1; operation <= completedOperations; operation++) {
            int turnIndex = (operation - 1) / 2;
            if (operation % 2 == 1) {
                var plan = turn(turnIndex);
                var path = PathDto.newBuilder().setPointType(PathDto.PointType.CELL_POINT)
                        .addAllCells(plan.cells()).addWaypoints(plan.start()).addWaypoints(plan.destination());
                var token = VanillaFixture.token(zone.build(), plan.tokenId());
                VanillaFixture.require(token.getX() == plan.start().getX() * CELL_SIZE
                        && token.getY() == plan.start().getY() * CELL_SIZE, "Chase route start mismatch");
                int actor = zone.getTokensList().indexOf(token);
                zone.setTokens(actor, token.toBuilder()
                        .setLastX(token.getX()).setLastY(token.getY())
                        .setX(plan.destination().getX() * CELL_SIZE).setY(plan.destination().getY() * CELL_SIZE)
                        .setLastPath(path));
            } else {
                int turns = turnIndex + 1;
                zone.setInitiative(zone.getInitiative().toBuilder()
                        .setCurrent(turns % ACTOR_IDS.size()).setRound(2 + turns / ACTOR_IDS.size()));
            }
        }
        return zone.build();
    }

    public static Message envelope(ZoneDto baseline, int operation) {
        VanillaFixture.require(operation >= 1 && operation <= OPERATION_COUNT, "Chase operation out of range");
        var after = expectedZone(baseline, operation);
        if (operation % 2 == 1) {
            var plan = turn((operation - 1) / 2);
            return Message.newBuilder().setPutTokenMsg(PutTokenMsg.newBuilder()
                    .setZoneGuid(VanillaFixture.MAP_ID).setToken(VanillaFixture.token(after, plan.tokenId()))).build();
        }
        return Message.newBuilder().setUpdateInitiativeMsg(UpdateInitiativeMsg.newBuilder()
                .setList(after.getInitiative())).build();
    }
}
