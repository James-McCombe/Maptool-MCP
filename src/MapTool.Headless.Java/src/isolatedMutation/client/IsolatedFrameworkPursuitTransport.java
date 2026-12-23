// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.util.Arrays;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.ServerPolicyDto;
import net.rptools.maptool.server.proto.WalkerMetricDto;
import net.rptools.maptool.server.proto.ZoneDto;

/** Only the exact literal fixture's move and ordered delta/initiative groups may leave the writer. */
final class IsolatedFrameworkPursuitTransport extends IsolatedEncounterTransport {
    IsolatedFrameworkPursuitTransport(Connection delegate, String username, IsolatedEncounterClient.Report report) {
        super(delegate, username, report, FrameworkPursuitFixture.OPERATION_COUNT, FrameworkPursuitFixture.FRAME_COUNT);
    }

    @Override protected int framesAfterStep(int completedOperations) {
        return FrameworkPursuitFixture.framesAfterStep(completedOperations);
    }

    @Override protected ZoneDto fixtureBaseline(ZoneDto observed) {
        return ChaseFixture.baselineFor(observed);
    }

    @Override protected ZoneDto fixtureZone(ZoneDto baseline, int frame) {
        return FrameworkPursuitFixture.expectedZone(baseline, frame);
    }

    @Override protected Message fixtureEnvelope(ZoneDto baseline, int frame) {
        return FrameworkPursuitFixture.envelope(baseline, frame);
    }

    @Override protected WalkerMetricDto fixtureMovementMetric() {
        return WalkerMetricDto.ONE_TWO_ONE;
    }

    @Override protected boolean validServerPolicy(ServerPolicyDto policy) {
        return super.validServerPolicy(policy) && !policy.getVblBlocksMove();
    }

    @Override protected void checkOutgoingApplication(byte[] bytes, Message message) {
        require(Arrays.equals(bytes, message.toByteArray()));
        super.checkOutgoingApplication(message);
    }
}
