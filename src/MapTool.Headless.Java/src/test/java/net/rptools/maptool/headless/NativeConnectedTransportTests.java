// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.ByteString;
import java.awt.EventQueue;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import net.rptools.clientserver.ActivityListener;
import net.rptools.clientserver.simple.DisconnectHandler;
import net.rptools.clientserver.simple.MessageHandler;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.library.proto.AddOnLibraryDto;
import net.rptools.maptool.model.library.proto.AddOnLibraryListDto;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.server.proto.*;
import net.rptools.maptool.util.cipher.CipherUtil;

/** Real native client handshake and command code with an in-memory synthetic server. */
final class NativeConnectedTransportTests {
    static final String TEST_PASSWORD = "sixb-offline-test-password";
    private static final String OWNER = "sixb-owner";
    private static final String PLAYER = "sixb-player";

    public static void main(String[] args) {
        try {
            if (args.length != 1) throw new IllegalArgumentException("One transport scenario required");
            run(args[0]);
            System.out.println("PASS connected transport " + args[0]);
            System.exit(0);
        } catch (Throwable error) {
            error.printStackTrace();
            System.exit(1);
        }
    }

    private static void run(String scenario) throws Exception {
        var name = scenario.startsWith("observer") ? NativeConnectedFixtureClient.OBSERVER : NativeConnectedFixtureClient.RUNNER;
        var reference = NativeProbeLibrary.reference();
        var libraries = AddOnLibraryListDto.newBuilder();
        boolean invalidHandshake = scenario.equals("addon-duplicate") || scenario.equals("addon-case-duplicate");
        if (invalidHandshake) {
            String namespace = scenario.equals("addon-case-duplicate")
                    ? reference.namespace().toUpperCase(Locale.ROOT) : reference.namespace();
            libraries.addLibraries(addOn(namespace, reference.version(), "0".repeat(32)));
        }
        libraries.addLibraries(addOn(reference.namespace(), reference.version(), reference.assetKey()));
        var success = ConnectionSuccessfulMsg.newBuilder().setRoleDto(RoleDto.GM)
                .setAddOnLibraryListDto(libraries)
                .setGameDataDto(DataStoreDto.newBuilder().setDataStoreType("default")).build();
        var transport = new ScriptedConnection(name, success);
        var client = new NativeConnectedFixtureClient(new LocalPlayer(name, TEST_PASSWORD), transport, OWNER, PLAYER);
        MapTool.initializeStageOne(client);
        try {
            client.start();
            check(client.getState() == MapToolClient.State.Connected && client.getConnection().isAlive()
                    && client.getPlayer().isGM() && client.clean(), "native handshake connected");
            EventQueue.invokeAndWait(() -> check("ready".equals(NativeGameData.status()), "native handshake datastore"));
            if (invalidHandshake) {
                EventQueue.invokeAndWait(() -> check(!NativeAddOns.isOnlyReference(reference)
                        && StageOne.failure.get() != null, "duplicate raw handshake advertisement rejected"));
                rejects(() -> client.getServerCommand().heartbeat(name));
                check(transport.applicationMessages().isEmpty(), "invalid handshake cannot send application frames");
            } else runConnectedScenario(scenario, name, reference, transport, client);
        } finally {
            client.close();
        }
        check(client.getState() == MapToolClient.State.Closed && !client.getConnection().isAlive()
                && !transport.isAlive(), "native client and transport closed");
    }

