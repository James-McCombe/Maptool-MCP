// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.rptools.clientserver.ActivityListener;
import net.rptools.clientserver.simple.DisconnectHandler;
import net.rptools.clientserver.simple.MessageHandler;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.server.ClientHandshake;
import net.rptools.maptool.server.proto.*;
import net.rptools.maptool.util.cipher.CipherUtil;

/** Test-only bidirectional restriction on the native socket, with one exact write per grant. */
final class IsolatedMutationTransport implements Connection {
    static final String HOST = "mvp2e-host", WRITER = "mvp2e-writer", OBSERVER = "mvp2e-observer";
    private final Connection delegate;
    private final String username;
    private final boolean writer;
    private final Message heartbeat, read;
    private final Map<DisconnectHandler, DisconnectHandler> disconnectHandlers = new HashMap<>();
    private final Set<String> roster = new HashSet<>();
    private MessageHandler activeHandler;
    private Thread receiver;
    private boolean opened, challenge, authenticated, repeatedSelf, readOutstanding, initiativeBroadcast;
    private volatile boolean closing;
    private ZoneDto baseline, next, moved;
    private Message expectedInitiative;
    private int handshakeFrames, reads;
    private volatile int initiativeWrites, movementWrites;
    private volatile String failureCategory;
    private volatile Throwable failureCause;
    private volatile CampaignDto initialCampaign;
    private Message allowedWrite;

    IsolatedMutationTransport(Connection delegate, String username) {
        IsolatedNetworkGuard.requireMode("client");
        require(username.equals(delegate.getId()) && (username.equals(WRITER) || username.equals(OBSERVER)));
        this.delegate = delegate;
        this.username = username;
        writer = username.equals(WRITER);
        heartbeat = Message.newBuilder().setHeartbeatMsg(HeartbeatMsg.newBuilder().setData(username)).build();
        read = Message.newBuilder().setGetZoneMsg(GetZoneMsg.newBuilder().setZoneGuid(VanillaFixture.MAP_ID)).build();
    }

    CampaignDto initialCampaign() { return initialCampaign; }
    int initiativeWrites() { return initiativeWrites; }
    int movementWrites() { return movementWrites; }
    String failureCategory() { return failureCategory; }
    Throwable failureCause() { return failureCause; }
    boolean clean() { return failureCategory == null && StageOne.failure.get() == null; }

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

