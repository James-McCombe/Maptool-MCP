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
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.rptools.maptool.client.AppActions;
import net.rptools.maptool.client.AppPreferences;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.headless.CampaignPreflight;
import net.rptools.maptool.headless.HostCopyFields;
import net.rptools.maptool.headless.HostCopyTransition;
import net.rptools.maptool.headless.IsolatedNetworkGuard;
import net.rptools.maptool.headless.IsolatedPreferencesFactory;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.data.DataType;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.model.player.PlayerDatabaseFactory;
import net.rptools.maptool.server.MapToolServer;
import net.rptools.maptool.server.ServerConfig;
import net.rptools.maptool.server.ServerPolicy;
import net.rptools.maptool.server.proto.CampaignDto;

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

    private IsolatedHost() {}

    public static void main(String[] args) {
        try {
            if (args.length != 3) throw new IllegalArgumentException("Invalid host arguments");
            campaign = Path.of(args[0]).normalize();
            report = Path.of(args[1]);
            requiredNamespace = args[2].toLowerCase(Locale.ROOT);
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
            record.addProperty("gameDataSha256", baseline.gameDataSha256());
            record.addProperty("blockedPeerCount", baseline.blockedPeers());
            record.addProperty("deferredSelfBlockedCount", baseline.deferredSelfBlocked());
            record.addProperty("completedCallbacks", baseline.completedCallbacks());
            // Observational readiness for the supervisor. All remote sockets are rejected.
            ready.set(true);
            write(record);
        } catch (Throwable error) {
            abort("host startup or settling failed", error);
        }
    }

    private record Snapshot(String campaignSha256, String gameDataSha256, int campaignButtons,
                            int gmButtons, int pendingCallbacks, int completedCallbacks,
                            int blockedPeers, int deferredSelfBlocked, CampaignDto campaign) {}

    private static Snapshot snapshot() throws Exception {
        var store = new DataStoreManager().toDto().get();
        return edt(() -> {
            var authoritative = MapTool.getServer().getCampaign();
            var dto = authoritative.toDto();
            return new Snapshot(digest(dto), digest(store),
                    authoritative.getMacroButtonPropertiesArray().size(),
                    authoritative.getGmMacroButtonPropertiesArray().size(),
                    pendingCallbacks.get(), completedCallbacks.get(), blockedPeers.get(), deferredSelfBlocked.get(), dto);
        });
    }

    private static Snapshot settledSnapshot(String phase) throws Exception {
        Snapshot previous = null;
        int stable = 0;
        // Six identical, callback-free observations are a bounded quiet-period check.
        // They do not prove the absence of arbitrary future asynchronous work.
        for (int attempt = 0; attempt < 80; attempt++) {
            var current = snapshot();
            if (current.equals(previous) && current.pendingCallbacks() == 0) stable++;
            else stable = 0;
            previous = current;
            if (stable >= 5) {
                var record = event(phase);
                record.addProperty("campaignSha256", current.campaignSha256());
                record.addProperty("gameDataSha256", current.gameDataSha256());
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

    private static void requireSameBaseline(String beforeName, Snapshot before, String afterName, Snapshot after) {
        if (before.equals(after)) return;
        var differences = new JsonArray();
        if (!before.campaignSha256().equals(after.campaignSha256())) differences.add("campaignSha256");
        if (!before.gameDataSha256().equals(after.gameDataSha256())) differences.add("gameDataSha256");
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
        return before.gameDataSha256().equals(after.gameDataSha256())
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
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static <T> T edt(Callable<T> work) throws Exception {
        var future = new FutureTask<>(work);
        EventQueue.invokeLater(future);
        return future.get();
    }

    private static void control(BufferedReader input) {
        try {
            if (!"stop".equals(input.readLine()) || !ready.get() || !stopping.compareAndSet(false, true)) {
                abort("unexpected control input or premature shutdown");
            }
            ready.set(false);
            var finalBaseline = settledSnapshot("finalBaseline");
            requireSameBaseline("hostBaseline", hostBaseline, "finalBaseline", finalBaseline);
            edt(() -> {
                MapTool.disconnect();
                MapTool.stopServer();
                return null;
            });
            write(event("shutdown"));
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
}
