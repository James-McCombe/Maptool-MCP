// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.Rectangle;
import java.awt.geom.Area;
import java.util.HashSet;
import java.util.List;
import net.rptools.maptool.server.Mapper;
import net.rptools.maptool.server.proto.*;

/** Socket-free checks of the pursuit oracle, model preservation and scenario isolation. */
public final class ChaseFixtureTests {
    public static void main(String[] args) {
        check(args.length == 0, "Unexpected pursuit fixture test arguments");
        var baseline = ChaseFixture.initialZone();
        ChaseFixture.assertBaseline(baseline);
        VanillaFixture.assertCampaign(ChaseFixture.initialCampaign(), baseline);
        check(baseline.getInitiative().getRound() == 2 && baseline.getInitiative().getCurrent() == 0,
                "Expected starting initiative state");
        check(baseline.getTokensCount() == 5 && baseline.getInitiative().getTokensCount() == 5,
                "Expected five pursuit actors");
        int[][] initialCells = {{14, 5}, {20, 15}, {14, 23}, {3, 16}, {2, 18}};
        for (int i = 0; i < ChaseFixture.ACTOR_IDS.size(); i++) {
            var token = VanillaFixture.token(baseline, ChaseFixture.ACTOR_IDS.get(i));
            check(token.getX() == initialCells[i][0] * 50 && token.getY() == initialCells[i][1] * 50
                    && !token.hasLastPath(), "Expected initial token position with no movement history");
        }
        var mask = new Area(new Rectangle(755, 55, 490, 590));
        mask.add(new Area(new Rectangle(755, 905, 490, 490)));
        check(baseline.getTopologyTerrain().equals(Mapper.map(mask)), "Expected two independent blocking regions");

        var previous = baseline;
        for (int step = 1; step <= ChaseFixture.OPERATION_COUNT; step++) {
            var next = ChaseFixture.expectedZone(baseline, step);
            var envelope = ChaseFixture.envelope(baseline, step);
            var plan = ChaseFixture.turn((step - 1) / 2);
            var beforeActor = VanillaFixture.token(previous, plan.tokenId());
            var afterActor = VanillaFixture.token(next, plan.tokenId());
            if (step % 2 == 1) {
                check(envelope.hasPutTokenMsg() && envelope.getPutTokenMsg().getToken().equals(afterActor)
                        && envelope.getPutTokenMsg().getZoneGuid().equals(VanillaFixture.MAP_ID),
                        "Exact pursuit movement envelope");
                check(beforeActor.getId().equals(previous.getInitiative().getTokens(
                        previous.getInitiative().getCurrent()).getTokenId()), "Movement follows initiative order");
                check(next.getInitiative().equals(previous.getInitiative()), "Movement preserves initiative");
                check(afterActor.getLastX() == beforeActor.getX() && afterActor.getLastY() == beforeActor.getY()
                        && afterActor.getX() == plan.destination().getX() * 50
                        && afterActor.getY() == plan.destination().getY() * 50, "Movement records position and previous position");
                var path = afterActor.getLastPath();
                check(path.getPointType() == PathDto.PointType.CELL_POINT && path.getCellsList().equals(plan.cells())
                        && path.getWaypointsList().equals(List.of(plan.start(), plan.destination())),
                        "Movement preserves complete route and waypoint order");
                checkRoute(plan, mask);
                for (String id : ChaseFixture.ACTOR_IDS) {
                    if (id.equals(plan.tokenId())) continue;
                    check(VanillaFixture.token(next, id).equals(VanillaFixture.token(previous, id)),
                            "Movement preserves unrelated actors");
                }
                var restored = afterActor.toBuilder().setX(beforeActor.getX()).setY(beforeActor.getY())
                        .setLastX(beforeActor.getLastX()).setLastY(beforeActor.getLastY()).clearLastPath();
                if (beforeActor.hasLastPath()) restored.setLastPath(beforeActor.getLastPath());
                check(restored.build().equals(beforeActor), "Movement preserves all other actor fields");
            } else {
                check(envelope.hasUpdateInitiativeMsg()
                        && envelope.getUpdateInitiativeMsg().getList().equals(next.getInitiative()),
                        "Exact pursuit Next envelope");
                int turns = step / 2;
                check(next.getInitiative().getRound() == 2 + turns / 5
                        && next.getInitiative().getCurrent() == turns % 5, "Expected two initiative wraps");
                check(next.getInitiative().getTokensList().equals(baseline.getInitiative().getTokensList())
                        && next.getTokensList().equals(previous.getTokensList()), "Next preserves all entry and actor fields");
            }
            check(next.toBuilder().clearTokens().clearInitiative().build().equals(
                    baseline.toBuilder().clearTokens().clearInitiative().build()), "Unrelated map state preserved");
            var occupied = new HashSet<String>();
            for (var token : next.getTokensList()) {
                check(occupied.add(token.getX() + "," + token.getY()), "No shared occupied endpoint");
            }
            check(!VanillaFixture.zoneSha256(previous).equals(VanillaFixture.zoneSha256(next)),
                    "Each approved write changes authoritative map digest");
            previous = next;
        }

        var finalZone = previous;
        check(finalZone.getInitiative().getCurrent() == 0 && finalZone.getInitiative().getRound() == 4,
                "Expected final round and current entry");
        int[][] finalCells = {{23, 14}, {25, 10}, {18, 15}, {13, 15}, {12, 16}};
        int[][] lastCells = {{15, 13}, {25, 15}, {14, 18}, {8, 16}, {7, 17}};
        for (int i = 0; i < ChaseFixture.ACTOR_IDS.size(); i++) {
            var token = VanillaFixture.token(finalZone, ChaseFixture.ACTOR_IDS.get(i));
            check(token.getX() == finalCells[i][0] * 50 && token.getY() == finalCells[i][1] * 50
                    && token.getLastX() == lastCells[i][0] * 50 && token.getLastY() == lastCells[i][1] * 50,
                    "Expected final and preceding actor positions from the independent path trace");
        }
        var hero = VanillaFixture.token(finalZone, ChaseFixture.ACTOR_IDS.get(1));
        check(hero.getX() == 25 * 50 && hero.getY() == 10 * 50 && hero.getLastX() == 25 * 50
                && hero.getLastY() == 15 * 50, "Lead hero turns north in second round");
        VanillaFixture.assertZone(finalZone, ChaseFixture.expectedZone(ChaseFixture.baselineFor(finalZone), 20));

        rejected(() -> ChaseFixture.assertBaseline(EncounterFixture.initialZone()));
        rejected(() -> EncounterFixture.assertBaseline(baseline));
        rejected(() -> ChaseFixture.assertBaseline(finalZone));
        rejected(() -> ChaseFixture.expectedZone(baseline, -1));
        rejected(() -> ChaseFixture.envelope(baseline, 21));
        rejected(() -> ChaseFixture.assertBaseline(baseline.toBuilder().setTokens(4,
                baseline.getTokens(4).toBuilder().setExposedAreaGuid(baseline.getTokens(0).getExposedAreaGuid())).build()));
        var actor = VanillaFixture.token(finalZone, ChaseFixture.ACTOR_IDS.getFirst());
        rejected(() -> VanillaFixture.assertZone(finalZone, finalZone.toBuilder()
                .setTokens(0, actor.toBuilder().clearLastPath()).build()));
        rejected(() -> VanillaFixture.assertZone(finalZone, finalZone.toBuilder()
                .setTokens(0, actor.toBuilder().setLastX(actor.getLastX() - 50)).build()));
        rejected(() -> VanillaFixture.assertZone(finalZone, finalZone.toBuilder().clearTopologyTerrain().build()));
        rejected(() -> VanillaFixture.assertZone(finalZone, finalZone.toBuilder()
                .setInitiative(finalZone.getInitiative().toBuilder().setRound(3)).build()));
        System.out.println("PASS synthetic pursuit fixture assertions");
    }

    private static void checkRoute(ChaseFixture.Turn plan, Area mask) {
        int diagonals = 0;
        int straight = 0;
        for (int index = 0; index < plan.cells().size(); index++) {
            var cell = plan.cells().get(index);
            check(!mask.contains(cell.getX() * 50 + 25, cell.getY() * 50 + 25), "Path cell is inside a blocker");
            if (index > 0) {
                var prior = plan.cells().get(index - 1);
                int dx = Math.abs(cell.getX() - prior.getX());
                int dy = Math.abs(cell.getY() - prior.getY());
                check(dx <= 1 && dy <= 1 && dx + dy > 0, "Route does not consist of adjacent cells");
                if (dx == 1 && dy == 1) diagonals++;
                else straight++;
            }
        }
        check(straight + diagonals > 0 && 5 * (straight + diagonals + diagonals / 2) == plan.budgetUnits(),
                "Unexpected alternating-diagonal movement cost");
    }

    private static void rejected(Runnable assertion) {
        try { assertion.run(); }
        catch (IllegalStateException expected) { return; }
        throw new AssertionError("Incorrect pursuit fixture evidence was accepted");
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }
}
