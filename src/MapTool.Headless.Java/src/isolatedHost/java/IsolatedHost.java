package net.rptools.maptool.isolatedhost;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.protobuf.CodedOutputStream;
import com.google.protobuf.MessageLite;
import java.awt.AWTEvent;
import java.awt.Dialog;
import java.awt.EventQueue;
import java.awt.Toolkit;
import java.awt.event.WindowEvent;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Collection;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.client.AppActions;
import net.rptools.maptool.client.AppPreferences;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.headless.CampaignPreflight;
import net.rptools.maptool.headless.HostCopyFields;
import net.rptools.maptool.headless.HostCopyTransition;
import net.rptools.maptool.headless.IsolatedNetworkGuard;
import net.rptools.maptool.headless.IsolatedPf2eWrites;
import net.rptools.maptool.headless.IsolatedPreferencesFactory;
import net.rptools.maptool.model.AssetManager;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.data.DataType;
import net.rptools.maptool.model.gamedata.data.DataValue;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.gamedata.proto.GameDataDto;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.model.player.PlayerDatabaseFactory;
import net.rptools.maptool.server.MapToolServer;
import net.rptools.maptool.server.ServerConfig;
import net.rptools.maptool.server.ServerPolicy;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.ClientAuthMsg;
import net.rptools.maptool.server.proto.ClientInitMsg;
import net.rptools.maptool.server.proto.ConnectionSuccessfulMsg;
import net.rptools.maptool.server.proto.GetAssetMsg;
import net.rptools.maptool.server.proto.HandshakeMsg;
import net.rptools.maptool.server.proto.HeartbeatMsg;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.UpdateDataMsg;

/** Entry point for a disposable native desktop host. Compiled only in the host source set. */
public final class IsolatedHost {
    private static final AtomicBoolean failed = new AtomicBoolean();
    private static final AtomicBoolean loadPermitted = new AtomicBoolean();
    private static final AtomicBoolean loadStarted = new AtomicBoolean();
    private static final AtomicBoolean loaded = new AtomicBoolean();
    private static final AtomicBoolean ready = new AtomicBoolean();
    private static final AtomicBoolean stopping = new AtomicBoolean();
    private static final AtomicInteger pendingCallbacks = new AtomicInteger();
    private static final AtomicInteger blockedPeers = new AtomicInteger();
    private static final AtomicInteger deferredSelfBlocked = new AtomicInteger();
    private static final AtomicInteger completedCallbacks = new AtomicInteger();
    private static volatile Path report;
    private static boolean reportCreated;
    private static Path campaign;
    private static String requiredNamespace;
    private static String gmPassword;
    private static String playerPassword;
    private static String hostName;
    private static volatile boolean expectedNamespaceSeen;
    private static volatile Snapshot hostBaseline;
    private static final String OBSERVER = "sixc-observer";
    private static final String RUNNER = "sixc-runner";
    private static final String PF2E_ASSET = "c6708ef88cbd167a4f45a29d880d75b4";
    private static boolean guarded;
    private static boolean ordinary;
    private static volatile String sessionName = OBSERVER;
    private static volatile int sessionNumber;
    private static volatile boolean runnerArmed;
    private static IsolatedPf2eWrites serverWrites;
    private static IsolatedPf2eWrites desktopWrites;
    private static final AtomicInteger importedWrites = new AtomicInteger();
    private static final ConcurrentLinkedQueue<AcceptedWrite> forwardedWrites = new ConcurrentLinkedQueue<>();
    private static volatile PendingImport pendingImport;
    private static volatile boolean armed;
    private static volatile Connection observer;
    private static volatile boolean authenticated;
    private static volatile boolean admitted;
    private static volatile boolean departed;
    private static final AtomicInteger assetRequests = new AtomicInteger();
    private static final AtomicInteger handshakeFrames = new AtomicInteger();
    private static final AtomicInteger rosterJoins = new AtomicInteger();
    private static final AtomicInteger rosterLeaves = new AtomicInteger();
    private static volatile String wireGameDataSha256;
    private static volatile String normalizedWireGameDataSha256;
    private static volatile String wireCampaignSha256;
    private static String archiveSha256;

    private IsolatedHost() {}

    public static void main(String[] args) {
        try {
            if (args.length != 3 && args.length != 4) throw new IllegalArgumentException("Invalid host arguments");
            campaign = Path.of(args[0]).normalize();
            report = Path.of(args[1]);
            requiredNamespace = args[2].toLowerCase(Locale.ROOT);
            guarded = args.length == 4;
            ordinary = guarded && "ordinary".equals(args[3]);
            if (guarded && ((!ordinary && !"passive".equals(args[3])) || !"ca.pz2e".equals(requiredNamespace)
                    || !"pf2eTestCampaign.cmpgn".equals(campaign.getFileName().toString()))) {
                throw new IllegalArgumentException("Invalid guarded host target");
            }
            if (!campaign.isAbsolute() || !report.isAbsolute()) {
                throw new IllegalArgumentException("Invalid host paths");
            }
            Files.createFile(report);
            reportCreated = true;
            IsolatedNetworkGuard.requireMode("host");
            if (!IsolatedPreferencesFactory.isActive()) throw new IllegalStateException("Preferences not isolated");
            if (java.awt.GraphicsEnvironment.isHeadless()) throw new IllegalStateException("Graphical host unavailable");
            // The normal LaunchInstructions updater is bypassed by our direct MapTool.main call.
            AppPreferences.skipAutoUpdate.set(true);
            var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            gmPassword = input.readLine();
            playerPassword = input.readLine();
            if (gmPassword == null || playerPassword == null || gmPassword.length() < 24
                    || playerPassword.length() < 24 || gmPassword.equals(playerPassword)) {
                throw new IllegalArgumentException("Disposable credentials invalid");
            }
            hostName = "codex-host-" + UUID.randomUUID();
            Thread.setDefaultUncaughtExceptionHandler((thread, error) -> abort("uncaught host exception", error));
            Toolkit.getDefaultToolkit().addAWTEventListener(event -> {
                if (event instanceof WindowEvent window && event.getID() == WindowEvent.WINDOW_OPENED
                        && window.getWindow() instanceof Dialog dialog) {
                    var record = event("unexpectedDialog");
                    record.addProperty("modal", dialog.isModal());
                    record.addProperty("dialogClass", dialog.getClass().getName());
                    write(record);
                    abort("unexpected desktop dialog");
                }
            }, AWTEvent.WINDOW_EVENT_MASK);
            var control = new Thread(() -> control(input), "isolated-host-control");
            control.setDaemon(true);
            control.start();
            write(event("starting"));
            // The overlay class is loaded from compiled classes rather than the JAR manifest.
            MapTool.main(new String[]{"--version", "1.18.9"});
        } catch (Throwable error) {
            abort("host startup failed", error);
        }
    }

