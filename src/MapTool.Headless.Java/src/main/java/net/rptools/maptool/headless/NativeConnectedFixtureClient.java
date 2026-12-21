// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import com.google.protobuf.InvalidProtocolBufferException;
import net.rptools.clientserver.ActivityListener;
import net.rptools.clientserver.simple.DisconnectHandler;
import net.rptools.clientserver.simple.MessageHandler;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.clientserver.simple.connection.SocketConnection;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.ClientHandshake;
import net.rptools.maptool.server.ServerCommand;
import net.rptools.maptool.server.proto.ClientAuthMsg;
import net.rptools.maptool.server.proto.ClientInitMsg;
import net.rptools.maptool.server.proto.GetAssetMsg;
import net.rptools.maptool.server.proto.HandshakeMsg;
import net.rptools.maptool.server.proto.HeartbeatMsg;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.AuthTypeEnum;
import net.rptools.maptool.server.proto.RoleDto;
import net.rptools.maptool.util.cipher.CipherUtil;

/** Fixed synthetic session with a restricted bidirectional protocol boundary. */
final class NativeConnectedFixtureClient extends MapToolClient {
    static final String RUNNER = "sixb-runner";
    static final String OBSERVER = "sixb-observer";

    private final Guard guard;
    private final ServerCommand commands;
    private final Map<String, Player.Role> expectedRoster;
    private boolean startupSelfAnnouncementRepeated;

    NativeConnectedFixtureClient(LocalPlayer player, Connection connection, String expectedGm, String expectedPlayer) {
        this(player, new Guard(player, connection), expectedGm, expectedPlayer);
    }

    private NativeConnectedFixtureClient(LocalPlayer player, Guard guard, String expectedGm, String expectedPlayer) {
        super(player, guard);
        this.guard = guard;
        guard.client = this;
        if (expectedGm == null || expectedGm.isBlank() || expectedPlayer == null || expectedPlayer.isBlank()
                || expectedGm.equalsIgnoreCase(expectedPlayer) || expectedGm.equalsIgnoreCase(player.getName())
                || expectedPlayer.equalsIgnoreCase(player.getName())) {
            throw new IllegalArgumentException("Distinct synthetic roster names required");
        }
        expectedRoster = Map.of(player.getName(), Player.Role.GM, expectedGm, Player.Role.GM,
                expectedPlayer, Player.Role.PLAYER);
        var nativeCommands = super.getServerCommand();
        commands = (ServerCommand) Proxy.newProxyInstance(ServerCommand.class.getClassLoader(),
                new Class<?>[]{ServerCommand.class}, (proxy, method, args) -> {
                    guard.requireConnected();
                    // Reject before entering the native implementation, including commands
                    // such as setLandingMap which change the client model before sending.
                    switch (method.getName()) {
                        case "heartbeat" -> {
                            if (!guard.getId().equals(args[0])) throw guard.reject();
                            nativeCommands.heartbeat((String) args[0]);
                        }
                        case "getAsset" -> {
                            if (!guard.runner || !(args[0] instanceof MD5Key key)
                                    || !guard.assetKey.equals(key.toString())) throw guard.reject();
                            guard.assetCommand.set(true);
                            try { nativeCommands.getAsset(key); }
                            finally { guard.assetCommand.remove(); }
                        }
                        default -> throw guard.reject();
                    }
                    return null;
                });
    }

    @Override public void start() throws IOException {
        guard.nativeStart.set(true);
        try { super.start(); }
        finally { guard.nativeStart.remove(); }
    }

    @Override public ServerCommand getServerCommand() { return commands; }

    @Override public void close() {
        guard.beginClose();
        try { super.close(); }
        finally { guard.finishClose(); }
    }

    boolean clean() { return guard.clean && StageOne.failure.get() == null; }

    boolean assetRequested() { return guard.assetRequested; }

    boolean rosterMatches() {
        if (!EventQueue.isDispatchThread()) throw new IllegalStateException("Roster check must run on EDT");
        if (!guard.username.equals(getPlayer().getName()) || !getPlayer().isGM()) return false;
        var roster = new HashMap<String, Player.Role>();
        for (var player : getPlayerList()) {
            if (roster.put(player.getName(), player.getRole()) != null) return false;
        }
        return roster.equals(expectedRoster);
    }

