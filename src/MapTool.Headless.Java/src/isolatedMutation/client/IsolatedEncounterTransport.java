// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.io.IOException;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.server.proto.*;

/** Independent client-side restriction for the isolated encounter and callback fixtures.
 * The supervisor separately grants the exact host-side writes before each MCP call. */
sealed class IsolatedEncounterTransport extends IsolatedFixtureTransport
        permits IsolatedGameplayTransport, IsolatedChaseTransport, IsolatedFrameworkPursuitTransport {
    private final IsolatedEncounterClient.Report report;
    private final int operationCount;
    private final ZoneDto[] expected;
    private final Message[] envelopes;
    private int initiativeBroadcasts;
    private int observedFrame;
    private volatile int reads, completedOperations, initiativeWrites, movementWrites, deltaWrites;

    IsolatedEncounterTransport(Connection delegate, String username, IsolatedEncounterClient.Report report) {
        this(delegate, username, report, EncounterFixture.OPERATION_COUNT, EncounterFixture.OPERATION_COUNT);
    }

    protected IsolatedEncounterTransport(Connection delegate, String username, IsolatedEncounterClient.Report report,
                                         int operationCount, int frameCount) {
        super(delegate, username);
        this.report = report;
        this.operationCount = operationCount;
        expected = new ZoneDto[frameCount + 1];
        envelopes = new Message[frameCount];
        report.bind(this);
    }

    int operationCount() { return operationCount; }
    int initiativeWrites() { return initiativeWrites; }
    int movementWrites() { return movementWrites; }
    int deltaWrites() { return deltaWrites; }
    int reads() { return reads; }
    int wireWrites() { return initiativeWrites + movementWrites + deltaWrites; }
    int verified() { return framesAfterStep(completedOperations); }

    synchronized ZoneDto finalZone() {
        require(initialCampaign != null);
        return finalZoneExpected();
    }

    protected void reportMilestone(String type, ZoneDto zone, int calls) throws IOException {
        report.milestone(type, zone, calls);
    }

    synchronized boolean complete() {
        return clean() && closing && !delegate.isAlive() && !readOutstanding && initialCampaign != null
                && (writer ? wireWrites() == envelopes.length && completedOperations == operationCount
                        && observedFrame == wireWrites() && initiativeBroadcasts == initiativeWrites
                        : wireWrites() == 0 && reads == 1);
    }

    protected int framesAfterStep(int completedOperations) {
        return completedOperations;
    }

    protected ZoneDto fixtureBaseline(ZoneDto observed) {
        return EncounterFixture.baselineFor(observed);
    }

    protected ZoneDto fixtureZone(ZoneDto baseline, int frame) {
        return EncounterFixture.expectedZone(baseline, frame);
    }

    protected Message fixtureEnvelope(ZoneDto baseline, int frame) {
        return EncounterFixture.envelope(baseline, frame);
    }

    @Override protected void checkOutgoingApplication(Message message) {
        if (message.equals(read)) {
            require(initialCampaign != null && EventQueue.isDispatchThread() && !readOutstanding
                    && reads < (writer ? 512 : 1));
            // The actual adapter imports the initial campaign before it makes its first
            // authoritative read. Catch an import defect before the replacement masks it.
            if (reads == 0) VanillaFixture.assertCampaign(MapTool.getClient().getCampaign().toDto(),
                    writer ? expected[0] : finalZoneExpected());
            reads++;
            readOutstanding = true;
        } else {
            int sent = wireWrites();
            require(EventQueue.isDispatchThread() && writer && initialCampaign != null && reads > 0
                    && !readOutstanding && completedOperations < operationCount
                    && sent < framesAfterStep(completedOperations + 1)
                    && initiativeBroadcasts == initiativeWrites && envelopes[sent].equals(message));
            // Count possible dispatch even if the transport subsequently throws.
            if (message.hasUpdateInitiativeMsg()) initiativeWrites++;
            else if (message.hasPutTokenMsg()) movementWrites++;
            else if (message.hasUpdateTokenPropertyMsg()) deltaWrites++;
            else throw reject("outbound-write");
        }
    }

    @Override protected void openDelegate() throws IOException {
        IsolatedNetworkGuard.allowClientConnection();
        try { super.openDelegate(); }
        finally { IsolatedNetworkGuard.closeClientAccess(); }
    }

    @Override protected boolean validServerPolicy(ServerPolicyDto policy) {
        return super.validServerPolicy(policy) && policy.getMovementMetric() == fixtureMovementMetric();
    }

    protected WalkerMetricDto fixtureMovementMetric() {
        return WalkerMetricDto.NO_DIAGONALS;
    }

    @Override protected void acceptCampaign(CampaignDto campaign) throws IOException {
        var baseline = fixtureBaseline(campaign.getZones(0));
        for (int frame = 0; frame < expected.length; frame++) {
            expected[frame] = fixtureZone(baseline, frame);
            if (frame != 0) envelopes[frame - 1] = fixtureEnvelope(baseline, frame);
        }
        // Reject unrelated campaign data and all macro/library content before the
        // native importer can process it, including in the passive fresh client.
        VanillaFixture.assertCampaign(campaign, writer ? baseline : finalZoneExpected());
        if (writer) report.state("ready", campaign.getZones(0), 0);
    }

    @Override protected boolean validIncomingScenarioMessage(Message message) throws IOException {
        return switch (message.getMessageTypeCase()) {
            case PUT_ZONE_MSG -> {
                var zone = message.getPutZoneMsg().getZone();
                if (!readOutstanding || !zone.getId().equals(VanillaFixture.MAP_ID)) yield false;
                readOutstanding = false;
                // The pin may service a read before its queued writes. Tolerate only
                // the exact current state or a dispatched, ordered successor. Report
                // verification only at a complete logical operation boundary.
                var digest = VanillaFixture.zoneSha256(zone);
                if (!writer) yield digest.equals(VanillaFixture.zoneSha256(finalZoneExpected()));
                int sent = wireWrites();
                for (int frame = observedFrame; frame <= sent; frame++) {
                    if (!digest.equals(VanillaFixture.zoneSha256(expected[frame]))) continue;
                    observedFrame = frame;
                    if (completedOperations < operationCount && frame == framesAfterStep(completedOperations + 1)) {
                        completedOperations++;
                        report.state("verified", zone, completedOperations);
                    }
                    yield true;
                }
                yield false;
            }
            case UPDATE_INITIATIVE_MSG -> {
                int sent = wireWrites();
                if (!writer || sent == 0 || initiativeBroadcasts != initiativeWrites - 1
                        || !message.equals(envelopes[sent - 1])) yield false;
                initiativeBroadcasts++;
                yield true;
            }
            default -> false;
        };
    }

    private ZoneDto finalZoneExpected() { return expected[envelopes.length]; }

    @Override public void close() {
        if (!closing) {
            if (StageOne.stopping.getCount() != 0) reject("unexpected-close");
            beginClose();
        }
        super.close();
    }
}