    /** Invoked after stock desktop startup, in place of MRU/recovery/autosave startup. */
    public static void openCampaign() {
        try {
            if ("desktop-check".equals(requiredNamespace)) {
                write(event("desktopReady"));
                System.exit(0);
                return;
            }
            String sha256 = CampaignPreflight.verify(campaign);
            var record = event("campaignPreflight");
            record.addProperty("sha256", sha256);
            write(record);
            if (loadStarted.get() || !loadPermitted.compareAndSet(false, true)) {
                abort("unexpected additional campaign open");
            }
            AppActions.loadCampaign(campaign.toFile());
        } catch (Throwable error) {
            abort("campaign preflight or open failed", error);
        }
    }

    /** Called at the native file-load entry, before locks, background work or campaign changes. */
    public static void requireFileLoad(File file) {
        if (!loadPermitted.compareAndSet(true, false) || !loadStarted.compareAndSet(false, true)
                || file == null || !campaign.equals(file.toPath().toAbsolutePath().normalize())) {
            abort("unexpected campaign load request");
        }
    }

    /** Called immediately before any native library registration and again before readiness. */
    public static void requireInitialized(String namespace) {
        try {
            var normalized = namespace.toLowerCase(Locale.ROOT);
            var flag = new DataStoreManager().getDefaultDataStoreForRemoteUpdate()
                    .getProperty("addon:", normalized, "internal:needsInit").join();
            var record = event("initializationFlag");
            record.addProperty("namespace", normalized);
            record.addProperty("dataType", flag.getDataType().name());
            boolean valid = !flag.isUndefined() && flag.getDataType() == DataType.BOOLEAN;
            if (valid) record.addProperty("value", flag.asBoolean());
            write(record);
            if (!valid || flag.asBoolean()) abort("ordinary initialization requires typed false flag");
            if (normalized.equals(requiredNamespace)) expectedNamespaceSeen = true;
        } catch (Throwable error) {
            abort("unable to verify initialization flag", error);
        }
    }

    public static void callbackScheduled() {
        if (guarded && ready.get()) abort("unexpected callback after host readiness");
        pendingCallbacks.incrementAndGet();
    }

    public static void callbackFinished(Throwable error) {
        if (error != null) abort("ordinary startup callback failed", error);
        completedCallbacks.incrementAndGet();
        if (pendingCallbacks.decrementAndGet() < 0) abort("invalid callback accounting");
    }

    public static void blockedPeer(String kind) {
        var record = event("blockedPeer");
        record.addProperty("kind", kind);
        record.addProperty("count", blockedPeers.incrementAndGet());
        write(record);
        abort("unexpected peer execution attempt");
    }

    /** The one vetted ordinary PF2E onInit deferral is blocked before it reaches the EDT. */
    public static void blockExecFunction(String functionName, List<Object> args, boolean deferred,
                                         Collection<String> targets) {
        if ("ca.pz2e".equals(requiredNamespace) && !ready.get() && !stopping.get()
                && deferred && "ca.pz2e.updateUI".equals(functionName) && args.isEmpty()
                && targets.size() == 1 && "self".equals(targets.iterator().next())
                && deferredSelfBlocked.compareAndSet(0, 1)) {
            var record = event("deferredSelfBlocked");
            record.addProperty("function", "ca.pz2e.updateUI");
            record.addProperty("count", 1);
            write(record);
            return;
        }
        blockedPeer("outboundExecFunction");
    }

    public static void rejectRemoteConnection() {
        write(event("remoteConnectionRejected"));
        abort("unexpected remote socket connection");
    }

    /** The socket server assigns sequential IPv4 loopback connection IDs before native handshake. */
    public static synchronized void claimObserver(Connection connection) {
        if (!guarded || !armed || !ready.get() || stopping.get() || observer != null
                || !validSessionConnectionId(sessionNumber, connection.getId())) {
            connection.close();
            rejectRemoteConnection();
        }
        observer = connection;
    }

    static boolean validSessionConnectionId(int number, String id) {
        return (number == 0 || number == 1) && ("127.0.0.1-" + number).equals(id);
    }

    /** Validate the two native shared-password handshake frames before stock parsing/dispatch. */
    public static void requireObserverHandshake(String id, byte[] bytes) {
        try {
            if (!observerConnection(id) || authenticated || !ready.get() || stopping.get()) {
                throw new IllegalStateException("Observer handshake unavailable");
            }
            var count = handshakeFrames.get();
            if (!validObserverHandshake(count, MapTool.getVersion(), sessionName, bytes)
                    || !handshakeFrames.compareAndSet(count, count + 1)) {
                throw new IllegalStateException("Noncanonical observer handshake frame");
            }
        } catch (Exception error) {
            abort("observer handshake rejected", error);
        }
    }

    static boolean validObserverHandshake(int count, String version, String name, byte[] bytes) throws Exception {
        if (!OBSERVER.equals(name) && !RUNNER.equals(name)) return false;
        var msg = HandshakeMsg.parseFrom(bytes);
        HandshakeMsg expected;
        if (count == 0 && msg.hasClientInitMsg()) {
            var init = msg.getClientInitMsg();
            if (!name.equals(init.getPlayerName()) || !version.equals(init.getVersion())
                    || !init.getPublicKeyMd5().matches("[0-9a-f]{32}")) return false;
            expected = HandshakeMsg.newBuilder().setClientInitMsg(ClientInitMsg.newBuilder()
                    .setPlayerName(name).setVersion(version).setPublicKeyMd5(init.getPublicKeyMd5())).build();
        } else if (count == 1 && msg.hasClientAuthMessage()) {
            var auth = msg.getClientAuthMessage();
            if (auth.getIv().size() != 16 || auth.getChallengeResponse().size() <= 16) return false;
            expected = HandshakeMsg.newBuilder().setClientAuthMessage(ClientAuthMsg.newBuilder()
                    .setIv(auth.getIv()).setChallengeResponse(auth.getChallengeResponse())).build();
        } else return false;
        return Arrays.equals(bytes, expected.toByteArray());
    }

