// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.io.IOException;
import java.util.Arrays;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.library.proto.AddOnLibraryListDto;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.ServerPolicyDto;
import net.rptools.maptool.server.proto.WalkerMetricDto;
import net.rptools.maptool.server.proto.ZoneDto;

/** Only the exact literal fixture's move and ordered delta/initiative groups may leave the writer. */
final class IsolatedFrameworkPursuitTransport extends IsolatedEncounterTransport {
    private final boolean combined;
    private final DatastoreWriteEvidence dataEvidence;
    private volatile boolean wireDataVerified, wireAddOnsVerified, initialReadVerified;
    private volatile boolean dataArmed, dataConfirmed;
    private volatile int dataWrites;
    private String milestone = "ready";

    IsolatedFrameworkPursuitTransport(Connection delegate, String username, IsolatedEncounterClient.Report report) {
        this(delegate, username, report, false);
    }

    IsolatedFrameworkPursuitTransport(Connection delegate, String username, IsolatedEncounterClient.Report report,
                                     boolean combined) {
        super(delegate, username, report, FrameworkPursuitFixture.OPERATION_COUNT, FrameworkPursuitFixture.FRAME_COUNT);
        this.combined = combined;
        dataEvidence = combined ? new DatastoreWriteEvidence() : null;
    }

    boolean combined() { return combined; }
    DatastoreWriteEvidence dataEvidence() { return dataEvidence; }
    boolean wireDataVerified() { return wireDataVerified; }
    boolean wireAddOnsVerified() { return wireAddOnsVerified; }
    int dataWrites() { return dataWrites; }
    boolean dataArmed() { return dataArmed; }

    synchronized void armData() {
        require(combined && writer && clean() && EventQueue.isDispatchThread() && !dataArmed && !dataConfirmed
                && wireDataVerified && wireAddOnsVerified && initialReadVerified && !readOutstanding && reads() == 1
                && wireWrites() == 0 && dataWrites == 0 && milestone.equals("initReady"));
        dataArmed = true;
    }

    synchronized void confirmData() {
        require(combined && writer && clean() && EventQueue.isDispatchThread() && dataArmed && !dataConfirmed
                && dataWrites == 1 && dataEvidence.completeLocally() && milestone.equals("initialized"));
        dataArmed = false;
        dataConfirmed = true;
    }

    synchronized void milestone(String type, ZoneDto zone, int calls) throws IOException {
        require(combined && writer && clean() && wireDataVerified && wireAddOnsVerified && initialReadVerified
                && !readOutstanding && reads() == 1 && wireWrites() == 0 && calls == 0);
        VanillaFixture.assertZone(fixtureBaseline(initialCampaign.getZones(0)), zone);
        require(switch (type) {
            case "initReady" -> milestone.equals("ready") && !dataArmed && !dataConfirmed && dataWrites == 0;
            case "initialized" -> milestone.equals("initReady") && dataArmed && !dataConfirmed
                    && dataWrites == 1 && dataEvidence.completeLocally();
            case "registered" -> milestone.equals("initialized") && !dataArmed && dataConfirmed
                    && dataWrites == 1 && dataEvidence.completeLocally();
            default -> false;
        });
        reportMilestone(type, zone, calls);
        milestone = type;
    }

    @Override protected boolean validGameData(DataStoreDto data) {
        if (!combined) return super.validGameData(data);
        require(!wireDataVerified);
        DatastoreFixture.assertData(data, !writer);
        wireDataVerified = true;
        return true;
    }

    @Override protected boolean validAddOns(AddOnLibraryListDto libraries) {
        if (!combined) return super.validAddOns(libraries);
        require(!wireAddOnsVerified && libraries.equals(CombinedFixture.advertisement()));
        wireAddOnsVerified = true;
        return true;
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
        if (combined) {
            require(wireDataVerified && wireAddOnsVerified && initialCampaign != null);
            if (message.hasUpdateDataMsg()) {
                require(writer && dataArmed && !dataConfirmed && initialReadVerified && !readOutstanding
                        && reads() == 1 && wireWrites() == 0 && dataWrites == 0);
                dataEvidence.encoded(bytes);
                return;
            }
            if (writer && (!dataConfirmed || !milestone.equals("registered"))) {
                require(message.equals(read) && !dataArmed && reads() == 0);
            }
        }
        super.checkOutgoingApplication(message);
    }

    @Override protected void beforeOutgoingDelegate(Message message) {
        if (combined && message.hasUpdateDataMsg()) {
            dataEvidence.beforeDelegate(message);
            dataWrites++;
        }
    }

    @Override protected void afterOutgoingDelegate(Message message) {
        if (combined && message.hasUpdateDataMsg()) dataEvidence.afterDelegate(message);
    }

    @Override protected boolean validIncomingScenarioMessage(Message message) throws IOException {
        boolean accepted = super.validIncomingScenarioMessage(message);
        if (combined && accepted && message.hasPutZoneMsg() && reads() == 1) initialReadVerified = true;
        return accepted;
    }

    @Override protected synchronized IllegalStateException reject(String category) {
        // A later gameplay failure retires the transport but does not erase independently
        // confirmed initialization evidence.
        if (combined && dataEvidence != null && !dataConfirmed) {
            if (closing || category.equals("disconnect-before-close")) dataEvidence.cleanupFailed(category);
            dataEvidence.transportRejected(category);
        }
        return super.reject(category);
    }

    @Override synchronized boolean complete() {
        return super.complete() && (!combined || (wireDataVerified && wireAddOnsVerified && initialReadVerified
                && (writer ? dataConfirmed && milestone.equals("registered") && dataWrites == 1
                        && dataEvidence.completeLocally() : dataWrites == 0 && dataEvidence.untouched())));
    }
}