    void validateRosterAnnouncement(Player player) {
        if (expectedRoster.get(player.getName()) != player.getRole())
            throw new IllegalStateException("Unexpected synthetic fixture roster identity");
        if (getPlayerList().contains(player)) {
            // MapToolServer.installConnection sends the initial complete roster, then
            // broadcasts the connecting player again before sending the first campaign.
            if (!guard.username.equals(player.getName()) || StageOne.campaignGeneration() != 0
                    || startupSelfAnnouncementRepeated)
                throw new IllegalStateException("Unexpected synthetic fixture roster repetition");
            startupSelfAnnouncementRepeated = true;
        }
    }

    // Direct raw-frame probes use this same guarded transport, with no unguarded delegate access.
    Connection guardedConnection() { return guard; }

    private static final class Guard implements Connection {
        private final Connection delegate;
        private final String username;
        private final boolean runner;
        private final String assetKey;
        private final byte[] probeArchive;
        private final byte[] heartbeatFrame;
        private final byte[] assetFrame;
        private final ThreadLocal<Boolean> nativeStart = new ThreadLocal<>();
        private final ThreadLocal<Boolean> nativeHandshake = new ThreadLocal<>();
        private final ThreadLocal<Boolean> assetCommand = new ThreadLocal<>();
        private volatile NativeConnectedFixtureClient client;
        private volatile boolean clean = true;
        private volatile boolean assetRequested;
        private volatile boolean opened;
        private volatile boolean closing;
        private Thread nativeReceiver;
        private int handshakeFrames;
        private boolean challengeReceived;
        private boolean successReceived;
        private MessageHandler activeHandler;
        private final Set<String> roster = new HashSet<>();
        private boolean repeatedSelf;
        private boolean campaignReceived;
        private boolean assetHeaderReceived;
        private int assetBytesReceived;
        private final Map<DisconnectHandler, DisconnectHandler> disconnectHandlers = new HashMap<>();

        Guard(LocalPlayer player, Connection delegate) {
            this.delegate = Objects.requireNonNull(delegate);
            username = player.getName();
            runner = RUNNER.equals(username);
            if (!Boolean.getBoolean("maptool.stageOne") || (!runner && !OBSERVER.equals(username))
                    || !username.equals(delegate.getId()))
                throw new IllegalArgumentException("Fixed synthetic fixture identity required");
            assetKey = NativeProbeLibrary.assetKey();
            probeArchive = NativeProbeLibrary.archive();
            heartbeatFrame = Message.newBuilder().setHeartbeatMsg(
                    HeartbeatMsg.newBuilder().setData(delegate.getId())).build().toByteArray();
            assetFrame = Message.newBuilder().setGetAssetMsg(
                    GetAssetMsg.newBuilder().setAssetId(assetKey)).build().toByteArray();
        }

        private IllegalStateException reject() {
            clean = false;
            StageOne.fail("Connected fixture outbound traffic rejected");
            return new IllegalStateException("Connected fixture outbound traffic rejected");
        }

        private void rejectInbound() {
            clean = false;
            StageOne.fail("Connected fixture inbound traffic rejected");
        }

        void requireConnected() {
            if (!clean || StageOne.failure.get() != null || client.getState() != State.Connected || !isAlive())
                throw reject();
        }

        @Override public synchronized void sendMessage(Object channel, byte[] bytes) {
            if (!clean || channel != null || bytes == null || !isAlive()) throw reject();
            byte[] frame = bytes.clone();
            if (client.getState() == State.Started) {
                if (!validHandshake(frame)) throw reject();
                handshakeFrames++;
            } else {
                requireConnected();
                if (handshakeFrames != 2) throw reject();
                // HeartbeatTask uses the concrete native command implementation internally,
                // so its wire frame must also be accepted without crossing our command proxy.
                if (!Arrays.equals(frame, heartbeatFrame)) {
                    if (!runner || !campaignReceived || assetRequested || !Boolean.TRUE.equals(assetCommand.get())
                            || !Arrays.equals(frame, assetFrame)) throw reject();
                    assetRequested = true;
                }
            }
            try { delegate.sendMessage(null, frame); }
            catch (RuntimeException failure) { throw reject(); }
        }

