// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.StringValue;
import java.util.List;
import net.rptools.maptool.server.proto.*;
import net.rptools.maptool.server.proto.drawing.IntPointDto;

/** Socket-free checks of fixture expectations, including intentional negative observations. */
public final class VanillaFixtureTests {
    public static void main(String[] args) {
        if (args.length != 0) throw new IllegalArgumentException("Unexpected fixture test arguments");
        run();
        System.out.println("PASS synthetic vanilla fixture assertions");
    }

    public static void run() {
        var baseline = VanillaFixture.initialZone();
        VanillaFixture.assertBaseline(baseline);
        VanillaFixture.assertCampaign(VanillaFixture.initialCampaign(), baseline);
        var next = VanillaFixture.expectedNext(baseline);
        var moved = VanillaFixture.expectedMoved(baseline);
        var first = VanillaFixture.token(baseline, VanillaFixture.FIRST_ID);
        var second = VanillaFixture.token(baseline, VanillaFixture.SECOND_ID);
        var finalToken = VanillaFixture.token(moved, VanillaFixture.SECOND_ID);
        check(next.getInitiative().getCurrent() == 1 && next.getInitiative().getRound() == 1,
                "Expected one initiative advance without round wrap");
        check(next.getInitiative().getTokensList().equals(baseline.getInitiative().getTokensList()),
                "Initiative entry order and state preserved");
        check(next.getTokensList().equals(baseline.getTokensList()), "Next leaves both tokens unchanged");
        check(moved.getInitiative().equals(next.getInitiative()), "Movement leaves initiative unchanged");
        check(VanillaFixture.token(moved, VanillaFixture.FIRST_ID).equals(first), "Unrelated token unchanged");
        check(finalToken.getX() == 200 && finalToken.getY() == 100 && finalToken.getLastX() == 100
                && finalToken.getLastY() == 100, "Current and preceding pixel positions");
        check(finalToken.getLastPath().getPointType() == PathDto.PointType.CELL_POINT
                && finalToken.getLastPath().getCellsList().equals(List.of(point(2, 2), point(3, 2), point(4, 2)))
                && finalToken.getLastPath().getWaypointsList().equals(List.of(point(2, 2), point(4, 2))),
                "Complete ordered native path and waypoints");
        check(finalToken.toBuilder().setX(second.getX()).setY(second.getY())
                .setLastX(second.getLastX()).setLastY(second.getLastY()).clearLastPath().build().equals(second),
                "All other moved token fields unchanged");
        check(VanillaFixture.nextEnvelope(baseline).equals(Message.newBuilder().setUpdateInitiativeMsg(
                UpdateInitiativeMsg.newBuilder().setList(next.getInitiative())).build()), "Exact Next envelope");
        check(VanillaFixture.moveEnvelope(baseline).equals(Message.newBuilder().setPutTokenMsg(
                PutTokenMsg.newBuilder().setZoneGuid(VanillaFixture.MAP_ID).setToken(finalToken)).build()),
                "Exact move envelope");

        // The native server-start copy generates these GUIDs. All subsequent comparisons
        // bind their exact values, and fresh-join reconstruction accepts only that known variation.
        var copied = baseline.toBuilder()
                .setTokens(0, first.toBuilder().setExposedAreaGuid("B0000000000000000000000000000001"))
                .setTokens(1, second.toBuilder().setExposedAreaGuid("B0000000000000000000000000000002")).build();
        VanillaFixture.assertBaseline(copied);
        var copiedFinal = VanillaFixture.expectedMoved(copied);
        VanillaFixture.assertZone(copiedFinal, VanillaFixture.expectedMoved(VanillaFixture.baselineFor(copiedFinal)));
        rejected(() -> VanillaFixture.assertZone(moved, copiedFinal));

        var reversed = moved.toBuilder().clearTokens().addTokens(finalToken).addTokens(first).build();
        VanillaFixture.assertZone(moved, reversed);
        check(VanillaFixture.zoneSha256(moved).equals(VanillaFixture.zoneSha256(reversed)),
                "Only token-map iteration order is canonicalized");
        check(!VanillaFixture.zoneSha256(copiedFinal).equals(VanillaFixture.zoneSha256(moved)),
                "Digest binds generated exposure identities");

        for (var wrongNext : List.of(baseline,
                next.toBuilder().setInitiative(next.getInitiative().toBuilder().setRound(2)).build(),
                next.toBuilder().setInitiative(next.getInitiative().toBuilder().clearTokens()
                        .addTokens(next.getInitiative().getTokens(1)).addTokens(next.getInitiative().getTokens(0))).build(),
                next.toBuilder().setInitiative(next.getInitiative().toBuilder().setTokens(0,
                        next.getInitiative().getTokens(0).toBuilder().setHolding(true))).build(),
                next.toBuilder().setTokens(0, first.toBuilder().setX(50)).build())) {
            rejected(() -> VanillaFixture.assertZone(next, wrongNext));
            check(!VanillaFixture.zoneSha256(next).equals(VanillaFixture.zoneSha256(wrongNext)),
                    "Digest binds Next and all unrelated state");
        }

        // Correct destination alone cannot certify movement or the preservation of other state.
        for (var wrongToken : List.of(
                finalToken.toBuilder().clearLastPath().build(),
                finalToken.toBuilder().setLastX(0).build(),
                finalToken.toBuilder().setX(150).build(),
                finalToken.toBuilder().setLastPath(finalToken.getLastPath().toBuilder().clearCells()
                        .addCells(point(2, 2)).addCells(point(4, 2))).build(),
                finalToken.toBuilder().setLastPath(finalToken.getLastPath().toBuilder().clearWaypoints()
                        .addWaypoints(point(4, 2)).addWaypoints(point(2, 2))).build(),
                finalToken.toBuilder().setAnchorX(0).build(),
                finalToken.toBuilder().setNotes(StringValue.of("Changed unrelated note")).build())) {
            var wrong = moved.toBuilder().setTokens(1, wrongToken).build();
            rejected(() -> VanillaFixture.assertZone(moved, wrong));
            check(!VanillaFixture.zoneSha256(moved).equals(VanillaFixture.zoneSha256(wrong)),
                    "Digest binds movement, ordered history and unrelated token fields");
        }
        rejected(() -> VanillaFixture.assertZone(moved, moved.toBuilder().setTokens(0,
                first.toBuilder().setX(100)).build()));
        rejected(() -> VanillaFixture.assertZone(moved, moved.toBuilder().setInitiative(baseline.getInitiative()).build()));
        rejected(() -> VanillaFixture.assertZone(moved, moved.toBuilder().setHasFog(true).build()));

        rejected(() -> VanillaFixture.assertBaseline(baseline.toBuilder().setHasFog(true).build()));
        rejected(() -> VanillaFixture.assertBaseline(baseline.toBuilder().addTokens(first).build()));
        rejected(() -> VanillaFixture.assertBaseline(baseline.toBuilder().removeTokens(1).build()));
        rejected(() -> VanillaFixture.assertBaseline(baseline.toBuilder().setTokens(1, second.toBuilder()
                .setExposedAreaGuid(first.getExposedAreaGuid())).build()));
        rejected(() -> VanillaFixture.expectedNext(next));
        rejected(() -> VanillaFixture.expectedMoved(moved));
        rejected(() -> VanillaFixture.assertCampaign(VanillaFixture.initialCampaign().toBuilder()
                .setProperties(VanillaFixture.initialCampaign().getProperties().toBuilder()
                        .setInitiativePanelButtonsDisabled(true)).build(), baseline));
    }

    private static IntPointDto point(int x, int y) {
        return IntPointDto.newBuilder().setX(x).setY(y).build();
    }

    private static void rejected(Runnable assertion) {
        try {
            assertion.run();
        } catch (IllegalStateException expected) {
            return;
        }
        throw new AssertionError("Incorrect fixture evidence was accepted");
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }
}
