// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.util.List;
import net.rptools.maptool.server.proto.TokenDto;
import net.rptools.maptool.server.proto.ZoneDto;

/** Regression checks for the independent synthetic host and late-join expectations. */
public final class GameplayFixtureTests {
    private GameplayFixtureTests() {}

    public static void main(String[] args) {
        var base = VanillaFixture.initialZone();
        var full = actor(GameplayFixture.expectedZone(base, 1));
        var veto = actor(GameplayFixture.expectedZone(base, 2));
        var reset = actor(GameplayFixture.expectedZone(base, 3));
        var prefix = actor(GameplayFixture.expectedZone(base, 4));
        var done = GameplayFixture.expectedZone(base, 5);
        var effect = actor(base).toBuilder().putProperties("FixtureEffect", "veto-retained").build();
        check(full.getX() == 200 && full.getLastPath().getCellsCount() == 5
                && full.getPropertiesMap().equals(actor(base).getPropertiesMap()));
        check(veto.equals(full.toBuilder().putProperties("FixtureEffect", "veto-retained").build()));
        check(reset.equals(effect) && !reset.hasLastPath());
        var cells = List.of(VanillaFixture.point(0, 0), VanillaFixture.point(1, 0), VanillaFixture.point(2, 0));
        check(prefix.getX() == 100 && prefix.getLastX() == 0 && prefix.getLastY() == 0
                && prefix.getLastPath().getCellsList().equals(cells)
                && prefix.getLastPath().getWaypointsList().equals(List.of(cells.getFirst(), cells.getLast()))
                && prefix.getLastPath().getCellsList().equals(full.getLastPath().getCellsList().subList(0, 3))
                && prefix.toBuilder().setX(0).clearLastPath().build().equals(effect));
        check(actor(done).equals(prefix) && done.getInitiative().getCurrent() == 1
                && done.getInitiative().getRound() == 1);
        for (int frame = 1; frame <= 5; frame++) {
            var after = GameplayFixture.expectedZone(base, frame);
            var command = GameplayFixture.envelope(base, frame);
            check(after.toBuilder().setTokens(0, actor(base)).setInitiative(base.getInitiative()).build().equals(base));
            if (frame < 5) {
                check(command.hasPutTokenMsg() && command.getPutTokenMsg().getToken().equals(actor(after))
                        && command.getPutTokenMsg().getZoneGuid().equals(VanillaFixture.MAP_ID)
                        && after.getInitiative().equals(base.getInitiative()));
            } else {
                check(command.hasUpdateInitiativeMsg() && command.getUpdateInitiativeMsg().getList()
                        .equals(base.getInitiative().toBuilder().setCurrent(1).build()));
            }
        }
        check(GameplayFixture.framesAfterStep(0) == 0 && GameplayFixture.framesAfterStep(1) == 2
                && GameplayFixture.framesAfterStep(2) == 3 && GameplayFixture.framesAfterStep(3) == 4
                && GameplayFixture.framesAfterStep(4) == 5);
        var reversed = base.toBuilder().clearTokens().addTokens(base.getTokens(1)).addTokens(base.getTokens(0)).build();
        VanillaFixture.assertZone(done, GameplayFixture.expectedZone(reversed, 5));
        reject(() -> GameplayFixture.framesAfterStep(5));
        reject(() -> GameplayFixture.envelope(base, 0));
        reject(() -> GameplayFixture.envelope(base, 6));
        reject(() -> GameplayFixture.expectedZone(done, 1));
        reject(() -> VanillaFixture.assertZone(done, done.toBuilder().setTokens(0, veto).build()));
        reject(() -> VanillaFixture.assertZone(done, done.toBuilder().setTokens(0,
                prefix.toBuilder().removeProperties("FixtureEffect")).build()));
        System.out.println("PASS synthetic gameplay frame and history assertions");
    }

    private static TokenDto actor(ZoneDto zone) {
        return VanillaFixture.token(zone, VanillaFixture.FIRST_ID);
    }

    private static void reject(Runnable action) {
        try { action.run(); }
        catch (IllegalStateException expected) { return; }
        throw new AssertionError("Invalid gameplay evidence accepted");
    }

    private static void check(boolean valid) {
        if (!valid) throw new AssertionError("Unexpected gameplay evidence");
    }
}