        private boolean validHandshake(byte[] bytes) {
            try {
                var msg = HandshakeMsg.parseFrom(bytes);
                if (handshakeFrames == 0 && Boolean.TRUE.equals(nativeStart.get()) && msg.hasClientInitMsg()) {
                    var init = msg.getClientInitMsg();
                    if (!init.getPlayerName().equals(username) || !init.getVersion().equals(MapTool.getVersion())
                            || !init.getPublicKeyMd5().matches("[0-9a-f]{32}")) return false;
                    return Arrays.equals(bytes, HandshakeMsg.newBuilder().setClientInitMsg(
                            ClientInitMsg.newBuilder().setPlayerName(username).setVersion(MapTool.getVersion())
                                    .setPublicKeyMd5(init.getPublicKeyMd5())).build().toByteArray());
                }
                if (handshakeFrames == 1 && Boolean.TRUE.equals(nativeHandshake.get()) && msg.hasClientAuthMessage()) {
                    var auth = msg.getClientAuthMessage();
                    // Native shared-password authentication (per-player or per-role) uses
                    // AES/GCM with a 16-byte IV and a 16-byte authentication tag. Public-key
                    // enrollment and asymmetric auth are outside the fixed fixture scope.
                    if (auth.getIv().size() != CipherUtil.CIPHER_BLOCK_SIZE
                            || auth.getChallengeResponse().size() <= 16) return false;
                    return Arrays.equals(bytes, HandshakeMsg.newBuilder().setClientAuthMessage(
                            ClientAuthMsg.newBuilder().setIv(auth.getIv())
                                    .setChallengeResponse(auth.getChallengeResponse())).build().toByteArray());
                }
            } catch (com.google.protobuf.InvalidProtocolBufferException ignored) {
                // Malformed frames are rejected without recording any payload.
            }
            return false;
        }

        @Override public void open() throws IOException {
            if (!clean || opened || client.getState() != State.Started || !Boolean.TRUE.equals(nativeStart.get()))
                throw reject();
            // Retain validation throughout native handler changes and cleanup.
            delegate.addMessageHandler(this::receive);
            delegate.open();
            opened = true;
        }
        private synchronized void receive(String id, byte[] bytes) {
            if (delegate instanceof SocketConnection) nativeReceiver = Thread.currentThread();
            if (!clean || StageOne.failure.get() != null) return;
            if (!username.equals(id) || bytes == null || activeHandler == null) {
                rejectInbound();
                return;
            }
            byte[] frame = bytes.clone();
            try {
                var handler = activeHandler;
                if (handler instanceof ClientHandshake) {
                    if (closing || !validIncomingHandshake(frame)) {
                        rejectInbound();
                        return;
                    }
                    nativeHandshake.set(true);
                    try { handler.handleMessage(id, frame); }
                    finally { nativeHandshake.remove(); }
                } else {
                    if (!successReceived || !validIncomingApplication(frame)) {
                        rejectInbound();
                        return;
                    }
                    handler.handleMessage(id, frame);
                }
            } catch (InvalidProtocolBufferException | RuntimeException | LinkageError failure) {
                rejectInbound();
            }
        }

        private boolean validIncomingHandshake(byte[] frame) throws InvalidProtocolBufferException {
            var message = HandshakeMsg.parseFrom(frame);
            if (!exactFrame(message, frame)) return false;
            if (handshakeFrames == 1 && !challengeReceived && message.hasUseAuthTypeMsg()) {
                var challenge = message.getUseAuthTypeMsg();
                if (challenge.getAuthType() != AuthTypeEnum.SHARED_PASSWORD
                        || challenge.getSalt().size() != CipherUtil.DEFAULT_SALT_SIZE
                        || challenge.getIv().size() != CipherUtil.CIPHER_BLOCK_SIZE
                        || challenge.getChallengeCount() < 1 || challenge.getChallengeCount() > 2
                        || challenge.getChallengeList().stream().anyMatch(value -> value.size() <= 16)) return false;
                challengeReceived = true;
                return true;
            }
            if (handshakeFrames == 2 && challengeReceived && !successReceived && message.hasConnectionSuccessfulMsg()) {
                var result = message.getConnectionSuccessfulMsg();
                var libraries = result.getAddOnLibraryListDto();
                if (result.getRoleDto() != RoleDto.GM || !result.hasGameDataDto()
                        || !result.getGameDataDto().getDataStoreType().equals("default")
                        || libraries.getLibrariesCount() != 1) return false;
                var entry = libraries.getLibraries(0);
                var reference = NativeProbeLibrary.reference();
                if (!entry.getDetails().getNamespace().equals(reference.namespace())
                        || !entry.getDetails().getVersion().equals(reference.version())
                        || !entry.getMd5Hash().equals(reference.assetKey())) return false;
                successReceived = true;
                return true;
            }
            return false;
        }