    /** Called before the native handshake releases any campaign-specific content. */
    public static void requireObserverSuccess(Player player, ConnectionSuccessfulMsg message) {
        try {
            if (handshakeFrames.get() != 2 || authenticated || !sessionName.equals(player.getName()) || !player.isGM()
                    || !message.hasGameDataDto() || !message.getGameDataDto().getDataStoreType().equals("default")
                    || message.getAddOnLibraryListDto().getLibrariesCount() != 1) {
                throw new IllegalStateException("Observer authentication or model rejected");
            }
            var entry = message.getAddOnLibraryListDto().getLibraries(0);
            if (!"ca.pz2e".equals(entry.getDetails().getNamespace())
                    || !"0.16.0".equals(entry.getDetails().getVersion())
                    || !PF2E_ASSET.equals(entry.getMd5Hash())) {
                throw new IllegalStateException("Unexpected advertised add-on");
            }
            // The native handshake has freshly exported this datastore. Its property
            // order may differ from an equivalent earlier snapshot in ordinary mode.
            var data = message.getGameDataDto();
            wireGameDataSha256 = digest(data);
            if (!hostBaseline.matchesGameData(data)) {
                throw new IllegalStateException("Handshake datastore differs from host baseline");
            }
            if (ordinary) normalizedWireGameDataSha256 = IsolatedPf2eWrites.normalizedDigest(data);
            authenticated = true;
        } catch (Exception error) {
            abort("observer authentication rejected", error);
        }
    }

    public static void requireObserverInstallation(Connection connection, Player player) {
        if (connection != observer || !authenticated || admitted || !sessionName.equals(player.getName())
                || !player.isGM() || !connection.isAlive()) abort("observer installation rejected");
    }

    public static void requireObserverCampaign(CampaignDto dto) {
        try {
            wireCampaignSha256 = digest(dto);
            if (!hostBaseline.campaignSha256().equals(wireCampaignSha256)) {
                throw new IllegalStateException("Sent campaign differs from host baseline");
            }
        } catch (Exception error) {
            abort("observer campaign rejected", error);
        }
    }

    public static void observerInstalled() {
        try {
            awaitRoster(true);
            admitted = true;
            var record = event("clientAdmitted");
            record.addProperty("name", sessionName);
            record.addProperty("role", "GM");
            record.addProperty("rosterCount", 2);
            record.addProperty("wireCampaignSha256", wireCampaignSha256);
            record.addProperty("wireGameDataSha256", wireGameDataSha256);
            if (ordinary) {
                record.addProperty("normalizedWireGameDataSha256", normalizedWireGameDataSha256);
                record.addProperty("sessionNumber", sessionNumber);
            }
            write(record);
        } catch (Exception error) {
            abort("observer roster installation failed", error);
        }
    }

    private static boolean observerConnection(String id) {
        return guarded && observer != null && observer.getId().equals(id);
    }

    /** Stock server handler admits the authenticated client's bounded read/write frames only. */
    public static void requireObserverMessage(String id, byte[] bytes, Message message) {
        if (!observerConnection(id) || !admitted || departed || stopping.get()) {
            abort("unexpected nonlocal protocol message");
        }
        if (matchesHeartbeat(sessionName, bytes, message)) return;
        if (matchesObserverAsset(bytes, message) && assetRequests.compareAndSet(0, 1)) return;
        if (runnerCanWrite() && message.hasUpdateDataMsg()) {
            int beforeCount = serverWrites.count();
            String check = "frame";
            try {
                serverWrites.accept(bytes);
                check = "record";
                var accepted = acceptedWrite(serverWrites.count(), bytes, message.getUpdateDataMsg());
                forwardedWrites.add(accepted);
                write(writeStage("serverAccepted", accepted));
                return;
            } catch (Exception error) {
                writeRejected("server", check, serverWrites, beforeCount, bytes, message);
                abort("runner write rejected before forwarding", error);
            }
        }
        abort("observer protocol message rejected");
    }

    private static boolean runnerCanWrite() {
        return ordinary && RUNNER.equals(sessionName) && runnerArmed && admitted && !departed && !stopping.get();
    }

    static boolean matchesHeartbeat(String id, byte[] bytes, Message message) {
        var heartbeat = Message.newBuilder().setHeartbeatMsg(HeartbeatMsg.newBuilder().setData(id)).build();
        return message.equals(heartbeat) && Arrays.equals(bytes, heartbeat.toByteArray());
    }

    static boolean matchesObserverAsset(byte[] bytes, Message message) {
        var asset = Message.newBuilder().setGetAssetMsg(GetAssetMsg.newBuilder().setAssetId(PF2E_ASSET)).build();
        return message.equals(asset) && Arrays.equals(bytes, asset.toByteArray());
    }

    /** After readiness even the local desktop server-command path may only send its heartbeat. */
    public static void requireHostOutgoing(byte[] bytes, Message message) {
        if (guarded && ready.get() && !matchesHeartbeat("local-client", bytes, message)) {
            abort("unexpected local protocol message after readiness");
        }
    }

    /** Called after the native router and player map remove the connection and broadcast departure. */
    public static void observerReleased(Connection connection, Player player) {
        if (connection != observer) return;
        String check = "session";
        try {
            if (!admitted || departed || connection.isAlive() || player == null
                    || !sessionName.equals(player.getName()) || !player.isGM() || assetRequests.get() != 1) {
                throw new IllegalStateException("Observer did not complete the authorized session");
            }
            check = "writes";
            if (RUNNER.equals(sessionName)) requireCompleteWrites();
            check = "roster";
            awaitRoster(false);
            departed = true;
            var record = event("clientDeparted");
            record.addProperty("name", sessionName);
            record.addProperty("rosterCount", 1);
            record.addProperty("assetRequestCount", assetRequests.get());
            if (ordinary) {
                record.addProperty("connectionClosed", true);
                record.addProperty("serverRosterRemoved", true);
                record.addProperty("sessionNumber", sessionNumber);
            }
            if (RUNNER.equals(sessionName)) addWriteCounts(record);
            write(record);
        } catch (Exception error) {
            if (ordinary) {
                var record = event("clientDepartureRejected");
                record.addProperty("name", sessionName);
                record.addProperty("sessionNumber", sessionNumber);
                record.addProperty("check", check);
                record.addProperty("connectionClosed", !connection.isAlive());
                if (RUNNER.equals(sessionName)) addWriteCounts(record);
                write(record);
            }
            abort("observer departure failed", error);
        }
    }

