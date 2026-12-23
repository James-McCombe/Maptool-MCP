// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.StringValue;
import java.util.HashSet;
import java.util.List;
import net.rptools.maptool.server.proto.*;

/** Socket-free verification of the encounter oracle and preservation checks. */
public final class EncounterFixtureTests {
    public static void main(String[] args) {
        check(args.length == 0, "Unexpected encounter fixture test arguments");
        var baseline = EncounterFixture.initialZone();
        EncounterFixture.assertBaseline(baseline);
        EncounterFixture.assertCampaign(EncounterFixture.initialCampaign(), baseline);
        check(baseline.getTokensCount() == 5 && baseline.getInitiative().getTokensCount() == 5,
                "Five synthetic encounter actors");
        check(baseline.getTopologyTerrain().getPath().getSegmentsCount() > 0, "Synthetic blocking mask");

        var previous = baseline;
        for (int step = 1; step <= EncounterFixture.OPERATION_COUNT; step++) {
            var next = EncounterFixture.expectedZone(baseline, step);
            var envelope = EncounterFixture.envelope(baseline, step);
            var plan = EncounterFixture.turn((step - 1) / 2);
            var beforeActor = VanillaFixture.token(previous, plan.tokenId());
            var afterActor = VanillaFixture.token(next, plan.tokenId());
            if (step % 2 == 1) {
                check(envelope.hasPutTokenMsg() && envelope.getPutTokenMsg().getToken().equals(afterActor)
                        && envelope.getPutTokenMsg().getZoneGuid().equals(VanillaFixture.MAP_ID),
                        "Encounter move envelope");
                check(next.getInitiative().equals(previous.getInitiative()), "Movement preserves initiative");
                check(afterActor.getX() == plan.destinationX() * 50 && afterActor.getY() == plan.destinationY() * 50
                        && afterActor.getLastX() == beforeActor.getX() && afterActor.getLastY() == beforeActor.getY(),
                        "Movement records prior and current position");
                for (String id : EncounterFixture.ACTOR_IDS) {
                    if (id.equals(plan.tokenId())) continue;
                    check(VanillaFixture.token(next, id).equals(VanillaFixture.token(previous, id)),
                            "Movement preserves unrelated actors");
                }
                var restored = afterActor.toBuilder().setX(beforeActor.getX()).setY(beforeActor.getY())
                        .setLastX(beforeActor.getLastX()).setLastY(beforeActor.getLastY()).clearLastPath();
                if (beforeActor.hasLastPath()) restored.setLastPath(beforeActor.getLastPath());
                check(restored.build().equals(beforeActor), "Movement preserves all non-movement actor fields");
            } else {
                check(envelope.hasUpdateInitiativeMsg()
                        && envelope.getUpdateInitiativeMsg().getList().equals(next.getInitiative()),
                        "Encounter Next envelope");
                var turnCount = step / 2;
                check(next.getInitiative().getCurrent() == turnCount % 5
                        && next.getInitiative().getRound() == 1 + turnCount / 5, "Initiative wraps twice");
                check(next.getInitiative().getTokensList().equals(baseline.getInitiative().getTokensList()),
                        "Initiative order and entry state preserved");
                check(next.getTokensList().equals(previous.getTokensList()), "Next preserves every actor");
            }
            check(next.toBuilder().clearTokens().clearInitiative().build().equals(
                    baseline.toBuilder().clearTokens().clearInitiative().build()), "Unrelated map state preserved");
            var occupied = new HashSet<String>();
            for (var token : next.getTokensList()) {
                check(occupied.add(token.getX() + "," + token.getY()), "No shared occupied cell");
            }
            check(!EncounterFixture.zoneSha256(previous).equals(EncounterFixture.zoneSha256(next)),
                    "Every operation changes the map digest");
            previous = next;
        }

        // Independently specified final positions and complete ordered second-round paths.
        int[] finalCells = {4, 2, 4, 2, 10};
        int[] previousCells = {2, 1, 2, 1, 9};
        for (int i = 0; i < 5; i++) {
            var actor = VanillaFixture.token(previous, EncounterFixture.ACTOR_IDS.get(i));
            int row = i * 2;
            var a = VanillaFixture.point(previousCells[i], row);
            var b = VanillaFixture.point(finalCells[i], row);
            var expectedCells = i == 0 || i == 2
                    ? List.of(a, VanillaFixture.point(3, row), b) : List.of(a, b);
            check(actor.getX() == finalCells[i] * 50 && actor.getY() == row * 50
                    && actor.getLastX() == previousCells[i] * 50 && actor.getLastY() == row * 50,
                    "Expected final actor and previous positions");
            check(actor.getLastPath().getPointType() == PathDto.PointType.CELL_POINT
                    && actor.getLastPath().getCellsList().equals(expectedCells)
                    && actor.getLastPath().getWaypointsList().equals(List.of(a, b)), "Expected final path history");
        }
        check(previous.getInitiative().getCurrent() == 0 && previous.getInitiative().getRound() == 3,
                "Expected final round and current entry");
        var finalZone = previous;
        VanillaFixture.assertZone(finalZone, EncounterFixture.expectedZone(EncounterFixture.baselineFor(finalZone), 20));
        rejected(() -> EncounterFixture.assertBaseline(finalZone));
        rejected(() -> EncounterFixture.expectedZone(baseline, -1));
        rejected(() -> EncounterFixture.envelope(baseline, 21));

        var first = finalZone.getTokens(0);
        rejected(() -> VanillaFixture.assertZone(finalZone, finalZone.toBuilder()
                .setTokens(0, first.toBuilder().clearLastPath()).build()));
        rejected(() -> VanillaFixture.assertZone(finalZone, finalZone.toBuilder()
                .setTokens(0, first.toBuilder().setLastX(0)).build()));
        rejected(() -> VanillaFixture.assertZone(finalZone, finalZone.toBuilder()
                .setTokens(4, finalZone.getTokens(4).toBuilder().setNotes(StringValue.of("Changed"))).build()));
        rejected(() -> VanillaFixture.assertZone(finalZone, finalZone.toBuilder()
                .setInitiative(finalZone.getInitiative().toBuilder().setRound(2)).build()));
        rejected(() -> VanillaFixture.assertZone(finalZone, finalZone.toBuilder().clearTopologyTerrain().build()));
        rejected(() -> EncounterFixture.assertBaseline(baseline.toBuilder()
                .setTokens(2, baseline.getTokens(2).toBuilder().setExposedAreaGuid(
                        baseline.getTokens(1).getExposedAreaGuid())).build()));
        System.out.println("PASS synthetic encounter fixture assertions");
    }

    private static void rejected(Runnable assertion) {
        try {
            assertion.run();
        } catch (IllegalStateException expected) {
            return;
        }
        throw new AssertionError("Incorrect encounter fixture evidence was accepted");
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }
}