        private boolean validIncomingApplication(byte[] frame) throws InvalidProtocolBufferException {
            var message = Message.parseFrom(frame);
            if (!exactFrame(message, frame)) return false;
            switch (message.getMessageTypeCase()) {
                case PLAYER_CONNECTED_MSG -> {
                    if (closing || campaignReceived || !message.getPlayerConnectedMsg().hasPlayer()) return false;
                    var player = message.getPlayerConnectedMsg().getPlayer();
                    var expected = client.expectedRoster.get(player.getName());
                    if (expected == null || !expected.name().equals(player.getRole())
                            || !validStatusMap(player.getZoneGuid())) return false;
                    if (roster.add(player.getName())) return true;
                    if (!username.equals(player.getName()) || repeatedSelf
                            || roster.size() != client.expectedRoster.size()) return false;
                    repeatedSelf = true;
                    return true;
                }
                case SET_CAMPAIGN_MSG -> {
                    if (closing || campaignReceived || !repeatedSelf || !message.getSetCampaignMsg().hasCampaign())
                        return false;
                    campaignReceived = true;
                    return true;
                }
                case UPDATE_PLAYER_STATUS_MSG -> {
                    var status = message.getUpdatePlayerStatusMsg();
                    return roster.contains(status.getPlayer()) && validStatusMap(status.getZoneGuid());
                }
                case START_ASSET_TRANSFER_MSG -> {
                    if (closing || !runner || !assetRequested || assetHeaderReceived
                            || !message.getStartAssetTransferMsg().hasHeader()) return false;
                    var header = message.getStartAssetTransferMsg().getHeader();
                    if (!assetKey.equals(header.getId()) || header.getSize() != probeArchive.length) return false;
                    assetHeaderReceived = true;
                    return true;
                }
                case UPDATE_ASSET_TRANSFER_MSG -> {
                    if (closing || !assetHeaderReceived || !message.getUpdateAssetTransferMsg().hasChunk()) return false;
                    var chunk = message.getUpdateAssetTransferMsg().getChunk();
                    var data = chunk.getData();
                    if (!assetKey.equals(chunk.getId()) || data.isEmpty()
                            || data.size() > probeArchive.length - assetBytesReceived) return false;
                    for (int i = 0; i < data.size(); i++) {
                        if (data.byteAt(i) != probeArchive[assetBytesReceived + i]) return false;
                    }
                    assetBytesReceived += data.size();
                    return true;
                }
                // The native server ignores heartbeat requests. Peer actions and all
                // other state changes and assets are outside this fixture's scope.
                default -> { return false; }
            }
        }

        private static boolean validStatusMap(String id) {
            return id.isEmpty() || id.matches("[0-9a-fA-F]{32}");
        }

        private static boolean exactFrame(com.google.protobuf.Message message, byte[] frame) {
            return Arrays.equals(message.toByteArray(), frame) && noUnknownFields(message);
        }

        private static boolean noUnknownFields(com.google.protobuf.Message message) {
            if (!message.getUnknownFields().asMap().isEmpty()) return false;
            for (var entry : message.getAllFields().entrySet()) {
                if (entry.getKey().getJavaType() != com.google.protobuf.Descriptors.FieldDescriptor.JavaType.MESSAGE)
                    continue;
                if (entry.getKey().isRepeated()) {
                    for (var child : (java.util.List<?>) entry.getValue())
                        if (!noUnknownFields((com.google.protobuf.Message) child)) return false;
                } else if (!noUnknownFields((com.google.protobuf.Message) entry.getValue())) return false;
            }
            return true;
        }

        synchronized void beginClose() {
            if (closing) return;
            if (opened && !delegate.isAlive()) rejectInbound();
            closing = true;
        }

        void finishClose() {
            if (opened) delegate.close();
            // Native SocketConnection does not join its receiving thread during close.
            // Join outside the guard monitor so a frame in flight can finish validation.
            Thread receiver;
            synchronized (this) { receiver = nativeReceiver; }
            if (receiver != null && receiver != Thread.currentThread()) {
                try {
                    if (!receiver.join(java.time.Duration.ofSeconds(5))) rejectInbound();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    rejectInbound();
                }
            }
        }

        @Override public void close() {
            if (!closing) rejectInbound();
            if (opened) delegate.close();
        }
        @Override public boolean isAlive() {
            boolean alive = opened && delegate.isAlive();
            if (opened && !alive && !closing) rejectInbound();
            return alive;
        }
        @Override public String getId() { return delegate.getId(); }
        @Override public String getError() { return delegate.getError(); }

        @Override public synchronized void addMessageHandler(MessageHandler handler) {
            if (activeHandler != null) throw reject();
            activeHandler = handler;
        }

        @Override public synchronized void removeMessageHandler(MessageHandler handler) {
            if (activeHandler == handler) activeHandler = null;
        }

        @Override public void addDisconnectHandler(DisconnectHandler handler) {
            DisconnectHandler wrapped = ignored -> {
                if (!closing) rejectInbound();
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
}