    /** Independently admit the desktop's native roster events and runner's authorized data writes. */
    public static void requireHostIncoming(byte[] bytes, Message message) {
        if (!guarded || !ready.get()) return;
        if (authenticated && message.hasPlayerConnectedMsg() && !admitted && rosterLeaves.get() == 0) {
            var player = message.getPlayerConnectedMsg().getPlayer();
            if (sessionName.equals(player.getName()) && "GM".equals(player.getRole())
                    && rosterJoins.compareAndSet(0, 1)) return;
        }
        if (admitted && message.hasPlayerDisconnectedMsg() && rosterJoins.get() == 1) {
            var player = message.getPlayerDisconnectedMsg().getPlayer();
            if (sessionName.equals(player.getName()) && "GM".equals(player.getRole())
                    && rosterLeaves.compareAndSet(0, 1)) return;
        }
        if (runnerCanWrite() && message.hasUpdateDataMsg()) {
            int beforeCount = desktopWrites.count();
            String check = "frame";
            try {
                desktopWrites.accept(bytes);
                check = "order";
                var msg = message.getUpdateDataMsg();
                var accepted = acceptedWrite(desktopWrites.count(), bytes, msg);
                if (desktopWrites.count() > serverWrites.count()
                        || desktopWrites.count() != importedWrites.get() + 1
                        || pendingImport != null || !accepted.equals(forwardedWrites.poll())) {
                    throw new IllegalStateException("Unexpected native import order");
                }
                // Every authorized write is a same-value write. The pinned datastore
                // returns the stored DataValue instance, enabling observation of its
                // actual replacement when the stock importer returns.
                check = "beforeValue";
                var store = new DataStoreManager().getDefaultDataStoreForRemoteUpdate();
                var before = store.getProperty(msg.getType(), msg.getNamespace(), msg.getValue().getName())
                        .get(5, TimeUnit.SECONDS);
                if (!msg.getValue().equals(store.toDto(before).get(5, TimeUnit.SECONDS))) {
                    throw new IllegalStateException("Native property differs before import");
                }
                check = "record";
                pendingImport = new PendingImport(accepted, msg, before);
                var record = writeStage("desktopAccepted", accepted);
                record.addProperty("sameValueBefore", true);
                write(record);
                return;
            } catch (Exception error) {
                writeRejected("desktop", check, desktopWrites, beforeCount, bytes, message);
                abort("runner write rejected before native import", error);
            }
        }
        abort("unexpected host message after readiness");
    }

    public static void hostMessageFailed(Exception error) {
        if (guarded && ready.get()) abort("native desktop message failed", error);
    }

    /** Invoked only after stock importer returns; verify the resulting native value before counting it. */
    public static void hostDataImported(UpdateDataMsg msg) {
        if (!guarded || !ready.get()) return;
        String check = "context";
        var pending = pendingImport;
        Boolean valueEqual = null;
        Boolean objectReplaced = null;
        try {
            if (!runnerCanWrite() || pending == null || !pending.message().equals(msg)
                    || pending.accepted().index() != desktopWrites.count()
                    || desktopWrites.count() != importedWrites.get() + 1) {
                throw new IllegalStateException("Unexpected native data import");
            }
            check = "afterValue";
            var store = new DataStoreManager().getDefaultDataStoreForRemoteUpdate();
            var value = store.getProperty(msg.getType(), msg.getNamespace(), msg.getValue().getName())
                    .get(5, TimeUnit.SECONDS);
            objectReplaced = value != pending.before();
            var observed = store.toDto(value).get(5, TimeUnit.SECONDS);
            valueEqual = msg.getValue().equals(observed);
            if (!IsolatedPf2eWrites.verifiedReplacement(pending.before(), value,
                    msg.getValue(), observed)) {
                throw new IllegalStateException("Native value differs from accepted message");
            }
            check = "record";
            var record = writeStage("desktopImported", pending.accepted());
            record.addProperty("sameValueBefore", true);
            record.addProperty("sameValueAfter", true);
            record.addProperty("storeObjectReplaced", true);
            pendingImport = null;
            int count = importedWrites.incrementAndGet();
            write(record);
            if (count == 23) {
                check = "completion";
                requireCompleteWrites();
                record = event("runnerWritesApplied");
                record.addProperty("name", RUNNER);
                addWriteCounts(record);
                write(record);
            }
        } catch (Exception error) {
            var record = event("runnerWriteRejected");
            record.addProperty("stage", "import");
            record.addProperty("check", check);
            if (pending != null) addWriteIdentity(record, pending.accepted());
            if (valueEqual != null) record.addProperty("sameValueAfter", valueEqual);
            if (objectReplaced != null) record.addProperty("storeObjectReplaced", objectReplaced);
            if (ordinary) addWriteCounts(record);
            write(record);
            abort("runner native import verification failed", error);
        }
    }

    private record AcceptedWrite(int index, String property, String wireSha256, String valueSha256) {}

    private record PendingImport(AcceptedWrite accepted, UpdateDataMsg message, DataValue before) {}

    private static AcceptedWrite acceptedWrite(int index, byte[] bytes, UpdateDataMsg msg) throws Exception {
        return new AcceptedWrite(index, msg.getValue().getName(),
                digestBytes(bytes, "SHA-256"), digest(msg.getValue()));
    }

    private static void addWriteIdentity(JsonObject record, AcceptedWrite accepted) {
        record.addProperty("index", accepted.index());
        record.addProperty("property", accepted.property());
        record.addProperty("wireSha256", accepted.wireSha256());
        record.addProperty("valueSha256", accepted.valueSha256());
    }

    private static JsonObject writeStage(String stage, AcceptedWrite accepted) {
        var record = event("runnerWriteStage");
        record.addProperty("stage", stage);
        addWriteIdentity(record, accepted);
        return record;
    }

    private static void writeRejected(String stage, String check, IsolatedPf2eWrites writes,
                                      int beforeCount, byte[] bytes, Message message) {
        var record = event("runnerWriteRejected");
        record.addProperty("stage", stage);
        record.addProperty("check", check);
        var comparison = writes.compare(bytes, message);
        boolean accepted = writes.count() == beforeCount + 1;
        record.addProperty("index", beforeCount + 1);
        record.addProperty("admittedByGuard", accepted);
        if (comparison.property() != null) record.addProperty("property", comparison.property());
        record.addProperty("expectedEnvelope", comparison.expectedEnvelope());
        record.addProperty("expectedOrder", accepted || comparison.expectedOrder());
        record.addProperty("exactFrame", comparison.exactFrame());
        record.addProperty("exactNativeValue", comparison.exactNativeValue());
        record.addProperty("jsonContentEqual", comparison.jsonContentEqual());
        try {
            record.addProperty("wireSha256", digestBytes(bytes, "SHA-256"));
        } catch (Exception ignored) { }
        addWriteCounts(record);
        write(record);
    }

    private static void requireCompleteWrites() throws Exception {
        serverWrites.requireComplete();
        desktopWrites.requireComplete();
        if (!runnerArmed || importedWrites.get() != 23 || !forwardedWrites.isEmpty() || pendingImport != null) {
            throw new IllegalStateException("Native runner imports incomplete");
        }
    }

    private static void addWriteCounts(JsonObject record) {
        record.addProperty("serverWriteCount", serverWrites.count());
        record.addProperty("desktopWriteCount", desktopWrites.count());
        record.addProperty("importedWriteCount", importedWrites.get());
    }

