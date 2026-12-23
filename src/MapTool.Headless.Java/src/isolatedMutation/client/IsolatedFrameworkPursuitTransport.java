// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import java.awt.EventQueue;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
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
    private final boolean linked;
    private final boolean restricted;
    private final List<DatastoreWriteEvidence> dataEvidence;
    private volatile boolean wireDataVerified, wireAddOnsVerified, initialReadVerified;
    private volatile boolean dataArmed, dataConfirmed;
    private volatile int dataWrites;
    private volatile String dataSnapshotDigest;
    private volatile int dataSnapshotCount = -1;
    private String milestone = "ready";

    IsolatedFrameworkPursuitTransport(Connection delegate, String username, IsolatedEncounterClient.Report report) {
        this(delegate, username, report, false);
    }

    IsolatedFrameworkPursuitTransport(Connection delegate, String username, IsolatedEncounterClient.Report report,
                                     boolean combined) {
        this(delegate, username, report, combined, false);
    }

    IsolatedFrameworkPursuitTransport(Connection delegate, String username, IsolatedEncounterClient.Report report,
                                     boolean combined, boolean linked) {
        this(delegate, username, report, combined, linked, false);
    }

    IsolatedFrameworkPursuitTransport(Connection delegate, String username, IsolatedEncounterClient.Report report,
                                     boolean combined, boolean linked, boolean restricted) {
        super(delegate, username, report, restricted ? RestrictedFixture.OPERATION_COUNT : linked ? LinkedFixture.OPERATION_COUNT : FrameworkPursuitFixture.OPERATION_COUNT,
                restricted ? RestrictedFixture.FRAME_COUNT : linked ? LinkedFixture.FRAME_COUNT : FrameworkPursuitFixture.FRAME_COUNT);
        require((!linked || combined) && (!restricted || linked));
        this.combined = combined;
        this.linked = linked;
        this.restricted = restricted;
        dataEvidence = linked ? List.of(new DatastoreWriteEvidence(1), new DatastoreWriteEvidence(2))
                : combined ? List.of(new DatastoreWriteEvidence()) : List.of();
    }

    boolean combined() { return combined; }
    @Override boolean linked() { return linked; }
    @Override boolean restricted() { return restricted; }
    AddOnLibraryListDto advertisement() { return restricted ? RestrictedFixture.advertisement() : linked ? LinkedFixture.advertisement() : CombinedFixture.advertisement(); }
    byte[] archive() { return restricted ? RestrictedFixture.archive() : linked ? LinkedFixture.archive() : CombinedFixture.archive(); }
    String function() { return restricted ? RestrictedFixture.FUNCTION : linked ? LinkedFixture.FUNCTION : CombinedFixture.FUNCTION; }
    int startupReads() { return linked ? LinkedFixture.MAP_IDS.size() : 1; }
    int expectedDataWrites() { return dataEvidence.size(); }
    DatastoreWriteEvidence dataEvidence() { return dataEvidence.getFirst(); }
    DatastoreWriteEvidence dataEvidence(int index) { return dataEvidence.get(index); }
    boolean dataComplete() { return dataEvidence.stream().allMatch(DatastoreWriteEvidence::completeLocally); }
    boolean dataUntouched() { return dataEvidence.stream().allMatch(DatastoreWriteEvidence::untouched); }
    boolean hasDataFailure() { return dataEvidence.stream().anyMatch(DatastoreWriteEvidence::hasFailure); }
    JsonElement dataReport() {
        if (!linked) return dataEvidence().report();
        var items = new JsonArray();
        dataEvidence.forEach(evidence -> items.add(evidence.report()));
        return items;
    }
    synchronized void recordDataSnapshot(DataStoreDto data, int completedWrites) {
        require(linked && completedWrites >= dataSnapshotCount);
        LinkedFixture.assertData(data, completedWrites);
        dataSnapshotDigest = LinkedFixture.digest(data);
        dataSnapshotCount = completedWrites;
    }
    String dataSnapshotDigest() { return dataSnapshotDigest; }
    int dataSnapshotVerifiedWrites() { return dataSnapshotCount; }
    boolean dataConfirmed() { return dataConfirmed; }
    boolean wireDataVerified() { return wireDataVerified; }
    boolean wireAddOnsVerified() { return wireAddOnsVerified; }
    int dataWrites() { return dataWrites; }
    boolean dataArmed() { return dataArmed; }

    synchronized void armData() {
        require(combined && writer && clean() && EventQueue.isDispatchThread() && !dataArmed && !dataConfirmed
                && wireDataVerified && wireAddOnsVerified && initialReadVerified && !readOutstanding && reads() == startupReads()
                && wireWrites() == 0 && dataWrites == 0 && milestone.equals("initReady")
                && (!linked || dataSnapshotCount == 0));
        dataArmed = true;
    }

    synchronized void confirmData() {
        require(combined && writer && clean() && EventQueue.isDispatchThread() && dataArmed && !dataConfirmed
                && dataWrites == expectedDataWrites() && dataComplete() && milestone.equals("initialized")
                && (!linked || dataSnapshotCount == expectedDataWrites()));
        dataArmed = false;
        dataConfirmed = true;
    }

    synchronized void milestone(String type, ZoneDto zone, int calls) throws IOException {
        require(combined && writer && clean() && wireDataVerified && wireAddOnsVerified && initialReadVerified
                && !readOutstanding && reads() == startupReads() && wireWrites() == 0 && calls == 0);
        VanillaFixture.assertZone(linked ? LinkedFixture.zone(linkedBaseline(), VanillaFixture.MAP_ID)
                : fixtureBaseline(initialCampaign.getZones(0)), zone);
        require(switch (type) {
            case "initReady" -> milestone.equals("ready") && !dataArmed && !dataConfirmed && dataWrites == 0;
            case "initialized" -> milestone.equals("initReady") && dataArmed && !dataConfirmed
                    && dataWrites == expectedDataWrites() && dataComplete();
            case "registered" -> milestone.equals("initialized") && !dataArmed && dataConfirmed
                    && dataWrites == expectedDataWrites() && dataComplete();
            default -> false;
        });
        reportMilestone(type, linked ? linkedGroup().get(VanillaFixture.MAP_ID) : zone, calls);
        milestone = type;
    }

    @Override protected boolean validGameData(DataStoreDto data) {
        if (!combined) return super.validGameData(data);
        require(!wireDataVerified);
        if (linked) recordDataSnapshot(data, writer ? 0 : expectedDataWrites());
        else DatastoreFixture.assertData(data, !writer);
        wireDataVerified = true;
        return true;
    }

    @Override protected boolean validAddOns(AddOnLibraryListDto libraries) {
        if (!combined) return super.validAddOns(libraries);
        require(!wireAddOnsVerified && libraries.equals(advertisement()));
        wireAddOnsVerified = true;
        return true;
    }

    @Override protected int framesAfterStep(int completedOperations) {
        return restricted ? RestrictedFixture.framesAfterStep(completedOperations) : linked ? LinkedFixture.framesAfterStep(completedOperations) : FrameworkPursuitFixture.framesAfterStep(completedOperations);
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
        return super.validServerPolicy(policy) && !policy.getVblBlocksMove()
                && (!restricted || RestrictedFog.validPolicy(net.rptools.maptool.server.ServerPolicy.fromDto(policy)));
    }

    @Override protected void checkOutgoingApplication(byte[] bytes, Message message) {
        require(Arrays.equals(bytes, message.toByteArray()));
        if (combined) {
            require(wireDataVerified && wireAddOnsVerified && initialCampaign != null);
            if (message.hasUpdateDataMsg()) {
                require(writer && dataArmed && !dataConfirmed && initialReadVerified && !readOutstanding
                        && reads() == startupReads() && wireWrites() == 0 && dataWrites < expectedDataWrites());
                dataEvidence(dataWrites).encoded(bytes);
                return;
            }
            if (writer && (!dataConfirmed || !milestone.equals("registered"))) {
                require((linked ? message.hasGetZoneMsg() : message.equals(read)) && !dataArmed && reads() < startupReads());
            }
        }
        super.checkOutgoingApplication(message);
    }

    @Override protected void beforeOutgoingDelegate(Message message) {
        if (combined && message.hasUpdateDataMsg()) {
            dataEvidence(dataWrites).beforeDelegate(message);
            dataWrites++;
        }
    }

    @Override protected void afterOutgoingDelegate(Message message) {
        if (combined && message.hasUpdateDataMsg()) dataEvidence(dataWrites - 1).afterDelegate(message);
    }

    @Override protected boolean validIncomingScenarioMessage(Message message) throws IOException {
        boolean accepted = super.validIncomingScenarioMessage(message);
        if (combined && accepted && message.hasPutZoneMsg() && reads() == startupReads()) initialReadVerified = true;
        return accepted;
    }

    @Override protected synchronized IllegalStateException reject(String category) {
        // A later gameplay failure retires the transport but does not erase independently
        // confirmed initialization evidence.
        if (combined && dataEvidence != null && !dataEvidence.isEmpty() && !dataConfirmed) {
            int index = Math.min(dataWrites, dataEvidence.size() - 1);
            if (dataWrites > 0 && !dataEvidence(dataWrites - 1).commandCompletion().isDone()) index = dataWrites - 1;
            var evidence = dataEvidence(index);
            if (closing || category.equals("disconnect-before-close")) evidence.cleanupFailed(category);
            evidence.transportRejected(category);
        }
        return super.reject(category);
    }

    @Override synchronized boolean complete() {
        return super.complete() && (!combined || (wireDataVerified && wireAddOnsVerified && initialReadVerified
                && (!linked || dataSnapshotCount == expectedDataWrites())
                && (writer ? dataConfirmed && milestone.equals("registered") && dataWrites == expectedDataWrites()
                        && dataComplete() : dataWrites == 0 && dataUntouched())));
    }
}
