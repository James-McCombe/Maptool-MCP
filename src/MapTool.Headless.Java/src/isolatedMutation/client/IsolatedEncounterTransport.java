// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.server.proto.*;

/** Independent client-side restriction for the isolated encounter and callback fixtures.
 * The supervisor separately grants the exact host-side writes before each MCP call. */
sealed class IsolatedEncounterTransport extends IsolatedFixtureTransport
        permits IsolatedGameplayTransport, IsolatedChaseTransport, IsolatedFrameworkPursuitTransport {
    private static final int MAX_LINKED_WRITER_READS = 510;
    private final IsolatedEncounterClient.Report report;
    private final int operationCount;
    private final ZoneDto[] expected;
    private final Message[] envelopes;
    private int initiativeBroadcasts;
    private int observedFrame;
    private volatile int reads, completedOperations, initiativeWrites, movementWrites, deltaWrites, fogWrites, chatWrites;
    // Linked is a separate literal synthetic profile. Its native GetZone reads
    // form one serialized group, never a concurrent or atomic campaign read.
    private CampaignDto[] linkedExpected;
    private final Map<String, Integer> linkedObserved = new LinkedHashMap<>();
    private final Map<String, ZoneDto> pendingGroup = new LinkedHashMap<>();
    private Map<String, ZoneDto> linkedGroup = Map.of();
    private String readMap;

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
    int fogWrites() { return fogWrites; }
    int chatWrites() { return chatWrites; }
    int wireWrites() { return initiativeWrites + movementWrites + deltaWrites + fogWrites + chatWrites; }
    int verified() { return framesAfterStep(completedOperations); }

    boolean linked() { return false; }
    boolean restricted() { return false; }

    List<String> linkedReadOrder() {
        require(linked());
        return List.of(LinkedFixture.MAP_IDS.get(1), LinkedFixture.MAP_IDS.get(2), LinkedFixture.MAP_IDS.getFirst());
    }

    synchronized Map<String, ZoneDto> linkedGroup() {
        require(linked() && !readOutstanding && pendingGroup.isEmpty()
                && linkedGroup.size() == LinkedFixture.MAP_IDS.size());
        return linkedGroup;
    }

    synchronized boolean canStartLinkedGroup() {
        if (!linked() || readOutstanding || !pendingGroup.isEmpty()) return false;
        int groupSize = linkedReadOrder().size();
        int limit = writer ? MAX_LINKED_WRITER_READS : groupSize;
        return reads % groupSize == 0 && reads <= limit - groupSize;
    }

    synchronized CampaignDto linkedBaseline() {
        require(linked() && linkedExpected != null);
        return linkedExpected[0];
    }

    synchronized CampaignDto linkedFinal() {
        require(linked() && linkedExpected != null);
        return linkedExpected[envelopes.length];
    }

    static Map<String, String> mapDigests(CampaignDto campaign) {
        var result = new LinkedHashMap<String, String>();
        for (var zone : campaign.getZonesList())
            require(result.put(zone.getId(), VanillaFixture.zoneSha256(zone)) == null);
        return Map.copyOf(result);
    }

    synchronized Map<String, String> linkedReadDigests() {
        var result = new LinkedHashMap<String, String>();
        linkedGroup().forEach((id, zone) -> result.put(id, VanillaFixture.zoneSha256(zone)));
        return Map.copyOf(result);
    }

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
                        && (linked() ? groupMatches(linkedFinal()) : observedFrame == wireWrites())
                        && initiativeBroadcasts == initiativeWrites
                        : wireWrites() == 0 && (linked() ? reads == linkedReadOrder().size()
                                && groupMatches(linkedFinal()) : reads == 1));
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
        if (linked() && message.hasGetZoneMsg()) {
            checkLinkedRead(message);
            return;
        }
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
                    && (!linked() || pendingGroup.isEmpty() && reads % linkedReadOrder().size() == 0)
                    && sent < framesAfterStep(completedOperations + 1)
                    && initiativeBroadcasts == initiativeWrites && envelopes[sent].equals(message));
            // Count possible dispatch even if the transport subsequently throws.
            if (message.hasUpdateInitiativeMsg()) initiativeWrites++;
            else if (message.hasPutTokenMsg()) movementWrites++;
            else if (message.hasUpdateTokenPropertyMsg()) deltaWrites++;
            else if (restricted() && RestrictedFog.isFog(message)) fogWrites++;
            else if (restricted() && RestrictedChat.isChat(message)) chatWrites++;
            else throw reject("outbound-write");
        }
    }

    private void checkLinkedRead(Message message) {
        var order = linkedReadOrder();
        String requested = order.get(reads % order.size());
        require(initialCampaign != null && EventQueue.isDispatchThread() && !readOutstanding
                && reads < (writer ? MAX_LINKED_WRITER_READS : order.size())
                && message.equals(Message.newBuilder().setGetZoneMsg(
                        GetZoneMsg.newBuilder().setZoneGuid(requested)).build()));
        if (reads == 0) LinkedFixture.assertCampaign(writer ? linkedBaseline() : linkedFinal(),
                MapTool.getClient().getCampaign().toDto());
        require(!pendingGroup.containsKey(requested));
        readMap = requested;
        reads++;
        readOutstanding = true;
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

    @Override protected boolean validCampaignShape(CampaignDto campaign) {
        if (!linked()) return super.validCampaignShape(campaign);
        return campaign.getId().equals(VanillaFixture.CAMPAIGN_ID)
                && campaign.getZonesCount() == LinkedFixture.MAP_IDS.size()
                && campaign.getZonesList().stream().map(ZoneDto::getId).collect(java.util.stream.Collectors.toSet())
                        .equals(Set.copyOf(LinkedFixture.MAP_IDS));
    }

    @Override protected void acceptCampaign(CampaignDto campaign) throws IOException {
        if (linked()) {
            linkedExpected = new CampaignDto[expected.length];
            var baseline = restricted() ? RestrictedFixture.baselineFor(campaign) : LinkedFixture.baselineFor(campaign);
            var timeline = restricted() ? RestrictedFixture.timeline(baseline) : null;
            for (int frame = 0; frame < expected.length; frame++) {
                var complete = restricted() ? timeline.campaign(frame) : LinkedFixture.expectedCampaign(baseline, frame);
                linkedExpected[frame] = complete;
                expected[frame] = LinkedFixture.zone(complete, VanillaFixture.MAP_ID);
                if (frame != 0) envelopes[frame - 1] = restricted() ? timeline.envelope(frame) : LinkedFixture.envelope(baseline, frame);
            }
            LinkedFixture.assertCampaign(writer ? linkedBaseline() : linkedFinal(), campaign);
            if (writer) report.state("ready", LinkedFixture.zone(campaign, VanillaFixture.MAP_ID), 0, mapDigests(campaign));
            return;
        }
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
                if (linked()) yield acceptLinkedRead(zone);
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

    private boolean acceptLinkedRead(ZoneDto zone) throws IOException {
        if (!readOutstanding || !zone.getId().equals(readMap)) return false;
        readOutstanding = false;
        readMap = null;
        int sent = writer ? wireWrites() : envelopes.length;
        int first = linkedObserved.getOrDefault(zone.getId(), writer ? 0 : sent);
        // Accept each independently observed map only at a known monotonic
        // prefix. An unchanged map can match several frames; choose the latest.
        int frame = sent;
        for (; frame >= first; frame--) {
            if (sameZone(zone, LinkedFixture.zone(linkedExpected[frame], zone.getId()))) break;
        }
        if (frame < first) return false;
        linkedObserved.put(zone.getId(), frame);
        if (pendingGroup.putIfAbsent(zone.getId(), zone) != null) return false;
        if (pendingGroup.size() == linkedReadOrder().size()) {
            linkedGroup = Map.copyOf(pendingGroup);
            pendingGroup.clear();
            if (writer && completedOperations < operationCount
                    && sent == framesAfterStep(completedOperations + 1) && groupMatches(linkedExpected[sent])) {
                completedOperations++;
                report.state("verified", linkedGroup.get(VanillaFixture.MAP_ID), completedOperations, linkedReadDigests());
            }
        }
        return true;
    }

    private boolean groupMatches(CampaignDto campaign) {
        if (linkedGroup.size() != LinkedFixture.MAP_IDS.size() || !pendingGroup.isEmpty()) return false;
        for (String id : LinkedFixture.MAP_IDS) {
            if (!sameZone(linkedGroup.get(id), LinkedFixture.zone(campaign, id))) return false;
        }
        return true;
    }

    static boolean sameZone(ZoneDto actual, ZoneDto expected) {
        if (actual == null || expected == null
                || !VanillaFixture.zoneSha256(actual).equals(VanillaFixture.zoneSha256(expected))) return false;
        VanillaFixture.assertZone(expected, actual);
        return true;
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