    private static void awaitRoster(boolean withObserver) throws Exception {
        // Stock direct connection and desktop event queue process the broadcast asynchronously.
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (edt(() -> rosterMatches(withObserver)) && rosterJoins.get() == 1
                    && rosterLeaves.get() == (withObserver ? 0 : 1)) return;
            Thread.sleep(50);
        }
        throw new IllegalStateException("Host roster did not settle");
    }

    private static void requireRoster(boolean withObserver) {
        if (!rosterMatches(withObserver)) throw new IllegalStateException("Unexpected host roster");
    }

    private static boolean rosterMatches(boolean withObserver) {
        var roster = MapTool.getClient().getPlayerList();
        long hosts = roster.stream().filter(player -> hostName.equals(player.getName()) && player.isGM()).count();
        long observers = roster.stream().filter(player -> sessionName.equals(player.getName()) && player.isGM()).count();
        return roster.size() == (withObserver ? 2 : 1) && hosts == 1 && observers == (withObserver ? 1 : 0)
                && MapTool.getServer().isPlayerConnected(hostName)
                && MapTool.getServer().isPlayerConnected(sessionName) == withObserver
                && !MapTool.getServer().isPlayerConnected(RUNNER.equals(sessionName) ? OBSERVER : RUNNER);
    }

    public static void blockedGameplay() {
        write(event("gameplayCallbackBlocked"));
        abort("unexpected gameplay callback");
    }

    /** File loader has installed the native campaign and completed synchronous UI updates. */
    public static void campaignLoaded() {
        if (!loaded.compareAndSet(false, true)) abort("unexpected additional campaign load");
        var supervisor = new Thread(IsolatedHost::settleAndHost, "isolated-host-startup");
        supervisor.setDaemon(true);
        supervisor.start();
    }

    private static void settleAndHost() {
        try {
            if (!requiredNamespace.equals("-") && !expectedNamespaceSeen) {
                abort("expected library not registered");
            }
            // Observe the stock personal server first, allowing pending EDT work and data
            // callbacks to complete before switching to the real multiplayer server.
            var loadedBaseline = settledSnapshot("loadedBaseline");
            var copySource = edt(() -> {
                var currentCampaign = MapTool.getCampaign();
                var source = currentCampaign.toDto();
                MapTool.disconnect();
                MapTool.stopServer();
                var config = new ServerConfig(hostName, gmPassword, playerPassword,
                        0, "", "127.0.0.1", false, false);
                var database = PlayerDatabaseFactory.getDefaultPlayerDatabase(playerPassword, gmPassword);
                var player = new LocalPlayer(hostName, Player.Role.GM, gmPassword);
                // null announcement ID disables LAN discovery. The host-only socket overlay
                // binds 127.0.0.1 explicitly. Registration, WebRTC and UPnP are disabled.
                MapTool.startServer(null, config, false, new ServerPolicy(), currentCampaign, database, player);
                return source;
            });
            if (!requiredNamespace.equals("-")) requireInitialized(requiredNamespace);
            var baseline = settledSnapshot("hostBaseline");
            requireHostTransition(loadedBaseline, baseline, copySource);
            hostBaseline = baseline;
            if (requiredNamespace.equals("ca.pz2e") && baseline.deferredSelfBlocked() != 1) {
                abort("expected PF2E deferred callback was not observed");
            }
            int port = edt(() -> {
                var server = MapTool.getServer();
                if (!MapTool.isHostingServer() || server.getState() != MapToolServer.State.Started
                        || !MapTool.getPlayer().isGM()) throw new IllegalStateException("Host unavailable");
                return server.getPort();
            });
            if (port <= 0) throw new IllegalStateException("Host port unavailable");
            var record = event("ready");
            record.addProperty("port", port);
            record.addProperty("address", "127.0.0.1");
            record.addProperty("campaignSha256", baseline.campaignSha256());
            addDatastoreDigests(record, baseline);
            record.addProperty("blockedPeerCount", baseline.blockedPeers());
            record.addProperty("deferredSelfBlockedCount", baseline.deferredSelfBlocked());
            record.addProperty("completedCallbacks", baseline.completedCallbacks());
            if (guarded) {
                edt(() -> { requireRoster(false); return null; });
                record.addProperty("hostName", hostName);
                record.addProperty("campaignIdSha256", digestBytes(baseline.campaign().getId().getBytes(StandardCharsets.UTF_8), "SHA-256"));
                archiveSha256 = approvedArchiveDigest();
                record.addProperty("archiveSha256", archiveSha256);
                if (ordinary) {
                    var data = new DataStoreManager().toDto().get(5, TimeUnit.SECONDS);
                    if (!baseline.matchesGameData(data)) {
                        throw new IllegalStateException("Runner data preflight differs from baseline");
                    }
                    serverWrites = new IsolatedPf2eWrites(data);
                    desktopWrites = new IsolatedPf2eWrites(data);
                    sessionName = RUNNER;
                }
            }
            // The supervisor must independently verify the listener before arming admission.
            ready.set(true);
            write(record);
        } catch (Throwable error) {
            abort("host startup or settling failed", error);
        }
    }

    private record Snapshot(String campaignSha256, String gameDataSha256, String normalizedGameDataSha256,
                            int campaignButtons, int gmButtons, int pendingCallbacks, int completedCallbacks,
                            int blockedPeers, int deferredSelfBlocked, CampaignDto campaign) {
        boolean matchesGameData(DataStoreDto data) throws Exception {
            return normalizedGameDataSha256 == null
                    ? gameDataSha256.equals(digest(data))
                    : normalizedGameDataSha256.equals(IsolatedPf2eWrites.normalizedDigest(data));
        }

        boolean sameGameData(Snapshot other) {
            if (normalizedGameDataSha256 == null && other.normalizedGameDataSha256 == null) {
                return gameDataSha256.equals(other.gameDataSha256);
            }
            return normalizedGameDataSha256 != null
                    && normalizedGameDataSha256.equals(other.normalizedGameDataSha256);
        }

        boolean sameState(Snapshot other) {
            return other != null && campaignSha256.equals(other.campaignSha256) && campaign.equals(other.campaign)
                    && dataAndCountersUnchanged(this, other);
        }
    }

    private static Snapshot snapshot() throws Exception {
        var store = new DataStoreManager().toDto().get(5, TimeUnit.SECONDS);
        return edt(() -> {
            var authoritative = MapTool.getServer().getCampaign();
            var dto = authoritative.toDto();
            return new Snapshot(digest(dto), digest(store),
                    ordinary ? IsolatedPf2eWrites.normalizedDigest(store) : null,
                    authoritative.getMacroButtonPropertiesArray().size(),
                    authoritative.getGmMacroButtonPropertiesArray().size(),
                    pendingCallbacks.get(), completedCallbacks.get(), blockedPeers.get(), deferredSelfBlocked.get(), dto);
        });
    }

    private static Snapshot settledSnapshot(String phase) throws Exception {
        Snapshot previous = null;
        int stable = 0;
        // Six equivalent, callback-free observations are a bounded quiet-period check.
        // They do not prove the absence of arbitrary future asynchronous work.
        for (int attempt = 0; attempt < 80; attempt++) {
            var current = snapshot();
            if (current.sameState(previous) && current.pendingCallbacks() == 0) stable++;
            else stable = 0;
            previous = current;
            if (stable >= 5) {
                var record = event(phase);
                record.addProperty("campaignSha256", current.campaignSha256());
                addDatastoreDigests(record, current);
                record.addProperty("campaignButtons", current.campaignButtons());
                record.addProperty("gmButtons", current.gmButtons());
                record.addProperty("pendingCallbacks", current.pendingCallbacks());
                record.addProperty("completedCallbacks", current.completedCallbacks());
                record.addProperty("blockedPeerCount", current.blockedPeers());
                record.addProperty("deferredSelfBlockedCount", current.deferredSelfBlocked());
                record.addProperty("quietPeriodMs", 2500);
                write(record);
                return current;
            }
            Thread.sleep(500);
        }
        throw new IllegalStateException("Host did not settle");
    }

    private static void addDatastoreDigests(JsonObject record, Snapshot snapshot) {
        record.addProperty("gameDataSha256", snapshot.gameDataSha256());
        if (snapshot.normalizedGameDataSha256() != null) {
            record.addProperty("normalizedGameDataSha256", snapshot.normalizedGameDataSha256());
        }
    }

    private static void requireSameBaseline(String beforeName, Snapshot before, String afterName, Snapshot after) {
        if (before.sameState(after)) return;
        var differences = new JsonArray();
        if (!before.campaignSha256().equals(after.campaignSha256())) differences.add("campaignSha256");
        if (!before.sameGameData(after)) differences.add(ordinary ? "normalizedGameDataSha256" : "gameDataSha256");
        if (before.campaignButtons() != after.campaignButtons()) differences.add("campaignButtons");
        if (before.gmButtons() != after.gmButtons()) differences.add("gmButtons");
        if (before.pendingCallbacks() != after.pendingCallbacks()) differences.add("pendingCallbacks");
        if (before.completedCallbacks() != after.completedCallbacks()) differences.add("completedCallbacks");
        if (before.blockedPeers() != after.blockedPeers()) differences.add("blockedPeerCount");
        if (before.deferredSelfBlocked() != after.deferredSelfBlocked()) differences.add("deferredSelfBlockedCount");
        var record = event("baselineMismatch");
        record.addProperty("before", beforeName);
        record.addProperty("after", afterName);
        record.add("changedFields", differences);
        write(record);
        abort("settled baseline changed");
    }

    /** Only the native personal-server to multiplayer copy has an approved transition policy. */
    private static void requireHostTransition(Snapshot loaded, Snapshot hosted, CampaignDto copySource) {
        var transition = HostCopyTransition.evaluate(loaded.campaign(), hosted.campaign(), copySource,
                "ca.pz2e".equals(requiredNamespace));
        boolean sameDataAndCounters = dataAndCountersUnchanged(loaded, hosted);
        boolean sameDigest = loaded.campaignSha256().equals(hosted.campaignSha256());
        boolean orderingOnly = !sameDigest && transition.differences().isEmpty()
                && HostCopyFields.tokenOrderingOnly(loaded.campaign(), hosted.campaign());
        boolean digestExplained = sameDigest ? transition.differences().isEmpty()
                : !transition.differences().isEmpty() || orderingOnly;
        boolean accepted = transition.accepted() && sameDataAndCounters && digestExplained;
        var record = event("hostTransition");
        record.addProperty("loadedCampaignSha256", loaded.campaignSha256());
        record.addProperty("hostedCampaignSha256", hosted.campaignSha256());
        transition.addEvidence(record);
        record.addProperty("dataAndCountersPreserved", sameDataAndCounters);
        record.addProperty("tokenOrderingOnly", orderingOnly);
        record.addProperty("accepted", accepted);
        record.add("fogEvidence", HostCopyTransition.fogEvidence(copySource, loaded.campaign(), hosted.campaign(),
                "ca.pz2e".equals(requiredNamespace)));
        write(record);
        if (!accepted) abort("native host copy transition rejected");
    }

    private static boolean dataAndCountersUnchanged(Snapshot before, Snapshot after) {
        return before.sameGameData(after)
                && before.campaignButtons() == after.campaignButtons() && before.gmButtons() == after.gmButtons()
                && before.pendingCallbacks() == after.pendingCallbacks() && before.completedCallbacks() == after.completedCallbacks()
                && before.blockedPeers() == after.blockedPeers() && before.deferredSelfBlocked() == after.deferredSelfBlocked();
    }

    private static String digest(MessageLite message) throws Exception {
        byte[] bytes = new byte[message.getSerializedSize()];
        var output = CodedOutputStream.newInstance(bytes);
        output.useDeterministicSerialization();
        message.writeTo(output);
        output.checkNoSpaceLeft();
        return digestBytes(bytes, "SHA-256");
    }

    private static String digestBytes(byte[] bytes, String algorithm) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(bytes));
    }

    private static String approvedArchiveDigest() throws Exception {
        var path = AssetManager.getAssetCacheFile(new MD5Key(PF2E_ASSET)).toPath();
        long size = Files.size(path);
        if (!Files.isRegularFile(path) || size < 1 || size > 64L * 1024 * 1024) {
            throw new IllegalStateException("Invalid native add-on asset size");
        }
        var bytes = Files.readAllBytes(path);
        if (bytes.length != size || !PF2E_ASSET.equals(digestBytes(bytes, "MD5"))) {
            throw new IllegalStateException("Unexpected native add-on asset bytes");
        }
        return digestBytes(bytes, "SHA-256");
    }

    private static <T> T edt(Callable<T> work) throws Exception {
        var future = new FutureTask<>(work);
        EventQueue.invokeLater(future);
        return future.get();
    }

    private static void armAdmission(BufferedReader input, String command) throws Exception {
        if (!command.equals(input.readLine()) || !ready.get() || armed) {
            abort("unexpected observer admission request");
        }
        requireSameBaseline("hostBaseline", hostBaseline, "admissionBaseline", snapshot());
        edt(() -> { requireRoster(false); return null; });
        armed = true;
        var record = event("admissionArmed");
        if (ordinary) record.addProperty("name", sessionName);
        write(record);
    }

    private static void requireSessionComplete() throws Exception {
        if (!armed || !authenticated || !admitted || !departed || observer == null || observer.isAlive()
                || handshakeFrames.get() != 2 || rosterJoins.get() != 1 || rosterLeaves.get() != 1
                || assetRequests.get() != 1 || !archiveSha256.equals(approvedArchiveDigest())) {
            abort(ordinary ? "incomplete guarded client session" : "incomplete passive observer session");
        }
        edt(() -> { requireRoster(false); return null; });
    }

    private static void prepareObserver() throws Exception {
        requireSessionComplete();
        requireCompleteWrites();
        requireSameBaseline("hostBaseline", hostBaseline, "runnerFinalBaseline", settledSnapshot("runnerFinalBaseline"));
        var data = new DataStoreManager().toDto().get(5, TimeUnit.SECONDS);
        var flag = new DataStoreManager().getDefaultDataStoreForRemoteUpdate()
                .getProperty("addon:", requiredNamespace, "internal:needsInit").get(5, TimeUnit.SECONDS);
        if (flag.isUndefined() || flag.getDataType() != DataType.BOOLEAN || flag.asBoolean()
                || !hostBaseline.matchesGameData(data)) {
            abort("runner final datastore or initialization flag differs");
        }
        var record = event("runnerWritesVerified");
        record.addProperty("name", RUNNER);
        addWriteCounts(record);
        record.addProperty("initializationFlagFalse", true);
        record.addProperty("normalizedGameDataSha256", IsolatedPf2eWrites.normalizedDigest(data));
        write(record);

        // Previous native connection and its roster have fully departed before resetting admission.
        armed = false;
        runnerArmed = false;
        observer = null;
        authenticated = false;
        admitted = false;
        departed = false;
        sessionName = OBSERVER;
        sessionNumber = 1;
        assetRequests.set(0);
        handshakeFrames.set(0);
        rosterJoins.set(0);
        rosterLeaves.set(0);
        wireCampaignSha256 = null;
        wireGameDataSha256 = null;
        normalizedWireGameDataSha256 = null;
    }

    private static void control(BufferedReader input) {
        try {
            if (guarded) {
                armAdmission(input, ordinary ? "ADMIT_RUNNER" : "ADMIT");
                if (ordinary) {
                    if (!"RUN".equals(input.readLine()) || !admitted || departed || !observer.isAlive()
                            || assetRequests.get() != 1 || runnerArmed || !ready.get()) {
                        abort("unexpected runner write authorization");
                    }
                    requireSameBaseline("hostBaseline", hostBaseline, "runnerAdmissionBaseline", snapshot());
                    edt(() -> { requireRoster(true); return null; });
                    runnerArmed = true;
                    var record = event("runnerArmed");
                    record.addProperty("name", RUNNER);
                    write(record);
                    // ADMIT_OBSERVER is accepted only after the prior native session has completed.
                    if (!"ADMIT_OBSERVER".equals(input.readLine())) abort("unexpected observer admission request");
                    prepareObserver();
                    requireSameBaseline("hostBaseline", hostBaseline, "admissionBaseline", snapshot());
                    edt(() -> { requireRoster(false); return null; });
                    armed = true;
                    record = event("admissionArmed");
                    record.addProperty("name", OBSERVER);
                    write(record);
                }
            }
            if (!"stop".equals(input.readLine()) || !ready.get() || !stopping.compareAndSet(false, true)) {
                abort("unexpected control input or premature shutdown");
            }
            if (guarded) requireSessionComplete();
            var finalBaseline = settledSnapshot("finalBaseline");
            requireSameBaseline("hostBaseline", hostBaseline, "finalBaseline", finalBaseline);
            ready.set(false);
            edt(() -> {
                MapTool.disconnect();
                MapTool.stopServer();
                return null;
            });
            var record = event("shutdown");
            if (guarded) {
                record.addProperty("admissionCount", ordinary ? 2 : 1);
                record.addProperty("assetRequestCount", ordinary ? 2 : assetRequests.get());
                record.addProperty("departureCount", ordinary ? 2 : 1);
                if (ordinary) addWriteCounts(record);
            }
            write(record);
            System.exit(0);
        } catch (Throwable error) {
            abort("host shutdown failed", error);
        }
    }

    public static void applicationMessage(String key, Throwable cause) {
        // Displayed text, free-form keys and exception messages may contain private state.
        String code = key != null && key.matches("(?:msg|PersistenceUtil)\\.(?:error|warn|warning)\\.[a-zA-Z.]{1,64}")
                ? key : "unclassified";
        abort("application message " + code, cause == null ? new Exception() : cause);
    }

    public static void abort(String reason) {
        abort(reason, null);
    }

    public static void abort(String reason, Throwable error) {
        if (failed.compareAndSet(false, true)) {
            var record = event("failure");
            record.addProperty("reason", reason);
            if (error != null) {
                Throwable cause = error;
                for (int i = 0; i < 5 && cause.getCause() != null; i++) cause = cause.getCause();
                record.addProperty("errorType", cause.getClass().getName());
                for (StackTraceElement frame : cause.getStackTrace()) {
                    if (frame.getClassName().startsWith("net.rptools.")
                            && !frame.getClassName().equals(IsolatedNetworkGuard.class.getName())) {
                        record.addProperty("applicationFrame", frame.getClassName() + "."
                                + frame.getMethodName() + ":" + frame.getLineNumber());
                        break;
                    }
                }
                var frames = new java.util.StringJoiner(" ");
                for (var frame : cause.getStackTrace()) {
                    if (frames.length() > 550) break;
                    frames.add(frame.getClassName() + "." + frame.getMethodName() + ":" + frame.getLineNumber());
                }
                record.addProperty("trace", frames.toString());
            }
            if (reportCreated) write(record);
            System.err.println("Isolated host stopped: " + reason);
        }
        Runtime.getRuntime().halt(1);
    }

    private static JsonObject event(String type) {
        var record = new JsonObject();
        record.addProperty("type", type);
        return record;
    }

    private static synchronized void write(JsonObject record) {
        try {
            Files.writeString(report, record + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        } catch (Exception error) {
            System.err.println("Isolated host could not record evidence");
            Runtime.getRuntime().halt(1);
        }
    }

    /** Pure wire allowlist assertions; no campaign, socket or native startup needed. */
    public static final class ObserverPolicyTests {
        public static void main(String[] args) throws Exception {
            var version = "1.18.9";
            var init = ClientInitMsg.newBuilder().setPlayerName(OBSERVER).setVersion(version)
                    .setPublicKeyMd5("0".repeat(32));
            var initFrame = HandshakeMsg.newBuilder().setClientInitMsg(init).build().toByteArray();
            require(validObserverHandshake(0, version, OBSERVER, initFrame));
            require(!validObserverHandshake(1, version, OBSERVER, initFrame));
            require(!validObserverHandshake(0, "1.18.8", OBSERVER, initFrame));
            require(!validObserverHandshake(0, version, OBSERVER, HandshakeMsg.newBuilder()
                    .setClientInitMsg(init.setPlayerName("different")).build().toByteArray()));
            require(!validObserverHandshake(0, version, RUNNER, initFrame));
            var runnerFrame = HandshakeMsg.newBuilder()
                    .setClientInitMsg(init.setPlayerName(RUNNER)).build().toByteArray();
            require(validObserverHandshake(0, version, RUNNER, runnerFrame));
            require(!validObserverHandshake(0, version, OBSERVER, runnerFrame));
            require(!validObserverHandshake(0, version, "different", runnerFrame));
            require(validSessionConnectionId(0, "127.0.0.1-0"));
            require(validSessionConnectionId(1, "127.0.0.1-1"));
            require(!validSessionConnectionId(0, "127.0.0.1-1"));
            require(!validSessionConnectionId(1, "127.0.0.1-0"));
            require(!validSessionConnectionId(2, "127.0.0.1-2"));
            require(!validSessionConnectionId(1, "127.0.0.2-1"));
            var auth = ClientAuthMsg.newBuilder().setIv(com.google.protobuf.ByteString.copyFrom(new byte[16]))
                    .setChallengeResponse(com.google.protobuf.ByteString.copyFrom(new byte[32]));
            var authFrame = HandshakeMsg.newBuilder().setClientAuthMessage(auth).build().toByteArray();
            require(validObserverHandshake(1, version, OBSERVER, authFrame));
            require(!validObserverHandshake(0, version, OBSERVER, authFrame));
            require(!validObserverHandshake(2, version, OBSERVER, authFrame));
            require(!validObserverHandshake(1, version, OBSERVER, HandshakeMsg.newBuilder()
                    .setClientAuthMessage(auth.setIv(com.google.protobuf.ByteString.EMPTY)).build().toByteArray()));
            var heartbeat = Message.newBuilder().setHeartbeatMsg(HeartbeatMsg.newBuilder().setData(OBSERVER)).build();
            var asset = Message.newBuilder().setGetAssetMsg(GetAssetMsg.newBuilder().setAssetId(PF2E_ASSET)).build();
            require(matchesHeartbeat(OBSERVER, heartbeat.toByteArray(), heartbeat));
            require(!matchesHeartbeat("local-client", heartbeat.toByteArray(), heartbeat));
            require(!matchesHeartbeat(OBSERVER, asset.toByteArray(), asset));
            require(matchesObserverAsset(asset.toByteArray(), asset));
            require(!matchesObserverAsset(heartbeat.toByteArray(), heartbeat));
            var otherAsset = Message.newBuilder().setGetAssetMsg(GetAssetMsg.newBuilder().setAssetId("0".repeat(32))).build();
            require(!matchesObserverAsset(otherAsset.toByteArray(), otherAsset));
            // Repeating the entire frame parses equivalently, but is not the admitted wire bytes.
            var repeated = new byte[asset.getSerializedSize() * 2];
            System.arraycopy(asset.toByteArray(), 0, repeated, 0, asset.getSerializedSize());
            System.arraycopy(asset.toByteArray(), 0, repeated, asset.getSerializedSize(), asset.getSerializedSize());
            require(!matchesObserverAsset(repeated, Message.parseFrom(repeated)));
            // A runner handshake alone grants no writes. Only the ordinary supervised runner can write.
            require(!runnerCanWrite());
            ordinary = true;
            sessionName = RUNNER;
            admitted = true;
            require(!runnerCanWrite());
            runnerArmed = true;
            require(runnerCanWrite());
            departed = true;
            require(!runnerCanWrite());
            departed = false;
            stopping.set(true);
            require(!runnerCanWrite());
            stopping.set(false);
            sessionName = OBSERVER;
            require(!runnerCanWrite());
            ordinary = false;
            sessionName = RUNNER;
            require(!runnerCanWrite());
            sessionName = OBSERVER;
            runnerArmed = false;
            admitted = false;
            datastoreComparisons();
            System.out.println("PASS isolated observer wire policy");
        }

        /** Ordinary baselines may have different property ordering, even for the wire transfer. */
        private static void datastoreComparisons() throws Exception {
            var data = GameDataDto.newBuilder()
                    .setType("addon:").setNamespace("ca.pz2e")
                    .addValues(GameDataValueDto.newBuilder()
                            .setName("internal:needsInit").setBooleanValue(false))
                    .addValues(GameDataValueDto.newBuilder()
                            .setName("image_dict").setJsonValue("{\"a\":1,\"b\":2}")).build();
            var first = DataStoreDto.newBuilder().setDataStoreType("default").addData(data).build();
            var reordered = first.toBuilder().setData(0, data.toBuilder().clearValues()
                    .addValues(data.getValues(1)).addValues(data.getValues(0))).build();
            var changed = first.toBuilder().setData(0, data.toBuilder()
                    .setValues(1, data.getValues(1).toBuilder().setJsonValue("{\"b\":2,\"a\":1}"))).build();
            // Only the snapshot digest accepts reordering. Each handshake retains its own digest.
            require(!digest(first).equals(digest(reordered)));
            var before = testSnapshot(first, true, 0);
            var after = testSnapshot(reordered, true, 0);
            require(before.sameState(after));
            require(dataAndCountersUnchanged(before, after));
            require(before.matchesGameData(reordered));
            require(!before.sameState(testSnapshot(changed, true, 0)));
            require(!before.matchesGameData(changed));
            require(!before.sameState(testSnapshot(reordered, true, 1)));
            var evidence = event("finalBaseline");
            addDatastoreDigests(evidence, after);
            require(evidence.get("gameDataSha256").getAsString().equals(digest(reordered)));
            require(evidence.get("normalizedGameDataSha256").getAsString().equals(before.normalizedGameDataSha256()));
            var passive = testSnapshot(first, false, 0);
            require(!passive.sameState(testSnapshot(reordered, false, 0)));
            require(!passive.matchesGameData(reordered));
            var passiveEvidence = event("finalBaseline");
            addDatastoreDigests(passiveEvidence, passive);
            require(!passiveEvidence.has("normalizedGameDataSha256"));
        }

        private static Snapshot testSnapshot(DataStoreDto data, boolean normalize, int callbacks) throws Exception {
            var campaign = CampaignDto.getDefaultInstance();
            return new Snapshot(digest(campaign), digest(data),
                    normalize ? IsolatedPf2eWrites.normalizedDigest(data) : null, 1, 1, 0, callbacks, 0, 0, campaign);
        }

        private static void require(boolean condition) {
            if (!condition) throw new AssertionError("Unexpected observer wire admission");
        }
    }
}