    @Override public synchronized void sendMessage(Object channel, byte[] bytes) {
        if (!clean() || closing || channel != null || bytes == null || !isAlive()) throw reject("outbound");
        try {
            if (handshakeFrames < 2) {
                var message = HandshakeMsg.parseFrom(bytes);
                require(validOutgoingHandshake(message));
                handshakeFrames++;
            } else {
                require(authenticated);
                var message = Message.parseFrom(bytes);
                if (message.equals(heartbeat)) {
                    // Native heartbeat task is the only background sender.
                } else if (message.equals(read)) {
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
            delegate.sendMessage(null, bytes.clone());
        } catch (IOException | RuntimeException | LinkageError failure) {
            if (failureCause == null) failureCause = failure;
            throw reject("outbound");
        }
    }

    private boolean validOutgoingHandshake(HandshakeMsg message) {
        if (handshakeFrames == 0 && message.hasClientInitMsg()) {
            var init = message.getClientInitMsg();
            return init.getPlayerName().equals(username) && init.getVersion().equals(MapTool.getVersion())
                    && init.getPublicKeyMd5().matches("[0-9a-f]{32}")
                    && message.equals(HandshakeMsg.newBuilder().setClientInitMsg(
                        ClientInitMsg.newBuilder().setPlayerName(username).setVersion(MapTool.getVersion())
                                .setPublicKeyMd5(init.getPublicKeyMd5())).build());
        }
        if (handshakeFrames == 1 && challenge && message.hasClientAuthMessage()) {
            var auth = message.getClientAuthMessage();
            return auth.getIv().size() == CipherUtil.CIPHER_BLOCK_SIZE && auth.getChallengeResponse().size() > 16
                    && message.equals(HandshakeMsg.newBuilder().setClientAuthMessage(
                        ClientAuthMsg.newBuilder().setIv(auth.getIv())
                                .setChallengeResponse(auth.getChallengeResponse())).build());
        }
        return false;
    }

    @Override public synchronized void open() throws IOException {
        require(!opened && !closing && activeHandler == null);
        delegate.addMessageHandler(this::receive);
        delegate.open();
        opened = true;
    }

    private synchronized void receive(String id, byte[] bytes) {
        receiver = Thread.currentThread();
        if (!clean()) return;
        String category = "inbound";
        try {
            require(!closing && username.equals(id) && activeHandler != null && bytes != null);
            var handler = activeHandler;
            if (handler instanceof ClientHandshake) {
                category = "inbound-handshake";
                var handshake = HandshakeMsg.parseFrom(bytes);
                require(validIncomingHandshake(handshake));
            } else {
                require(authenticated);
                var message = Message.parseFrom(bytes);
                category = "inbound-" + message.getMessageTypeCase().name();
                require(validIncomingApplication(message));
            }
            handler.handleMessage(id, bytes.clone());
        } catch (IOException | RuntimeException | LinkageError failure) {
            if (failureCause == null) failureCause = failure;
            reject(category);
        }
    }

    private boolean validIncomingHandshake(HandshakeMsg message) {
        if (handshakeFrames == 1 && !challenge && message.hasUseAuthTypeMsg()) {
            var auth = message.getUseAuthTypeMsg();
            if (auth.getAuthType() != AuthTypeEnum.SHARED_PASSWORD
                    || auth.getSalt().size() != CipherUtil.DEFAULT_SALT_SIZE
                    || auth.getIv().size() != CipherUtil.CIPHER_BLOCK_SIZE
                    || auth.getChallengeCount() < 1 || auth.getChallengeCount() > 2
                    || auth.getChallengeList().stream().anyMatch(value -> value.size() <= 16)) return false;
            challenge = true;
            return true;
        }
        if (handshakeFrames == 2 && challenge && !authenticated && message.hasConnectionSuccessfulMsg()) {
            var success = message.getConnectionSuccessfulMsg();
            if (success.getRoleDto() != RoleDto.GM || !success.hasGameDataDto()
                    || !success.getGameDataDto().getDataStoreType().equals("default")
                    || success.getGameDataDto().getDataCount() != 0
                    || success.getAddOnLibraryListDto().getLibrariesCount() != 0
                    || !success.hasServerPolicyDto() || !success.getServerPolicyDto().getUsingAstarPathfinding()) return false;
            authenticated = true;
            return true;
        }
        return false;
    }

    private boolean validIncomingApplication(Message message) {
        return switch (message.getMessageTypeCase()) {
            case PLAYER_CONNECTED_MSG -> {
                var player = message.getPlayerConnectedMsg().getPlayer();
                String name = player.getName();
                if (initialCampaign != null || !player.getRole().equals("GM")
                        || !(name.equals(username) || name.equals(HOST)) || !statusMap(player.getZoneGuid())) yield false;
                if (roster.add(name)) yield true;
                if (!name.equals(username) || repeatedSelf || roster.size() != 2) yield false;
                repeatedSelf = true;
                yield true;
            }
            case SET_CAMPAIGN_MSG -> {
                if (initialCampaign != null || !repeatedSelf || roster.size() != 2
                        || !message.getSetCampaignMsg().hasCampaign()) yield false;
                var campaign = message.getSetCampaignMsg().getCampaign();
                if (campaign.getZonesCount() != 1 || !campaign.getId().equals(VanillaFixture.CAMPAIGN_ID)) yield false;
                baseline = VanillaFixture.baselineFor(campaign.getZones(0));
                next = VanillaFixture.expectedNext(baseline);
                moved = VanillaFixture.expectedMoved(baseline);
                expectedInitiative = VanillaFixture.nextEnvelope(baseline);
                // Reject unrelated campaign data and all macro/library content before the
                // native importer can process it, including in the passive fresh client.
                VanillaFixture.assertCampaign(campaign, writer ? baseline : moved);
                initialCampaign = campaign;
                yield true;
            }
            case UPDATE_PLAYER_STATUS_MSG -> {
                var status = message.getUpdatePlayerStatusMsg();
                yield roster.contains(status.getPlayer()) && statusMap(status.getZoneGuid());
            }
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

    private static boolean statusMap(String id) {
        return id.isEmpty() || id.equals(VanillaFixture.MAP_ID);
    }

    private synchronized IllegalStateException reject(String category) {
        if (failureCategory == null) failureCategory = category;
        StageOne.fail("Isolated vanilla fixture transport rejected");
        return new IllegalStateException("Fixture transport rejected");
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("Unexpected fixture transport state");
    }

    synchronized void beginClose() {
        if (opened && !delegate.isAlive()) reject("disconnect-before-close");
        closing = true;
    }

    void finishClose() throws InterruptedException {
        if (opened) delegate.close();
        Thread observed;
        synchronized (this) { observed = receiver; }
        if (observed != null && observed != Thread.currentThread()
                && !observed.join(Duration.ofSeconds(5))) throw reject("receiver-close-timeout");
        require(!delegate.isAlive());
    }

    @Override public void close() {
        if (!closing) reject("unexpected-close");
        if (opened) delegate.close();
    }

    @Override public synchronized boolean isAlive() {
        boolean alive = opened && delegate.isAlive();
        if (opened && !closing && !alive) reject("disconnect");
        return alive;
    }
    @Override public String getId() { return delegate.getId(); }
    @Override public String getError() { return delegate.getError(); }
    @Override public synchronized void addMessageHandler(MessageHandler handler) {
        if (activeHandler != null) throw reject("handler-add");
        activeHandler = handler;
    }
    @Override public synchronized void removeMessageHandler(MessageHandler handler) {
        if (activeHandler != handler) throw reject("handler-remove");
        activeHandler = null;
    }
    @Override public void addDisconnectHandler(DisconnectHandler handler) {
        DisconnectHandler wrapped = ignored -> {
            if (!closing) reject("disconnect");
            handler.handleDisconnect(this);
        };
        disconnectHandlers.put(handler, wrapped);
        delegate.addDisconnectHandler(wrapped);
    }
    @Override public void removeDisconnectHandler(DisconnectHandler handler) {
        var wrapped = disconnectHandlers.remove(handler);
        if (wrapped != null) delegate.removeDisconnectHandler(wrapped);
    }
    @Override public void addActivityListener(ActivityListener listener) { delegate.addActivityListener(listener); }
    @Override public void removeActivityListener(ActivityListener listener) { delegate.removeActivityListener(listener); }
}
