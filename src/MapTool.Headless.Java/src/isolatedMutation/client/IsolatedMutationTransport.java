// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.server.proto.*;

/** Test-only restriction for the original single-advance, single-movement scenario. */
final class IsolatedMutationTransport extends IsolatedFixtureTransport {
    private boolean initiativeBroadcast;
    private ZoneDto baseline, next, moved;
    private Message expectedInitiative;
    private int reads;
    private volatile int initiativeWrites, movementWrites;
    private Message allowedWrite;

    IsolatedMutationTransport(Connection delegate, String username) {
        super(delegate, username);
    }

    int initiativeWrites() { return initiativeWrites; }
    int movementWrites() { return movementWrites; }

    // Only the verified NativeMutation operation's callback invokes this method. The expected
    // envelope derives independently from the reviewed fixture, before the operation is prepared.
    synchronized void dispatch(Message expected, Message proposed) {
        require(EventQueue.isDispatchThread() && writer && clean() && !closing && allowedWrite == null
                && !readOutstanding && expected.equals(proposed));
        if (initiativeWrites == 0 && movementWrites == 0) require(expected.hasUpdateInitiativeMsg());
        else require(initiativeWrites == 1 && movementWrites == 0 && expected.hasPutTokenMsg());
        allowedWrite = expected;
        try {
            sendMessage(null, proposed.toByteArray());
            require(allowedWrite == null);
        } finally {
            allowedWrite = null;
        }
    }

    @Override protected void checkOutgoingApplication(Message message) {
        if (message.equals(read)) {
            require(initialCampaign != null && EventQueue.isDispatchThread() && !readOutstanding && ++reads <= 64);
            readOutstanding = true;
        } else {
            require(EventQueue.isDispatchThread() && writer && allowedWrite != null
                    && allowedWrite.equals(message) && !readOutstanding);
            // Count possible dispatch even if the transport subsequently throws.
            allowedWrite = null;
            if (message.hasUpdateInitiativeMsg()) initiativeWrites++;
            else if (message.hasPutTokenMsg()) movementWrites++;
            else throw reject("outbound-write");
        }
    }

    @Override protected void acceptCampaign(CampaignDto campaign) {
        baseline = VanillaFixture.baselineFor(campaign.getZones(0));
        next = VanillaFixture.expectedNext(baseline);
        moved = VanillaFixture.expectedMoved(baseline);
        expectedInitiative = VanillaFixture.nextEnvelope(baseline);
        // Reject unrelated campaign data and all macro/library content before the
        // native importer can process it, including in the passive fresh client.
        VanillaFixture.assertCampaign(campaign, writer ? baseline : moved);
    }

    @Override protected boolean validIncomingScenarioMessage(Message message) {
        return switch (message.getMessageTypeCase()) {
            case PUT_ZONE_MSG -> {
                var zone = message.getPutZoneMsg().getZone();
                if (!readOutstanding || !zone.getId().equals(VanillaFixture.MAP_ID)) yield false;
                readOutstanding = false;
                var digest = VanillaFixture.zoneSha256(zone);
                // The pin may service a read before its queued write. Tolerate only the
                // exact preceding state or approved successor during write verification.
                if (!writer) yield digest.equals(VanillaFixture.zoneSha256(moved));
                if (initiativeWrites == 0) yield digest.equals(VanillaFixture.zoneSha256(baseline));
                if (movementWrites == 0) yield digest.equals(VanillaFixture.zoneSha256(baseline))
                        || digest.equals(VanillaFixture.zoneSha256(next));
                yield digest.equals(VanillaFixture.zoneSha256(next)) || digest.equals(VanillaFixture.zoneSha256(moved));
            }
            case UPDATE_INITIATIVE_MSG -> {
                if (!writer || initiativeWrites != 1 || movementWrites != 0 || initiativeBroadcast
                        || !message.equals(expectedInitiative)) yield false;
                initiativeBroadcast = true;
                yield true;
            }
            default -> false;
        };
    }
}
