// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.util.Arrays;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.ServerPolicyDto;
import net.rptools.maptool.server.proto.WalkerMetricDto;
import net.rptools.maptool.server.proto.ZoneDto;

/** Only permits the independent synthetic pursuit oracle's ordered frames. */
final class IsolatedChaseTransport extends IsolatedEncounterTransport {
    IsolatedChaseTransport(Connection delegate, String username, IsolatedEncounterClient.Report report) {
        super(delegate, username, report, ChaseFixture.OPERATION_COUNT, ChaseFixture.OPERATION_COUNT);
    }

    @Override protected ZoneDto fixtureBaseline(ZoneDto observed) {
        return ChaseFixture.baselineFor(observed);
    }

    @Override protected ZoneDto fixtureZone(ZoneDto baseline, int frame) {
        return ChaseFixture.expectedZone(baseline, frame);
    }

    @Override protected Message fixtureEnvelope(ZoneDto baseline, int frame) {
        return ChaseFixture.envelope(baseline, frame);
    }

    @Override protected WalkerMetricDto fixtureMovementMetric() {
        return WalkerMetricDto.ONE_TWO_ONE;
    }

    @Override protected boolean validServerPolicy(ServerPolicyDto policy) {
        return super.validServerPolicy(policy) && !policy.getVblBlocksMove();
    }

    @Override protected void checkOutgoingApplication(byte[] bytes, Message message) {
        // The parent verifies exact decoded content. Also reject noncanonical byte
        // representations before the independently armed host sees the frame.
        require(Arrays.equals(bytes, message.toByteArray()));
        super.checkOutgoingApplication(message);
    }
}
