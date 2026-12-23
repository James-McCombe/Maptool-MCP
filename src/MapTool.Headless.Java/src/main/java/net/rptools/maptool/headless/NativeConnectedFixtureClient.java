// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.CodedOutputStream;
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
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.server.ClientHandshake;
import net.rptools.maptool.server.ServerCommand;
import net.rptools.maptool.server.proto.ClientAuthMsg;
import net.rptools.maptool.server.proto.ClientInitMsg;
import net.rptools.maptool.server.proto.GetAssetMsg;
import net.rptools.maptool.server.proto.HandshakeMsg;
import net.rptools.maptool.server.proto.HeartbeatMsg;
import net.rptools.maptool.server.proto.UpdateDataMsg;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.AuthTypeEnum;
import net.rptools.maptool.server.proto.RoleDto;
import net.rptools.maptool.util.cipher.CipherUtil;

/** Restricted bidirectional protocol boundary for isolated test sessions. */
final class NativeConnectedFixtureClient extends MapToolClient implements NativeRehearsalClient {
    static final String RUNNER = "sixb-runner";
    static final String OBSERVER = "sixb-observer";
    static final String PF2E_RUNNER = "sixc-runner";
    static final NativeAddOns.Reference PF2E_REFERENCE = new NativeAddOns.Reference(
            "ca.pz2e", "0.16.0", "c6708ef88cbd167a4f45a29d880d75b4");
    // Derived from the add-on asset in the byte-pinned pf2eTestCampaign.cmpgn.
    static final String PF2E_ARCHIVE_SHA256 = "5908e915bdd4065eec9cbceb04d67a4bf68c8ab4c09452b3794285beebb267af";

    private final Guard guard;
    private final ServerCommand commands;
    private final Map<String, Player.Role> expectedRoster;
    private boolean startupSelfAnnouncementRepeated;

    NativeConnectedFixtureClient(LocalPlayer player, Connection connection, String expectedGm, String expectedPlayer) {
        this(player, new Guard(player, connection, null, null), expectedGm, expectedPlayer);
    }

    // A separate passive test profile. It is never eligible for the synthetic runner grant.
    record PassiveFixture(NativeAddOns.Reference reference, String campaignIdSha256, String archiveSha256) {
        PassiveFixture {
            Objects.requireNonNull(reference);
            if (!validDigest(campaignIdSha256) || !validDigest(archiveSha256))
                throw new IllegalArgumentException("Invalid isolated fixture digests");
        }
    }

    NativeConnectedFixtureClient(LocalPlayer player, Connection connection, String expectedGm, PassiveFixture fixture) {
        this(player, new Guard(player, connection, Objects.requireNonNull(fixture), null), expectedGm, (String) null);
    }

    /** Boundaries of one ordinary fixture write; delegate return does not establish server receipt. */
    enum WriteStage {
        ARMED, NOTIFICATION_PAIRED, NOTIFICATION_ACCEPTED, ENCODER_ENTERED, FRAME_OBSERVED,
        EXACT_NOTIFICATION, EXACT_BASELINE, DELEGATE_ENTERED, DELEGATE_RETURNED, COMMAND_RETURNED,
        SCRIPT_WRITE_COMPLETED
    }

    /** Only the isolated ordinary runner supplies an effect and raw-frame verifier. */
    record ConnectedRehearsal(PassiveFixture fixture, NativeFixtureClient.Rehearsal effects,
                              Consumer<byte[]> verifyFrame, BiConsumer<WriteStage, String> observeWrite) {
        ConnectedRehearsal(PassiveFixture fixture, NativeFixtureClient.Rehearsal effects, Consumer<byte[]> verifyFrame) {
            this(fixture, effects, verifyFrame, null);
        }

        ConnectedRehearsal {
            Objects.requireNonNull(fixture);
            Objects.requireNonNull(effects);
            Objects.requireNonNull(verifyFrame);
            if (!PF2E_REFERENCE.equals(fixture.reference()) || !PF2E_ARCHIVE_SHA256.equals(fixture.archiveSha256()))
                throw new IllegalArgumentException("Connected rehearsal is restricted to the pinned PF2E add-on");
        }
    }