    private static void runConnectedScenario(String scenario, String name, NativeAddOns.Reference reference,
                                             ScriptedConnection transport, NativeConnectedFixtureClient client) throws Exception {
        EventQueue.invokeAndWait(() -> check(NativeAddOns.isOnlyReference(reference), "exact original add-on advertisement"));
        var key = new MD5Key(NativeProbeLibrary.assetKey());
        var campaign = client.getCampaign();
        var originalLanding = campaign.getLandingMapId();
        if (scenario.equals("runner")) {
            // The guard checks liveness before and after taking ownership of the bytes.
            // Mutate the caller's array at the second check, before frame validation.
            byte[] heartbeat = heartbeatFrame(name);
            transport.afterSecondLivenessCheck(() -> heartbeat[0] = 0);
            client.guardedConnection().sendMessage(heartbeat);
            check(heartbeat[0] == 0 && client.clean(), "caller mutation cannot change private frame");
        } else client.getServerCommand().heartbeat(name);
        switch (scenario) {
            case "runner" -> {
                client.getServerCommand().getAsset(key);
                check(client.assetRequested() && client.clean(), "fixed asset requested exactly once");
            }
            case "observer" -> check(!client.assetRequested() && client.clean(), "passive observer");
            case "observer-asset" -> rejects(() -> client.getServerCommand().getAsset(key));
            case "wrong-asset" -> rejects(() -> client.getServerCommand().getAsset(new MD5Key("0".repeat(32))));
            case "repeated-asset" -> {
                client.getServerCommand().getAsset(key);
                rejects(() -> client.getServerCommand().getAsset(key));
            }
            case "local-first" -> {
                rejects(() -> client.getServerCommand().setLandingMap(new GUID()));
                check(java.util.Objects.equals(originalLanding, campaign.getLandingMapId()), "local-first effect blocked");
            }
            case "raw-peer" -> rejects(() -> client.getConnection().sendMessage(Message.newBuilder()
                    .setExecFunctionMsg(ExecFunctionMsg.getDefaultInstance()).build()));
            case "raw-asset" -> rejects(() -> client.getConnection().sendMessage(Message.newBuilder()
                    .setGetAssetMsg(GetAssetMsg.newBuilder().setAssetId(key.toString())).build()));
            case "raw-channel" -> rejects(() -> client.guardedConnection().sendMessage("unexpected-channel",
                    heartbeatFrame(name)));
            case "malformed" -> rejects(() -> client.guardedConnection().sendMessage(new byte[]{(byte) 0xff}));
            case "unknown" -> {
                // A valid heartbeat with an unknown protobuf field appended must not pass.
                byte[] heartbeat = heartbeatFrame(name);
                byte[] unknown = Arrays.copyOf(heartbeat, heartbeat.length + 3);
                unknown[heartbeat.length] = (byte) 0xa0; // field 100, varint
                unknown[heartbeat.length + 1] = 6;
                unknown[heartbeat.length + 2] = 1;
                rejects(() -> client.guardedConnection().sendMessage(unknown));
            }
            case "wrong-heartbeat" -> rejects(() -> client.getServerCommand().heartbeat("wrong-id"));
            case "raw-join" -> {
                transport.deliver(roster(name, "GM"));
                transport.deliver(roster(name, "PLAYER"));
                EventQueue.invokeAndWait(() -> check(StageOne.failure.get() != null, "duplicate role drift rejected"));
            }
            case "roster" -> {
                transport.deliver(roster(name, "GM"));
                transport.deliver(roster(OWNER, "GM"));
                transport.deliver(roster(PLAYER, "PLAYER"));
                transport.deliver(roster(name, "GM")); // stock startup self broadcast
                EventQueue.invokeAndWait(() -> check(client.rosterMatches(), "exact native roster"));
            }
            case "addon-repeat-add" -> transport.deliver(Message.newBuilder().setAddAddOnLibraryMsg(
                    AddAddOnLibraryMsg.newBuilder().addAddOns(TransferableAddOnLibraryDto.newBuilder()
                            .setNamespace(reference.namespace()).setVersion(reference.version())
                            .setAssetKey(reference.assetKey()))).build());
            case "addon-noop-remove" -> transport.deliver(Message.newBuilder().setRemoveAddOnLibraryMsg(
                    RemoveAddOnLibraryMsg.newBuilder().addNamespaces("fixture.unrelated")).build());
            case "addon-clear" -> transport.deliver(Message.newBuilder().setRemoveAllAddOnLibrariesMsg(
                    RemoveAllAddOnLibrariesMsg.getDefaultInstance()).build());
            default -> throw new IllegalArgumentException("Unknown transport scenario");
        }
        boolean assetAllowed = scenario.equals("runner") || scenario.equals("repeated-asset");
        var expected = assetAllowed
                ? List.of(Message.MessageTypeCase.HEARTBEAT_MSG, Message.MessageTypeCase.GET_ASSET_MSG)
                : List.of(Message.MessageTypeCase.HEARTBEAT_MSG);
        check(transport.applicationMessages().equals(expected), "only expected application messages reached transport");
        if (scenario.startsWith("addon-")) {
            EventQueue.invokeAndWait(() -> check(!NativeAddOns.isOnlyReference(reference)
                    && StageOne.failure.get() != null, "add-on notification permanently rejects eligibility"));
            rejects(() -> client.getServerCommand().heartbeat(name));
        }
        if (!List.of("runner", "observer", "roster", "raw-join").contains(scenario)) {
            check(!client.clean() && StageOne.failure.get() != null, "violation permanently recorded");
            rejects(() -> client.getServerCommand().heartbeat(name));
            check(transport.applicationMessages().equals(expected), "guard remains closed after violation");
        }
    }

    private static AddOnLibraryListDto.AddOnLibraryEntryDto addOn(String namespace, String version, String key) {
        return AddOnLibraryListDto.AddOnLibraryEntryDto.newBuilder().setMd5Hash(key)
                .setDetails(AddOnLibraryDto.newBuilder().setNamespace(namespace).setVersion(version)).build();
    }

    private static Message roster(String name, String role) {
        return Message.newBuilder().setPlayerConnectedMsg(PlayerConnectedMsg.newBuilder()
                .setPlayer(PlayerDto.newBuilder().setName(name).setRole(role))).build();
    }

    private static byte[] heartbeatFrame(String id) {
        return Message.newBuilder().setHeartbeatMsg(HeartbeatMsg.newBuilder().setData(id)).build().toByteArray();
    }

    private static void check(boolean result, String description) {
        if (!result) throw new AssertionError(description);
    }

    private static void rejects(Runnable action) {
        try { action.run(); }
        catch (IllegalStateException expected) { return; }
        throw new AssertionError("Unexpected transport acceptance");
    }

