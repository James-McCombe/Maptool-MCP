// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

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
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.library.proto.AddOnLibraryListDto;
import net.rptools.maptool.server.ClientHandshake;
import net.rptools.maptool.server.proto.*;
import net.rptools.maptool.util.cipher.CipherUtil;

/** Shared wire and native connection confinement for both isolated synthetic scenarios. */
abstract class IsolatedFixtureTransport implements Connection {
    static final String HOST = "mvp2e-host", WRITER = "mvp2e-writer", OBSERVER = "mvp2e-observer";
    protected final Connection delegate;
    private final String username;
    protected final boolean writer;
    private final Message heartbeat;
    protected final Message read;
    private final Map<DisconnectHandler, DisconnectHandler> disconnectHandlers = new HashMap<>();
    private final Set<String> roster = new HashSet<>();
    private MessageHandler activeHandler;
    private Thread receiver;
    private boolean opened;
    protected boolean readOutstanding;
    private boolean challenge, authenticated, repeatedSelf;
    protected volatile boolean closing;
    private int handshakeFrames;
    private volatile String failureCategory;
    private volatile Throwable failureCause;
    protected volatile CampaignDto initialCampaign;

    IsolatedFixtureTransport(Connection delegate, String username) {
        IsolatedNetworkGuard.requireMode("client");
        require(username.equals(delegate.getId()) && (username.equals(WRITER) || username.equals(OBSERVER)));
        this.delegate = delegate;
        this.username = username;
        writer = username.equals(WRITER);
        heartbeat = Message.newBuilder().setHeartbeatMsg(HeartbeatMsg.newBuilder().setData(username)).build();
        read = Message.newBuilder().setGetZoneMsg(GetZoneMsg.newBuilder().setZoneGuid(VanillaFixture.MAP_ID)).build();
    }

    CampaignDto initialCampaign() { return initialCampaign; }
    String failureCategory() { return failureCategory; }
    Throwable failureCause() { return failureCause; }
    boolean clean() { return failureCategory == null && StageOne.failure.get() == null; }

    protected abstract void checkOutgoingApplication(Message message);
    protected void checkOutgoingApplication(byte[] bytes, Message message) { checkOutgoingApplication(message); }
    protected void beforeOutgoingDelegate(Message message) {}
    protected void afterOutgoingDelegate(Message message) {}
    protected abstract void acceptCampaign(CampaignDto campaign) throws IOException;
    protected abstract boolean validIncomingScenarioMessage(Message message) throws IOException;

    @Override public final synchronized void sendMessage(Object channel, byte[] bytes) {
        if (!clean() || closing || channel != null || bytes == null || !isAlive()) throw reject("outbound");
        try {
            // Validate the same private byte snapshot subsequently passed to the delegate.
            // Callers cannot change an already accepted exact application frame.
            var frame = bytes.clone();
            Message application = null;
            if (handshakeFrames < 2) {
                var message = HandshakeMsg.parseFrom(frame);
                require(validOutgoingHandshake(message));
                handshakeFrames++;
            } else {
                require(authenticated);
                var message = Message.parseFrom(frame);
                if (!message.equals(heartbeat)) {
                    checkOutgoingApplication(frame, message);
                    application = message;
                }
            }
            if (application != null) beforeOutgoingDelegate(application);
            delegate.sendMessage(null, frame);
            if (application != null) afterOutgoingDelegate(application);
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
        openDelegate();
        opened = true;
    }

    protected void openDelegate() throws IOException { delegate.open(); }

    private synchronized void receive(String id, byte[] bytes) {
        receiver = Thread.currentThread();
        if (!clean()) return;
        String category = "inbound";
        try {
            require(!closing && username.equals(id) && activeHandler != null && bytes != null);
            var frame = bytes.clone();
            var handler = activeHandler;
            if (handler instanceof ClientHandshake) {
                category = "inbound-handshake";
                var handshake = HandshakeMsg.parseFrom(frame);
                require(validIncomingHandshake(handshake));
            } else {
                require(authenticated);
                var message = Message.parseFrom(frame);
                category = "inbound-" + message.getMessageTypeCase().name();
                require(validIncomingApplication(message));
            }
            handler.handleMessage(id, frame);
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
                    || !validGameData(success.getGameDataDto())
                    || !validAddOns(success.getAddOnLibraryListDto())
                    || !success.hasServerPolicyDto() || !validServerPolicy(success.getServerPolicyDto())) return false;
            authenticated = true;
            return true;
        }
        return false;
    }

    protected boolean validAddOns(AddOnLibraryListDto libraries) {
        return libraries.getLibrariesCount() == 0;
    }

    protected boolean validServerPolicy(ServerPolicyDto policy) {
        return policy.getUsingAstarPathfinding();
    }

    protected boolean validGameData(DataStoreDto data) {
        return data.getDataStoreType().equals("default") && data.getDataCount() == 0;
    }

    protected boolean validCampaignShape(CampaignDto campaign) {
        return campaign.getZonesCount() == 1 && campaign.getId().equals(VanillaFixture.CAMPAIGN_ID);
    }

    private boolean validIncomingApplication(Message message) throws IOException {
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
                if (!validCampaignShape(campaign)) yield false;
                acceptCampaign(campaign);
                initialCampaign = campaign;
                yield true;
            }
            case UPDATE_PLAYER_STATUS_MSG -> {
                var status = message.getUpdatePlayerStatusMsg();
                yield roster.contains(status.getPlayer()) && statusMap(status.getZoneGuid());
            }
            default -> validIncomingScenarioMessage(message);
        };
    }

    private static boolean statusMap(String id) {
        return id.isEmpty() || id.equals(VanillaFixture.MAP_ID);
    }

    protected synchronized IllegalStateException reject(String category) {
        if (failureCategory == null) failureCategory = category;
        StageOne.fail("Isolated vanilla fixture transport rejected");
        return new IllegalStateException("Fixture transport rejected");
    }

    protected static void require(boolean condition) {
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