    NativeConnectedFixtureClient(LocalPlayer player, Connection connection, String expectedGm, ConnectedRehearsal fixture) {
        this(player, new Guard(player, connection, fixture.fixture(), fixture), expectedGm, (String) null);
        if (!expectedGm.matches("codex-host-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
            throw new IllegalArgumentException("Connected rehearsal host identity rejected");
    }

    private NativeConnectedFixtureClient(LocalPlayer player, Guard guard, String expectedGm, String expectedPlayer) {
        super(player, guard);
        this.guard = guard;
        guard.client = this;
        if (expectedGm == null || expectedGm.isBlank() || expectedGm.equalsIgnoreCase(player.getName())
                || (guard.passive == null && (expectedPlayer == null || expectedPlayer.isBlank()
                || expectedGm.equalsIgnoreCase(expectedPlayer) || expectedPlayer.equalsIgnoreCase(player.getName())))) {
            throw new IllegalArgumentException("Distinct synthetic roster names required");
        }
        expectedRoster = guard.passive == null
                ? Map.of(player.getName(), Player.Role.GM, expectedGm, Player.Role.GM, expectedPlayer, Player.Role.PLAYER)
                : Map.of(player.getName(), Player.Role.GM, expectedGm, Player.Role.GM);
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
                            if (!guard.mayFetchAsset() || !(args[0] instanceof MD5Key key)
                                    || !guard.assetKey.equals(key.toString())) throw guard.reject();
                            guard.assetCommand.set(true);
                            try { nativeCommands.getAsset(key); }
                            finally { guard.assetCommand.remove(); }
                        }
                        case "updateData" -> {
                            if (args == null || args.length != 3 || !(args[0] instanceof String type)
                                    || !(args[1] instanceof String namespace) || !(args[2] instanceof GameDataValueDto value))
                                throw guard.reject();
                            guard.updateData(nativeCommands, type, namespace, value);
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

    NativeAddOns.Reference expectedReference() { return guard.reference; }

    String wireCampaignSha256() { return guard.wireCampaignSha256; }

    String wireGameDataSha256() { return guard.wireGameDataSha256; }

    boolean assetCompletelyReceived() { return guard.assetComplete; }

    String failureCategory() { return guard.failureCategory; }

    @Override public NativeFixtureClient.Rehearsal rehearsal() {
        return guard.rehearsal == null ? null : guard.rehearsal.effects();
    }

    @Override public void beforeWrite(String type, String namespace, String property) {
        guard.beforeWrite(type, namespace, property);
    }

    @Override public void afterWrite() { guard.afterWrite(); }
    @Override public void cancelPendingWrite() { guard.cancelPendingWrite(); }

    boolean rehearsalCampaignMatches() {
        return guard.rehearsal != null && guard.passive.campaignIdSha256().equals(sha256(
                getCampaign().getId().toString().getBytes(StandardCharsets.UTF_8)));
    }

    void grantRehearsal() { guard.grantRehearsal(); }
    boolean rehearsalGranted() { return guard.rehearsalGranted; }
    int rehearsalArmedWrites() { return guard.rehearsalArmedWrites; }
    int rehearsalWrites() { return guard.rehearsalWrites; }

    boolean verifyAssembledArchive(Path file, long size) throws IOException {
        if (guard.passive == null) {
            byte[] expected = NativeProbeLibrary.archive();
            return size == expected.length && Arrays.equals(expected, Files.readAllBytes(file));
        }
        return guard.passive.archiveSha256().equals(sha256(Files.readAllBytes(file)));
    }

    static String sha256(byte[] bytes) {
        return HexFormat.of().formatHex(digest().digest(bytes));
    }

    static String wireDigest(com.google.protobuf.MessageLite message) throws IOException {
        byte[] bytes = new byte[message.getSerializedSize()];
        var output = CodedOutputStream.newInstance(bytes);
        output.useDeterministicSerialization();
        message.writeTo(output);
        output.checkNoSpaceLeft();
        return sha256(bytes);
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static boolean validDigest(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }

    static boolean ordinaryData(DataStoreDto data, String namespace) {
        if (!data.getDataStoreType().equals("default")) return false;
        var matches = data.getDataList().stream().filter(value -> value.getType().equals("addon:")
                && value.getNamespace().equals(namespace)).toList();
        if (matches.size() != 1) return false;
        var flags = matches.getFirst().getValuesList().stream()
                .filter(value -> value.getName().equals("internal:needsInit")).toList();
        return flags.size() == 1 && flags.getFirst().getValueCase() == GameDataValueDto.ValueCase.BOOLEAN_VALUE
                && !flags.getFirst().getBooleanValue();
    }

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
        private final PassiveFixture passive;
        private final ConnectedRehearsal rehearsal;
        private final NativeAddOns.Reference reference;
        private final String assetKey;
        private final byte[] probeArchive;
        private final byte[] heartbeatFrame;
        private final byte[] assetFrame;
        private final MessageDigest receivedDigest;
        private final ThreadLocal<Boolean> nativeStart = new ThreadLocal<>();
        private final ThreadLocal<Boolean> nativeHandshake = new ThreadLocal<>();
        private final ThreadLocal<Boolean> assetCommand = new ThreadLocal<>();
        // The datastore worker issues its native command synchronously; only that exact
        // invocation may transmit the armed frame, once, on the same thread.
        private final ThreadLocal<byte[]> writeCommand = new ThreadLocal<>();
        private record WriteTarget(String type, String namespace, String property) {}
        private WriteTarget pendingWrite;
        private boolean writeAccepted;
        private volatile boolean rehearsalGranted;
        private volatile int rehearsalArmedWrites;
        private volatile int rehearsalWrites;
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
        private long assetSize;
        private volatile boolean assetComplete;
        private volatile String wireCampaignSha256;
        private volatile String wireGameDataSha256;
        private volatile String failureCategory;
        private String incomingKind = "inbound-frame";
        private final Map<DisconnectHandler, DisconnectHandler> disconnectHandlers = new HashMap<>();

        Guard(LocalPlayer player, Connection delegate, PassiveFixture passive, ConnectedRehearsal rehearsal) {
            this.delegate = Objects.requireNonNull(delegate);
            this.passive = passive;
            this.rehearsal = rehearsal;
            username = player.getName();
            runner = passive == null && RUNNER.equals(username);
            if (!Boolean.getBoolean("maptool.stageOne") || (passive == null ? !runner && !OBSERVER.equals(username)
                    : !"client".equals(System.getProperty("isolated.mode"))
                        || !(rehearsal == null ? "sixc-observer" : PF2E_RUNNER).equals(username))
                    || !username.equals(delegate.getId()))
                throw new IllegalArgumentException("Fixed synthetic fixture identity required");
            reference = passive == null ? NativeProbeLibrary.reference() : passive.reference();
            assetKey = reference.assetKey();
            probeArchive = passive == null ? NativeProbeLibrary.archive() : null;
            receivedDigest = passive == null ? null : digest();
            heartbeatFrame = Message.newBuilder().setHeartbeatMsg(
                    HeartbeatMsg.newBuilder().setData(delegate.getId())).build().toByteArray();
            assetFrame = Message.newBuilder().setGetAssetMsg(
                    GetAssetMsg.newBuilder().setAssetId(assetKey)).build().toByteArray();
        }

        boolean mayFetchAsset() { return runner || passive != null; }

        private IllegalStateException reject() {
            if (failureCategory == null) failureCategory = "outbound";
            clean = false;
            StageOne.fail("Connected fixture outbound traffic rejected");
            return new IllegalStateException("Connected fixture outbound traffic rejected");
        }

        private void rejectInbound() {
            rejectInbound(incomingKind);
        }

        private void rejectInbound(String category) {
            if (failureCategory == null) failureCategory = category;
            clean = false;
            StageOne.fail("Connected fixture inbound traffic rejected");
        }

        void requireConnected() {
            if (!clean || StageOne.failure.get() != null || client.getState() != State.Connected || !isAlive())
                throw reject();
        }

        synchronized void grantRehearsal() {
            requireConnected();
            if (!EventQueue.isDispatchThread() || rehearsal == null || rehearsalGranted || !assetComplete
                    || closing || !client.rehearsalCampaignMatches() || !client.rosterMatches())
                throw reject();
            rehearsalGranted = true;
        }

        synchronized void beforeWrite(String type, String namespace, String property) {
            requireConnected();
            if (!EventQueue.isDispatchThread() || rehearsal == null || !rehearsalGranted
                    || pendingWrite != null || rehearsalWrites >= 23 || closing)
                throw reject();
            try { rehearsal.effects().beforeWrite(type, namespace, property); }
            catch (RuntimeException failure) { throw reject(); }
            pendingWrite = new WriteTarget(type, namespace, property);
            writeAccepted = false;
            rehearsalArmedWrites++;
            observeWrite(WriteStage.ARMED);
        }

        synchronized void updateData(ServerCommand nativeCommands, String type, String namespace, GameDataValueDto value) {
            requireConnected();
            if (!rehearsalGranted || pendingWrite == null || closing || writeAccepted || writeCommand.get() != null
                    || !new WriteTarget(type, namespace, value.getName()).equals(pendingWrite))
                throw reject();
            try {
                observeWrite(WriteStage.NOTIFICATION_PAIRED);
                rehearsal.effects().acceptWrite(type, namespace, value);
                observeWrite(WriteStage.NOTIFICATION_ACCEPTED);
                writeCommand.set(Message.newBuilder().setUpdateDataMsg(UpdateDataMsg.newBuilder()
                        .setType(type).setNamespace(namespace).setValue(value)).build().toByteArray());
                observeWrite(WriteStage.ENCODER_ENTERED);
                nativeCommands.updateData(type, namespace, value);
                if (writeCommand.get() != null || !writeAccepted) throw reject();
                observeWrite(WriteStage.COMMAND_RETURNED);
            } catch (RuntimeException failure) {
                throw reject();
            } finally {
                writeCommand.remove();
            }
        }

        synchronized void afterWrite() {
            requireConnected();
            if (!EventQueue.isDispatchThread() || pendingWrite == null || !writeAccepted || closing)
                throw reject();
            try { rehearsal.effects().afterWrite(); }
            catch (RuntimeException failure) { throw reject(); }
            observeWrite(WriteStage.SCRIPT_WRITE_COMPLETED);
            cancelPendingWrite();
        }

        private void observeWrite(WriteStage stage) {
            if (rehearsal.observeWrite() == null) return;
            try { rehearsal.observeWrite().accept(stage, pendingWrite.property()); }
            catch (RuntimeException failure) { throw reject(); }
        }

        synchronized void cancelPendingWrite() {
            pendingWrite = null;
            writeAccepted = false;
        }

        @Override public synchronized void sendMessage(Object channel, byte[] bytes) {
            if (!clean || channel != null || bytes == null || !isAlive()) throw reject();
            byte[] frame = bytes.clone();
            boolean writeFrame = false;
            if (client.getState() == State.Started) {
                if (!validHandshake(frame)) throw reject();
                handshakeFrames++;
            } else {
                requireConnected();
                if (handshakeFrames != 2) throw reject();
                // HeartbeatTask uses the concrete native command implementation internally,
                // so its wire frame must also be accepted without crossing our command proxy.
                if (!Arrays.equals(frame, heartbeatFrame)) {
                    var armedFrame = writeCommand.get();
                    if (armedFrame != null) {
                        if (rehearsal == null || !rehearsalGranted || closing || pendingWrite == null || writeAccepted)
                            throw reject();
                        observeWrite(WriteStage.FRAME_OBSERVED);
                        if (!Arrays.equals(frame, armedFrame)) throw reject();
                        observeWrite(WriteStage.EXACT_NOTIFICATION);
                        writeCommand.remove();
                        try { rehearsal.verifyFrame().accept(frame.clone()); }
                        catch (RuntimeException failure) { throw reject(); }
                        observeWrite(WriteStage.EXACT_BASELINE);
                        writeAccepted = true;
                        writeFrame = true;
                    } else {
                        if (!mayFetchAsset() || !campaignReceived || assetRequested || !Boolean.TRUE.equals(assetCommand.get())
                                || !Arrays.equals(frame, assetFrame)) throw reject();
                        assetRequested = true;
                    }
                }
            }
            if (writeFrame) observeWrite(WriteStage.DELEGATE_ENTERED);
            try { delegate.sendMessage(null, frame); }
            catch (RuntimeException failure) { throw reject(); }
            if (writeFrame) {
                rehearsalWrites++;
                observeWrite(WriteStage.DELEGATE_RETURNED);
            }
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
            incomingKind = "inbound-frame";
            if (!username.equals(id) || bytes == null || activeHandler == null) {
                rejectInbound();
                return;
            }
            byte[] frame = bytes.clone();
            try {
                var handler = activeHandler;
                if (handler instanceof ClientHandshake) {
                    incomingKind = "inbound-handshake";
                    if (closing || !validIncomingHandshake(frame)) {
                        rejectInbound();
                        return;
                    }
                    nativeHandshake.set(true);
                    try { handler.handleMessage(id, frame); }
                    finally { nativeHandshake.remove(); }
                } else {
                    incomingKind = "inbound-application";
                    if (!successReceived || !validIncomingApplication(frame)) {
                        rejectInbound();
                        return;
                    }
                    handler.handleMessage(id, frame);
                }
            } catch (IOException | RuntimeException | LinkageError failure) {
                rejectInbound();
            }
        }

        private boolean validIncomingHandshake(byte[] frame) throws IOException {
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
                if (!entry.getDetails().getNamespace().equals(reference.namespace())
                        || !entry.getDetails().getVersion().equals(reference.version())
                        || !entry.getMd5Hash().equals(reference.assetKey())) return false;
                if (passive != null) {
                    if (!ordinaryData(result.getGameDataDto(), reference.namespace())) return false;
                    wireGameDataSha256 = wireDigest(result.getGameDataDto());
                }
                successReceived = true;
                return true;
            }
            return false;
        }

        private boolean validIncomingApplication(byte[] frame) throws IOException {
            var message = Message.parseFrom(frame);
            incomingKind = "inbound-" + message.getMessageTypeCase().name();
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
                    if (passive != null) {
                        var campaign = message.getSetCampaignMsg().getCampaign();
                        if (!passive.campaignIdSha256().equals(sha256(campaign.getId().getBytes(StandardCharsets.UTF_8))))
                            return false;
                        wireCampaignSha256 = wireDigest(campaign);
                    }
                    campaignReceived = true;
                    return true;
                }
                case UPDATE_PLAYER_STATUS_MSG -> {
                    var status = message.getUpdatePlayerStatusMsg();
                    return roster.contains(status.getPlayer()) && validStatusMap(status.getZoneGuid());
                }
                case START_ASSET_TRANSFER_MSG -> {
                    if (closing || !mayFetchAsset() || !assetRequested || assetHeaderReceived
                            || !message.getStartAssetTransferMsg().hasHeader()) return false;
                    var header = message.getStartAssetTransferMsg().getHeader();
                    if (!assetKey.equals(header.getId()) || (passive == null ? header.getSize() != probeArchive.length
                            : header.getSize() <= 0 || header.getSize() > 64L * 1024 * 1024)) return false;
                    assetSize = header.getSize();
                    assetHeaderReceived = true;
                    return true;
                }
                case UPDATE_ASSET_TRANSFER_MSG -> {
                    if (closing || !assetHeaderReceived || !message.getUpdateAssetTransferMsg().hasChunk()) return false;
                    var chunk = message.getUpdateAssetTransferMsg().getChunk();
                    var data = chunk.getData();
                    if (!assetKey.equals(chunk.getId()) || data.isEmpty()
                            || data.size() > assetSize - assetBytesReceived) return false;
                    if (passive == null) {
                        for (int i = 0; i < data.size(); i++) {
                            if (data.byteAt(i) != probeArchive[assetBytesReceived + i]) return false;
                        }
                    } else {
                        receivedDigest.update(data.asReadOnlyByteBuffer());
                    }
                    assetBytesReceived += data.size();
                    if (assetBytesReceived == assetSize) {
                        if (passive != null && !passive.archiveSha256().equals(HexFormat.of().formatHex(receivedDigest.digest())))
                            return false;
                        assetComplete = true;
                    }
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
            if (opened && !delegate.isAlive()) rejectInbound("disconnect-before-close");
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
                    if (!receiver.join(java.time.Duration.ofSeconds(5))) rejectInbound("receiver-close-timeout");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    rejectInbound("receiver-close-interrupted");
                }
            }
        }

        @Override public void close() {
            if (!closing) rejectInbound("unexpected-close");
            if (opened) delegate.close();
        }
        @Override public boolean isAlive() {
            boolean alive = opened && delegate.isAlive();
            if (opened && !alive && !closing) rejectInbound("disconnect");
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
                if (!closing) rejectInbound("disconnect");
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
