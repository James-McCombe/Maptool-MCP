// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import net.rptools.maptool.server.proto.*;

/** Socket-free verification of the synthetic turn effect order and complete DTO preservation. */
public final class FrameworkPursuitFixtureTests {
    public static void main(String[] args) {
        check(args.length == 0);
        var baseline = ChaseFixture.initialZone();
        check(FrameworkPursuitFixture.framesAfterStep(0) == 0);
        check(FrameworkPursuitFixture.expectedZone(baseline, 0).equals(baseline));
        var previous = baseline;
        for (int turn = 0; turn < 10; turn++) {
            int moveFrame = turn * 3 + 1;
            int deltaFrame = moveFrame + 1;
            int nextFrame = deltaFrame + 1;
            check(FrameworkPursuitFixture.framesAfterStep(turn * 2 + 1) == moveFrame);
            check(FrameworkPursuitFixture.framesAfterStep(turn * 2 + 2) == nextFrame);

            var move = FrameworkPursuitFixture.envelope(baseline, moveFrame).getPutTokenMsg();
            var moved = FrameworkPursuitFixture.expectedZone(baseline, moveFrame);
            String actorId = ChaseFixture.ACTOR_IDS.get(turn % 5);
            var planned = VanillaFixture.token(ChaseFixture.expectedZone(baseline, turn * 2 + 1), actorId);
            var actor = VanillaFixture.token(previous, actorId);
            var movedActor = actor.toBuilder().setX(planned.getX()).setY(planned.getY())
                    .setLastX(planned.getLastX()).setLastY(planned.getLastY()).setLastPath(planned.getLastPath()).build();
            check(move.getZoneGuid().equals(VanillaFixture.MAP_ID) && move.getToken().equals(movedActor));
            check(moved.equals(replace(previous, movedActor)));

            String incoming = ChaseFixture.ACTOR_IDS.get((turn + 1) % 5);
            var deltaEnvelope = FrameworkPursuitFixture.envelope(baseline, deltaFrame);
            check(deltaEnvelope.hasUpdateTokenPropertyMsg());
            var delta = deltaEnvelope.getUpdateTokenPropertyMsg();
            check(delta.getZoneGuid().equals(VanillaFixture.MAP_ID) && delta.getTokenGuid().equals(incoming));
            check(delta.getValuesCount() == 2);
            var changed = VanillaFixture.token(moved, incoming).toBuilder();
            if (turn < 5) {
                check(delta.getProperty() == TokenUpdateDto.setProperty
                        && delta.getValues(0).equals(TokenPropertyValueDto.newBuilder().setStringValue("FixtureCounter").build())
                        && delta.getValues(1).equals(TokenPropertyValueDto.newBuilder().setStringValue("ready").build()));
                check(!changed.containsProperties("FixtureCounter"));
                changed.putProperties("FixtureCounter", "ready");
            } else {
                check(delta.getProperty() == TokenUpdateDto.setState
                        && delta.getValues(0).equals(TokenPropertyValueDto.newBuilder().setStringValue("FixtureAlert").build())
                        && delta.getValues(1).equals(TokenPropertyValueDto.newBuilder().setBoolValue(true).build()));
                check(!changed.containsState("FixtureAlert"));
                changed.putState("FixtureAlert", TokenDto.State.newBuilder().setBoolValue(true).build());
            }
            var effected = FrameworkPursuitFixture.expectedZone(baseline, deltaFrame);
            check(effected.equals(replace(moved, changed.build())));
            var next = FrameworkPursuitFixture.envelope(baseline, nextFrame).getUpdateInitiativeMsg().getList();
            check(next.equals(effected.getInitiative().toBuilder()
                    .setCurrent((turn + 1) % 5).setRound(2 + (turn + 1) / 5).build()));
            var advanced = FrameworkPursuitFixture.expectedZone(baseline, nextFrame);
            check(advanced.equals(effected.toBuilder().setInitiative(next).build()));
            previous = advanced;
        }

        var finalZone = previous;
        var vanilla = ChaseFixture.expectedZone(baseline, 20);
        for (var actor : finalZone.getTokensList()) {
            check(actor.getPropertiesOrThrow("FixtureCounter").equals("ready")
                    && actor.getStateOrThrow("FixtureAlert").equals(TokenDto.State.newBuilder().setBoolValue(true).build()));
            check(actor.toBuilder().removeProperties("FixtureCounter").removeState("FixtureAlert").build()
                    .equals(VanillaFixture.token(vanilla, actor.getId())));
        }
        VanillaFixture.assertZone(finalZone, FrameworkPursuitFixture.expectedZone(ChaseFixture.baselineFor(finalZone), 30));
        check(!VanillaFixture.zoneSha256(vanilla).equals(VanillaFixture.zoneSha256(finalZone)));
        rejected(() -> FrameworkPursuitFixture.expectedZone(baseline, -1));
        rejected(() -> FrameworkPursuitFixture.expectedZone(baseline, 31));
        rejected(() -> FrameworkPursuitFixture.expectedZone(finalZone, 0));
        rejected(() -> FrameworkPursuitFixture.envelope(baseline, 0));
        rejected(() -> FrameworkPursuitFixture.envelope(baseline, 31));
        rejected(() -> FrameworkPursuitFixture.framesAfterStep(-1));
        rejected(() -> FrameworkPursuitFixture.framesAfterStep(21));
        System.out.println("PASS synthetic framework pursuit fixture");
    }

    private static ZoneDto replace(ZoneDto zone, TokenDto token) {
        return zone.toBuilder().setTokens(zone.getTokensList().indexOf(VanillaFixture.token(zone, token.getId())), token).build();
    }

    private static void rejected(Runnable operation) {
        try { operation.run(); }
        catch (IllegalStateException expected) { return; }
        throw new AssertionError("Unexpected framework pursuit fixture acceptance");
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected framework pursuit fixture state");
    }
}
