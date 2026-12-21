// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import net.rptools.clientserver.ActivityListener;
import net.rptools.clientserver.simple.DisconnectHandler;
import net.rptools.clientserver.simple.MessageHandler;
import net.rptools.clientserver.simple.connection.Connection;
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
import net.rptools.maptool.util.cipher.CipherUtil;

/** Fixed synthetic session. Only the isolated test harness supplies its connection. */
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

    boolean clean() { return guard.clean; }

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
        private final byte[] heartbeatFrame;
        private final byte[] assetFrame;
        private final ThreadLocal<Boolean> nativeStart = new ThreadLocal<>();
        private final ThreadLocal<Boolean> nativeHandshake = new ThreadLocal<>();
        private final ThreadLocal<Boolean> assetCommand = new ThreadLocal<>();
        private volatile NativeConnectedFixtureClient client;
        private volatile boolean clean = true;
        private volatile boolean assetRequested;
        private volatile boolean opened;
        private int handshakeFrames;
        private MessageHandler handshakeHandler;

        Guard(LocalPlayer player, Connection delegate) {
            this.delegate = Objects.requireNonNull(delegate);
            username = player.getName();
            runner = RUNNER.equals(username);
            if (!Boolean.getBoolean("maptool.stageOne") || (!runner && !OBSERVER.equals(username))
                    || !username.equals(delegate.getId()))
                throw new IllegalArgumentException("Fixed synthetic fixture identity required");
            assetKey = NativeProbeLibrary.assetKey();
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
                    if (!runner || assetRequested || !Boolean.TRUE.equals(assetCommand.get())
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
            delegate.open();
            opened = true;
        }
        @Override public void close() { delegate.close(); }
        @Override public boolean isAlive() { return opened && delegate.isAlive(); }
        @Override public String getId() { return delegate.getId(); }
        @Override public String getError() { return delegate.getError(); }

        @Override public void addMessageHandler(MessageHandler handler) {
            if (handler instanceof ClientHandshake) {
                handshakeHandler = (id, bytes) -> {
                    nativeHandshake.set(true);
                    try { handler.handleMessage(id, bytes); }
                    finally { nativeHandshake.remove(); }
                };
                delegate.addMessageHandler(handshakeHandler);
            } else delegate.addMessageHandler(handler);
        }

        @Override public void removeMessageHandler(MessageHandler handler) {
            delegate.removeMessageHandler(handler instanceof ClientHandshake ? handshakeHandler : handler);
        }

        @Override public void addDisconnectHandler(DisconnectHandler handler) { delegate.addDisconnectHandler(handler); }
        @Override public void removeDisconnectHandler(DisconnectHandler handler) { delegate.removeDisconnectHandler(handler); }
        @Override public void addActivityListener(ActivityListener listener) { delegate.addActivityListener(listener); }
        @Override public void removeActivityListener(ActivityListener listener) { delegate.removeActivityListener(listener); }
    }
}
