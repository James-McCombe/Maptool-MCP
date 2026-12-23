// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import net.rptools.maptool.server.proto.*;

/** Independent complete DTO and wire oracle for the synthetic pursuit with turn-begin effects. */
public final class FrameworkPursuitFixture {
    public static final int OPERATION_COUNT = ChaseFixture.OPERATION_COUNT;
    public static final int FRAME_COUNT = 3 * ChaseFixture.TURN_COUNT;
    public static final String PROPERTY = "FixtureCounter";
    public static final String VALUE = "ready";
    public static final String STATE = "FixtureAlert";

    private FrameworkPursuitFixture() {}

    public static int framesAfterStep(int step) {
        VanillaFixture.require(step >= 0 && step <= OPERATION_COUNT, "Framework pursuit step out of range");
        return step + step / 2;
    }

    /** Frame numbering starts at 1: move, incoming actor delta, then initiative per turn. */
    public static ZoneDto expectedZone(ZoneDto baseline, int frame) {
        VanillaFixture.require(frame >= 0 && frame <= FRAME_COUNT, "Framework pursuit frame out of range");
        // Chase independently supplies all movement paths, initiative transitions and exposure identities.
        int vanillaSteps = frame - (frame + 1) / 3;
        var zone = ChaseFixture.expectedZone(baseline, vanillaSteps).toBuilder();
        int deltas = (frame + 1) / 3;
        for (int delta = 1; delta <= deltas; delta++) {
            String id = incomingActor(delta);
            var token = VanillaFixture.token(zone.build(), id);
            int index = zone.getTokensList().indexOf(token);
            var changed = token.toBuilder();
            if (delta <= ChaseFixture.ACTOR_IDS.size()) changed.putProperties(PROPERTY, VALUE);
            else changed.putState(STATE, TokenDto.State.newBuilder().setBoolValue(true).build());
            zone.setTokens(index, changed);
        }
        return zone.build();
    }

    public static Message envelope(ZoneDto baseline, int frame) {
        VanillaFixture.require(frame >= 1 && frame <= FRAME_COUNT, "Framework pursuit frame out of range");
        var after = expectedZone(baseline, frame);
        return switch (frame % 3) {
            case 1 -> Message.newBuilder().setPutTokenMsg(PutTokenMsg.newBuilder()
                    .setZoneGuid(VanillaFixture.MAP_ID)
                    .setToken(VanillaFixture.token(after, ChaseFixture.turn((frame - 1) / 3).tokenId()))).build();
            case 2 -> deltaEnvelope((frame + 1) / 3);
            default -> Message.newBuilder().setUpdateInitiativeMsg(UpdateInitiativeMsg.newBuilder()
                    .setList(after.getInitiative())).build();
        };
    }

    private static String incomingActor(int delta) {
        return ChaseFixture.ACTOR_IDS.get(delta % ChaseFixture.ACTOR_IDS.size());
    }

    private static Message deltaEnvelope(int delta) {
        boolean property = delta <= ChaseFixture.ACTOR_IDS.size();
        return Message.newBuilder().setUpdateTokenPropertyMsg(UpdateTokenPropertyMsg.newBuilder()
                .setZoneGuid(VanillaFixture.MAP_ID).setTokenGuid(incomingActor(delta))
                .setProperty(property ? TokenUpdateDto.setProperty : TokenUpdateDto.setState)
                .addValues(TokenPropertyValueDto.newBuilder().setStringValue(property ? PROPERTY : STATE))
                .addValues(property ? TokenPropertyValueDto.newBuilder().setStringValue(VALUE)
                        : TokenPropertyValueDto.newBuilder().setBoolValue(true))).build();
    }
}
