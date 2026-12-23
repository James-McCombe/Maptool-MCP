// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.io.IOException;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.server.proto.*;

/** Independent client-side restriction for the isolated multi-round scenario.
 * The supervisor separately grants one exact host-side write before each MCP call. */
final class IsolatedEncounterTransport extends IsolatedFixtureTransport {
    private final IsolatedEncounterClient.Report report;
    private final ZoneDto[] expected = new ZoneDto[EncounterFixture.OPERATION_COUNT + 1];
    private final Message[] envelopes = new Message[EncounterFixture.OPERATION_COUNT];
    private int initiativeBroadcasts;
    private volatile int reads, verified, initiativeWrites, movementWrites;

    IsolatedEncounterTransport(Connection delegate, String username, IsolatedEncounterClient.Report report) {
        super(delegate, username);
        this.report = report;
    }

    int initiativeWrites() { return initiativeWrites; }
    int movementWrites() { return movementWrites; }
    int reads() { return reads; }
    int wireWrites() { return initiativeWrites + movementWrites; }
    int verified() { return verified; }

    synchronized ZoneDto finalZone() {
        require(initialCampaign != null);
        return expected[EncounterFixture.OPERATION_COUNT];
    }

    synchronized boolean complete() {
        return clean() && closing && !delegate.isAlive() && !readOutstanding && initialCampaign != null
                && (writer ? wireWrites() == EncounterFixture.OPERATION_COUNT
                        && verified == wireWrites() && initiativeBroadcasts == initiativeWrites
                        : wireWrites() == 0 && reads == 1);
    }

    @Override protected void checkOutgoingApplication(Message message) {
        if (message.equals(read)) {
            require(initialCampaign != null && EventQueue.isDispatchThread() && !readOutstanding
                    && reads < (writer ? 512 : 1));
            // The actual adapter imports the initial campaign before it makes its first
            // authoritative read. Catch an import defect before the replacement masks it.
            if (reads == 0) EncounterFixture.assertCampaign(MapTool.getClient().getCampaign().toDto(),
                    expected[writer ? 0 : EncounterFixture.OPERATION_COUNT]);
            reads++;
            readOutstanding = true;
        } else {
            int sent = wireWrites();
            require(EventQueue.isDispatchThread() && writer && initialCampaign != null && reads > 0
                    && !readOutstanding && sent == verified && sent < envelopes.length
                    && initiativeBroadcasts == initiativeWrites && envelopes[sent].equals(message));
            // Count possible dispatch even if the transport subsequently throws.
            if (message.hasUpdateInitiativeMsg()) initiativeWrites++;
            else if (message.hasPutTokenMsg()) movementWrites++;
            else throw reject("outbound-write");
        }
    }

    @Override protected void openDelegate() throws IOException {
        IsolatedNetworkGuard.allowClientConnection();
        try { super.openDelegate(); }
        finally { IsolatedNetworkGuard.closeClientAccess(); }
    }

    @Override protected boolean validServerPolicy(ServerPolicyDto policy) {
        return super.validServerPolicy(policy) && policy.getMovementMetric() == WalkerMetricDto.NO_DIAGONALS;
    }

    @Override protected void acceptCampaign(CampaignDto campaign) throws IOException {
        var baseline = EncounterFixture.baselineFor(campaign.getZones(0));
        for (int step = 0; step < expected.length; step++) {
            expected[step] = EncounterFixture.expectedZone(baseline, step);
            if (step != 0) envelopes[step - 1] = EncounterFixture.envelope(baseline, step);
        }
        // Reject unrelated campaign data and all macro/library content before the
        // native importer can process it, including in the passive fresh client.
        EncounterFixture.assertCampaign(campaign, writer ? baseline : finalZoneExpected());
        if (writer) report.state("ready", campaign.getZones(0), 0);
    }

    @Override protected boolean validIncomingScenarioMessage(Message message) throws IOException {
        return switch (message.getMessageTypeCase()) {
            case PUT_ZONE_MSG -> {
                var zone = message.getPutZoneMsg().getZone();
                if (!readOutstanding || !zone.getId().equals(VanillaFixture.MAP_ID)) yield false;
                readOutstanding = false;
                // The pin may service a read before its queued write. Tolerate only the
                // exact preceding state or approved successor during write verification.
                var digest = EncounterFixture.zoneSha256(zone);
                if (!writer) yield digest.equals(EncounterFixture.zoneSha256(finalZoneExpected()));
                int sent = wireWrites();
                if (digest.equals(EncounterFixture.zoneSha256(expected[verified]))) yield true;
                if (sent != verified + 1 || !digest.equals(EncounterFixture.zoneSha256(expected[sent]))) yield false;
                verified = sent;
                report.state("verified", zone, sent);
                yield true;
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

    private ZoneDto finalZoneExpected() { return expected[EncounterFixture.OPERATION_COUNT]; }

    @Override public void close() {
        if (!closing) {
            if (StageOne.stopping.getCount() != 0) reject("unexpected-close");
            beginClose();
        }
        super.close();
    }
}
