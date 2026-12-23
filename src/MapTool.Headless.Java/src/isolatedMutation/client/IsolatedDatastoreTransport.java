// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.io.IOException;
import java.util.Arrays;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.library.proto.AddOnLibraryListDto;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.Message;

/** One exact synthetic datastore update and one read of the unchanged map. */
final class IsolatedDatastoreTransport extends IsolatedFixtureTransport {
    private final DatastoreWriteEvidence evidence;
    private final boolean ordinary;
    private volatile boolean wireDataVerified;
    private volatile boolean wireAddOnsVerified;
    private volatile int reads;
    private volatile boolean readVerified;

    IsolatedDatastoreTransport(Connection delegate, String username, DatastoreWriteEvidence evidence) {
        this(delegate, username, evidence, false);
    }

    IsolatedDatastoreTransport(Connection delegate, String username, DatastoreWriteEvidence evidence, boolean ordinary) {
        super(delegate, username);
        this.evidence = evidence;
        this.ordinary = ordinary;
    }

    boolean wireDataVerified() { return wireDataVerified; }
    boolean wireAddOnsVerified() { return wireAddOnsVerified; }
    int reads() { return reads; }
    boolean readVerified() { return readVerified; }

    @Override protected void openDelegate() throws IOException {
        IsolatedNetworkGuard.allowClientConnection();
        try { super.openDelegate(); }
        finally { IsolatedNetworkGuard.closeClientAccess(); }
    }

    @Override protected boolean validGameData(DataStoreDto data) {
        DatastoreFixture.assertData(data, !writer);
        require(!wireDataVerified);
        wireDataVerified = true;
        return true;
    }

    @Override protected boolean validAddOns(AddOnLibraryListDto libraries) {
        if (!ordinary) return libraries.getLibrariesCount() == 0;
        require(!wireAddOnsVerified && libraries.equals(OrdinaryFixture.advertisement()));
        wireAddOnsVerified = true;
        return true;
    }

    @Override protected void acceptCampaign(CampaignDto campaign) {
        VanillaFixture.assertBaseline(campaign.getZones(0));
        VanillaFixture.assertCampaign(campaign, campaign.getZones(0));
    }

    @Override protected void checkOutgoingApplication(Message message) {
        // The application check requires original bytes as provided by the superclass.
        throw reject("outbound");
    }

    @Override protected void checkOutgoingApplication(byte[] bytes, Message message) {
        require(initialCampaign != null && wireDataVerified && !readOutstanding);
        if (message.equals(read)) {
            require(EventQueue.isDispatchThread() && reads == 0 && Arrays.equals(bytes, read.toByteArray()));
            reads++;
            readOutstanding = true;
        } else {
            require(writer && readVerified && message.hasUpdateDataMsg());
            evidence.encoded(bytes);
        }
    }

    @Override protected void beforeOutgoingDelegate(Message message) {
        if (message.hasUpdateDataMsg()) evidence.beforeDelegate(message);
    }

    @Override protected void afterOutgoingDelegate(Message message) {
        if (message.hasUpdateDataMsg()) evidence.afterDelegate(message);
    }

    @Override protected boolean validIncomingScenarioMessage(Message message) {
        // The pinned server excludes the sender of UPDATE_DATA_MSG. A fresh observer sees
        // the changed value in the handshake and receives no update during passive observation.
        if (!message.hasPutZoneMsg() || !readOutstanding || readVerified || initialCampaign == null) return false;
        VanillaFixture.assertZone(initialCampaign.getZones(0), message.getPutZoneMsg().getZone());
        readOutstanding = false;
        readVerified = true;
        return true;
    }

    @Override protected synchronized IllegalStateException reject(String category) {
        if (closing || category.equals("disconnect-before-close")) evidence.cleanupFailed(category);
        evidence.transportRejected(category);
        return super.reject(category);
    }

    synchronized boolean complete() {
        return clean() && closing && !delegate.isAlive() && wireDataVerified && (!ordinary || wireAddOnsVerified)
                && readVerified && reads == 1
                && !readOutstanding && initialCampaign != null
                && (writer ? evidence.completeLocally() : evidence.untouched());
    }
}
