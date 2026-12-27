// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.ByteString;
import java.awt.EventQueue;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import net.rptools.clientserver.ActivityListener;
import net.rptools.clientserver.simple.DisconnectHandler;
import net.rptools.clientserver.simple.MessageHandler;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Campaign;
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
        boolean duplicateHandshake = scenario.equals("addon-duplicate") || scenario.equals("addon-case-duplicate");
        if (duplicateHandshake) {
            String namespace = scenario.equals("addon-case-duplicate")
                    ? reference.namespace().toUpperCase(Locale.ROOT) : reference.namespace();
            libraries.addLibraries(addOn(namespace, reference.version(), "0".repeat(32)));
        }
        libraries.addLibraries(addOn(reference.namespace(), reference.version(), reference.assetKey()));
        boolean wrongPassword = scenario.equals("incorrect-password-challenge");
        boolean playerRole = scenario.equals("player-role");
        var success = ConnectionSuccessfulMsg.newBuilder().setRoleDto(playerRole ? RoleDto.PLAYER : RoleDto.GM)
                .setAddOnLibraryListDto(libraries)
                .setGameDataDto(DataStoreDto.newBuilder().setDataStoreType("default")).build();
        var transport = new ScriptedConnection(name, success);
        if (playerRole) {
            // The restricted fixture guard denies player-role frames before the native
            // handshake sees them. Exercise the production client's check directly.
            var client = new MapToolClient(new LocalPlayer(name, TEST_PASSWORD), transport);
            MapTool.initializeStageOne(client);
            try {
                client.start();
                check(transport.awaitHandshake(), "player-role handshake completed");
                check("Server granted player role".equals(StageOne.failure.get()), "player role classified separately");
                check(!client.getPlayer().isGM(), "player role does not grant GM access");
                check(transport.applicationMessages().isEmpty(), "player role cannot send application frames");
            } finally {
                client.close();
            }
            return;
        }
        boolean invalidHandshake = duplicateHandshake || scenario.equals("authentication-failure")
                || scenario.equals("handshake-disconnect") || wrongPassword;
        if (scenario.startsWith("async-") || invalidHandshake) transport.asynchronousHandshake(scenario);
        var client = new NativeConnectedFixtureClient(
                new LocalPlayer(name, wrongPassword ? "synthetic-incorrect-password" : TEST_PASSWORD),
                transport, OWNER, PLAYER);
        MapTool.initializeStageOne(client);
        try {
            client.start();
            check(transport.awaitHandshake(), "scripted native handshake completed or failed");
            if (invalidHandshake) {
                check(!client.clean() && StageOne.failure.get() != null, "invalid handshake permanently rejected");
                if (wrongPassword) {
                    check("Password challenges did not authenticate".equals(StageOne.failure.get()),
                            "locally rejected password challenge classified");
                    check(transport.handshakeFrames == 1, "no password challenge response sent");
                }
                rejects(() -> client.getServerCommand().heartbeat(name));
                check(transport.applicationMessages().isEmpty(), "invalid handshake cannot send application frames");
                return;
            }
            check(client.getState() == MapToolClient.State.Connected && client.getConnection().isAlive()
                    && client.getPlayer().isGM() && client.clean(), "native handshake connected");
            EventQueue.invokeAndWait(() -> check("ready".equals(NativeGameData.status()), "native handshake datastore"));
            runConnectedScenario(scenario, name, reference, transport, client);
        } finally {
            client.close();
        }
        check(client.getState() == MapToolClient.State.Closed && !client.getConnection().isAlive()
                && !transport.isAlive(), "native client and transport closed");
    }

    private static void runConnectedScenario(String scenario, String name, NativeAddOns.Reference reference,
                                             ScriptedConnection transport, NativeConnectedFixtureClient client) throws Exception {
        EventQueue.invokeAndWait(() -> check(NativeAddOns.isOnlyReference(reference), "exact original add-on advertisement"));
        if (!List.of("roster", "raw-join").contains(scenario)) {
            startup(transport, name);
            EventQueue.invokeAndWait(() -> check(client.rosterMatches() && StageOne.campaignGeneration() == 1,
                    "complete native startup"));
            EventQueue.invokeAndWait(() -> {
                var status = (java.util.Map<?, ?>) NativeAdapter.execute(client, "get_observer_status", new com.google.gson.JsonObject());
                check(status.get("connected").equals(true) && status.get("role").equals("GM")
                        && status.get("state").equals("Connected") && status.get("synchronizing").equals(false)
                        && status.get("passiveRuntimeReady").equals(true) && status.get("executionReady").equals(false)
                        && status.get("gameDataStatus").equals("ready"), "connected observer status");
                check(status.get("campaign").equals(NativeAdapter.campaign(client)), "observer campaign summary");
            });
        }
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
            case "async-handshake" -> check(client.clean(), "asynchronous handshake and startup");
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
            case "status" -> {
                transport.deliver(Message.newBuilder().setUpdatePlayerStatusMsg(UpdatePlayerStatusMsg.newBuilder()
                        .setPlayer(PLAYER).setZoneGuid("").setLoaded(false)).build());
                EventQueue.invokeAndWait(() -> check(client.clean(), "known native status permitted"));
            }
            case "inbound-peer" -> transport.deliver(Message.newBuilder().setExecFunctionMsg(
                    ExecFunctionMsg.newBuilder().setSource(OWNER).setTarget(PLAYER).setFunctionName("fixture.invalid")).build());
            case "inbound-peer-link" -> transport.deliver(Message.newBuilder().setExecLinkMsg(
                    ExecLinkMsg.newBuilder().setSource(OWNER).setTarget(PLAYER).setLink("fixture-invalid")).build());
            case "inbound-asset", "observer-inbound-asset" -> transport.deliver(assetHeader());
            case "wrong-inbound-chunk" -> {
                EventQueue.invokeAndWait(() -> NativeLibraryAssets.request(NativeProbeLibrary.parameters(),
                        client.getServerCommand()::getAsset));
                transport.deliver(assetHeader());
                byte[] bytes = NativeProbeLibrary.archive();
                bytes[0] ^= 1;
                transport.deliver(assetChunk(bytes));
                transport.deliver(assetChunk(NativeProbeLibrary.archive()));
            }
            case "campaign-drift" -> {
                var original = client.getCampaign().toDto();
                transport.deliver(Message.newBuilder().setSetCampaignMsg(SetCampaignMsg.newBuilder()
                        .setCampaign(original.toBuilder().setName("changed"))).build());
                transport.deliver(Message.newBuilder().setSetCampaignMsg(SetCampaignMsg.newBuilder()
                        .setCampaign(original)).build());
                EventQueue.invokeAndWait(() -> check(StageOne.campaignGeneration() == 1, "changed campaign never applied"));
            }
            case "datastore-drift" -> {
                transport.deliver(Message.newBuilder().setRemoveDataStoreMsg(RemoveDataStoreMsg.getDefaultInstance()).build());
                transport.deliver(Message.newBuilder().setUpdateDataStoreMsg(UpdateDataStoreMsg.newBuilder()
                        .setStore(DataStoreDto.newBuilder().setDataStoreType("default"))).build());
                EventQueue.invokeAndWait(() -> check("ready".equals(NativeGameData.status()), "datastore drift rejected before application"));
            }
            case "inbound-malformed" -> transport.deliverBytes(new byte[]{(byte) 0xff});
            case "cleanup-inbound" -> {
                transport.deliverDuringClose(Message.newBuilder().setRemoveDataStoreMsg(RemoveDataStoreMsg.getDefaultInstance()).build());
                client.close();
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
        boolean assetAllowed = List.of("runner", "repeated-asset", "wrong-inbound-chunk").contains(scenario);
        var expected = assetAllowed
                ? List.of(Message.MessageTypeCase.HEARTBEAT_MSG, Message.MessageTypeCase.GET_ASSET_MSG)
                : List.of(Message.MessageTypeCase.HEARTBEAT_MSG);
        check(transport.applicationMessages().equals(expected), "only expected application messages reached transport");
        if (scenario.startsWith("addon-")) {
            EventQueue.invokeAndWait(() -> check(NativeAddOns.isOnlyReference(reference)
                    && StageOne.failure.get() != null, "add-on notification permanently rejects eligibility"));
            rejects(() -> client.getServerCommand().heartbeat(name));
        }
        if (!List.of("runner", "observer", "roster", "status", "async-handshake").contains(scenario)) {
            check(!client.clean() && StageOne.failure.get() != null, "violation permanently recorded");
            rejects(() -> client.getServerCommand().heartbeat(name));
            check(transport.applicationMessages().equals(expected), "guard remains closed after violation");
        }
    }

    private static void startup(ScriptedConnection transport, String name) {
        transport.deliver(roster(name, "GM"));
        transport.deliver(roster(OWNER, "GM"));
        transport.deliver(roster(PLAYER, "PLAYER"));
        transport.deliver(roster(name, "GM"));
        transport.deliver(Message.newBuilder().setSetCampaignMsg(SetCampaignMsg.newBuilder()
                .setCampaign(new Campaign().toDto())).build());
    }

    private static Message assetHeader() {
        return Message.newBuilder().setStartAssetTransferMsg(StartAssetTransferMsg.newBuilder()
                .setHeader(AssetTransferHeaderDto.newBuilder().setId(NativeProbeLibrary.assetKey())
                        .setName("sixb-probe").setSize(NativeProbeLibrary.archive().length))).build();
    }

    private static Message assetChunk(byte[] bytes) {
        return Message.newBuilder().setUpdateAssetTransferMsg(UpdateAssetTransferMsg.newBuilder()
                .setChunk(AssetChunkDto.newBuilder().setId(NativeProbeLibrary.assetKey())
                        .setData(ByteString.copyFrom(bytes)))).build();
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
        private final List<DisconnectHandler> disconnectHandlers = new CopyOnWriteArrayList<>();
        private final List<Message.MessageTypeCase> application = new CopyOnWriteArrayList<>();
        private final CountDownLatch handshakeDone = new CountDownLatch(1);
        private volatile boolean alive;
        private int handshakeFrames;
        private CipherUtil.Key key;
        private String archiveMode;
        private String handshakeMode;
        private volatile Thread assetWorker;
        private Message closeMessage;
        private Runnable afterLivenessCheck;
        private int checksBeforeCallback;

        ScriptedConnection(String name, ConnectionSuccessfulMsg success) {
            this.name = name;
            this.success = success;
        }

        void serveProbeArchive() { serveProbeArchive("runner"); }

        void serveProbeArchive(String mode) { archiveMode = mode; }

        void asynchronousHandshake(String mode) { handshakeMode = mode; }

        boolean awaitHandshake() throws InterruptedException { return handshakeDone.await(10, TimeUnit.SECONDS); }

        void deliverDuringClose(Message message) { closeMessage = message; }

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
                    var request = HandshakeMsg.newBuilder().setUseAuthTypeMsg(UseAuthTypeMsg.newBuilder()
                            .setAuthType(AuthTypeEnum.SHARED_PASSWORD).setSalt(ByteString.copyFrom(salt))
                            .setIv(ByteString.copyFrom(iv)).addChallenge(ByteString.copyFrom(challenge))).build().toByteArray();
                    if (handshakeMode == null) deliverBytes(request);
                    else Thread.ofVirtual().start(() -> {
                        if (handshakeMode.equals("handshake-disconnect")) {
                            disconnect();
                            handshakeDone.countDown();
                        } else {
                            deliverBytes(request);
                            if (handshakeMode.equals("incorrect-password-challenge")) handshakeDone.countDown();
                        }
                    });
                } else if (handshakeFrames == 1) {
                    var auth = HandshakeMsg.parseFrom(bytes).getClientAuthMessage();
                    byte[] decoded = CipherUtil.createSymmetricDecryptor(key, auth.getIv().toByteArray())
                            .doFinal(auth.getChallengeResponse().toByteArray());
                    check(new String(decoded, StandardCharsets.UTF_8).equals(new StringBuilder(CHALLENGE_TEXT).reverse().toString()),
                            "native shared-password challenge response");
                    handshakeFrames++;
                    key = null;
                    var response = handshakeMode != null && handshakeMode.equals("authentication-failure")
                            ? HandshakeMsg.newBuilder().setHandshakeResponseCodeMsg(HandshakeResponseCodeMsg.INVALID_PASSWORD)
                            : HandshakeMsg.newBuilder().setConnectionSuccessfulMsg(success);
                    deliverBytes(response.build().toByteArray());
                    handshakeDone.countDown();
                } else {
                    var message = Message.parseFrom(bytes);
                    application.add(message.getMessageTypeCase());
                    if (archiveMode != null && message.hasGetAssetMsg()) {
                        check(NativeProbeLibrary.assetKey().equals(message.getGetAssetMsg().getAssetId()), "fixed archive requested");
                        assetWorker = Thread.ofVirtual().start(this::transferArchive);
                    }
                }
            } catch (Exception error) {
                throw new AssertionError("Scripted transport response failed", error);
            }
        }

        private void transferArchive() {
            var archive = NativeProbeLibrary.archive();
            int middle = archive.length / 2;
            deliver(assetHeader());
            deliver(assetChunk(Arrays.copyOfRange(archive, 0, middle)));
            if (archiveMode.equals("interrupted-transfer")) {
                disconnect();
                return;
            }
            if (archiveMode.equals("incomplete-transfer")) return;
            deliver(assetChunk(Arrays.copyOfRange(archive, middle, archive.length)));
            if (archiveMode.equals("late-transfer")) deliver(assetChunk(new byte[]{archive[0]}));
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
        private void disconnect() {
            alive = false;
            for (var handler : disconnectHandlers) handler.handleDisconnect(this);
        }

        @Override public void close() {
            if (alive && closeMessage != null) {
                var message = closeMessage;
                closeMessage = null;
                deliver(message);
            }
            if (alive) disconnect();
            var worker = assetWorker;
            if (worker != null && worker != Thread.currentThread()) {
                try { check(worker.join(java.time.Duration.ofSeconds(5)), "asset worker stopped"); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new AssertionError(interrupted); }
            }
        }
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
        @Override public void addDisconnectHandler(DisconnectHandler handler) { disconnectHandlers.add(handler); }
        @Override public void removeDisconnectHandler(DisconnectHandler handler) { disconnectHandlers.remove(handler); }
        @Override public void addActivityListener(ActivityListener listener) {}
        @Override public void removeActivityListener(ActivityListener listener) {}
    }
}