    /** Scripted password challenge and server responses, with no network or credential access. */
    static final class ScriptedConnection implements Connection {
        private static final String CHALLENGE_TEXT = "sixb-fixed-challenge";
        private final String name;
        private final ConnectionSuccessfulMsg success;
        private final List<MessageHandler> handlers = new CopyOnWriteArrayList<>();
        private final List<Message.MessageTypeCase> application = new CopyOnWriteArrayList<>();
        private volatile boolean alive;
        private int handshakeFrames;
        private CipherUtil.Key key;
        private boolean serveArchive;
        private Runnable afterLivenessCheck;
        private int checksBeforeCallback;

        ScriptedConnection(String name, ConnectionSuccessfulMsg success) {
            this.name = name;
            this.success = success;
        }

        void serveProbeArchive() { serveArchive = true; }

        List<Message.MessageTypeCase> applicationMessages() { return List.copyOf(application); }

        void afterSecondLivenessCheck(Runnable callback) {
            checksBeforeCallback = 2;
            afterLivenessCheck = callback;
        }

        @Override public void sendMessage(Object channel, byte[] bytes) {
            check(channel == null && alive, "native transport is open");
            try {
                if (handshakeFrames == 0) {
                    var init = HandshakeMsg.parseFrom(bytes).getClientInitMsg();
                    check(init.getPlayerName().equals(name), "native handshake client identity");
                    byte[] salt = CipherUtil.createSalt();
                    byte[] iv = new byte[CipherUtil.CIPHER_BLOCK_SIZE];
                    new java.security.SecureRandom().nextBytes(iv);
                    key = CipherUtil.createKey(TEST_PASSWORD, salt);
                    byte[] challenge = CipherUtil.createSymmetricEncryptor(key, iv).doFinal(
                            (name + CHALLENGE_TEXT).getBytes(StandardCharsets.UTF_8));
                    handshakeFrames++;
                    deliverBytes(HandshakeMsg.newBuilder().setUseAuthTypeMsg(UseAuthTypeMsg.newBuilder()
                            .setAuthType(AuthTypeEnum.SHARED_PASSWORD).setSalt(ByteString.copyFrom(salt))
                            .setIv(ByteString.copyFrom(iv)).addChallenge(ByteString.copyFrom(challenge))).build().toByteArray());
                } else if (handshakeFrames == 1) {
                    var auth = HandshakeMsg.parseFrom(bytes).getClientAuthMessage();
                    byte[] decoded = CipherUtil.createSymmetricDecryptor(key, auth.getIv().toByteArray())
                            .doFinal(auth.getChallengeResponse().toByteArray());
                    check(new String(decoded, StandardCharsets.UTF_8).equals(new StringBuilder(CHALLENGE_TEXT).reverse().toString()),
                            "native shared-password challenge response");
                    handshakeFrames++;
                    key = null;
                    deliverBytes(HandshakeMsg.newBuilder().setConnectionSuccessfulMsg(success).build().toByteArray());
                } else {
                    var message = Message.parseFrom(bytes);
                    application.add(message.getMessageTypeCase());
                    if (serveArchive && message.hasGetAssetMsg()) {
                        check(NativeProbeLibrary.assetKey().equals(message.getGetAssetMsg().getAssetId()), "fixed archive requested");
                        var archive = NativeProbeLibrary.archive();
                        deliver(Message.newBuilder().setStartAssetTransferMsg(StartAssetTransferMsg.newBuilder()
                                .setHeader(AssetTransferHeaderDto.newBuilder().setId(NativeProbeLibrary.assetKey())
                                        .setName("sixb-probe").setSize(archive.length))).build());
                        deliver(Message.newBuilder().setUpdateAssetTransferMsg(UpdateAssetTransferMsg.newBuilder()
                                .setChunk(AssetChunkDto.newBuilder().setId(NativeProbeLibrary.assetKey())
                                        .setData(ByteString.copyFrom(archive)))).build());
                    }
                }
            } catch (Exception error) {
                throw new AssertionError("Scripted transport response failed", error);
            }
        }

        void deliver(Message message) {
            check(handshakeFrames == 2, "handshake completed before application message");
            deliverBytes(message.toByteArray());
        }

        private void deliverBytes(byte[] bytes) {
            check(alive && handlers.size() == 1, "exact native message handler installed");
            for (var handler : handlers) handler.handleMessage(name, bytes);
        }

        @Override public void open() { alive = true; }
        @Override public void close() { alive = false; }
        @Override public boolean isAlive() {
            if (afterLivenessCheck != null && --checksBeforeCallback == 0) {
                var callback = afterLivenessCheck;
                afterLivenessCheck = null;
                callback.run();
            }
            return alive;
        }
        @Override public String getId() { return name; }
        @Override public String getError() { return null; }
        @Override public void addMessageHandler(MessageHandler handler) { handlers.add(handler); }
        @Override public void removeMessageHandler(MessageHandler handler) { handlers.remove(handler); }
        @Override public void addDisconnectHandler(DisconnectHandler handler) {}
        @Override public void removeDisconnectHandler(DisconnectHandler handler) {}
        @Override public void addActivityListener(ActivityListener listener) {}
        @Override public void removeActivityListener(ActivityListener listener) {}
    }
}
