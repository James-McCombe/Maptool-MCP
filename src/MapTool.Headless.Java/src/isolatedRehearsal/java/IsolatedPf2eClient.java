// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.rptools.clientserver.ConnectionFactory;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.RemoteServerConfig;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.data.DataType;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.player.LocalPlayer;

/** A supervised passive observer or one-shot ordinary initializer in the isolated PF2E host. */
public final class IsolatedPf2eClient {
    static final String USERNAME = "sixc-observer";
    static final NativeAddOns.Reference REFERENCE = NativeConnectedFixtureClient.PF2E_REFERENCE;
    private static final long PROCESS_SECONDS = 240;
    private static final long TRANSFER_SECONDS = 110;
    static final String ORDINARY_MODE = "ordinary-initialization";
    static final String ORDINARY_OBSERVER_MODE = "ordinary-observation";
    private static volatile String stage = "arguments";

    private IsolatedPf2eClient() {}

    record Request(int port, Path report, String campaignIdSha256, String hostName, String archiveSha256,
                   boolean ordinary, boolean ordinaryObserver) {}

    private static final class Runner {
        final Pf2eEffects effects = new Pf2eEffects();
        final AtomicReference<IsolatedPf2eWrites> writes = new AtomicReference<>();
        volatile NativeConnectedFixtureClient client;
        volatile NativeExecution.Initialization initialization;

        void acceptFrame(byte[] frame) {
            var verifier = writes.get();
            require(verifier != null);
            verifier.accept(frame);
        }

        JsonObject failureProgress(String category) {
            var result = new JsonObject();
            result.add("effects", effects.summary());
            var connected = client;
            if (connected != null) {
                result.addProperty("armedWrites", connected.rehearsalArmedWrites());
                result.addProperty("wireWrites", connected.rehearsalWrites());
            }
            var nativeResult = initialization;
            if (nativeResult != null) {
                result.addProperty("nativeState", nativeResult.state().name());
                result.addProperty("nativeFinished", nativeResult.nativeFinished());
            }
            // Even a native failure can follow one or more transmitted effects.
            // Confirmation belongs to the supervisor's independent server verification.
            result.addProperty("uncertain", connected != null && connected.rehearsalGranted()
                    && ("timeout".equals(category) || nativeResult == null || nativeResult.uncertain()
                        || nativeResult.state() != NativeExecution.State.READY || connected.rehearsalArmedWrites() != 0));
            return result;
        }
    }

    static Request request(String[] args, Path root, String guardPort) {
        boolean ordinary = args.length == 6 && ORDINARY_MODE.equals(args[5]);
        boolean ordinaryObserver = args.length == 6 && ORDINARY_OBSERVER_MODE.equals(args[5]);
        require((args.length == 5 || ordinary || ordinaryObserver) && args[0].matches("[1-9][0-9]{0,4}")
                && args[0].equals(guardPort));
        int port = Integer.parseInt(args[0]);
        require(port <= 65535);
        Path report = Path.of(args[1]).toAbsolutePath().normalize();
        require(report.getParent().equals(root) && !Files.exists(report)
                && report.getFileName().toString().endsWith(".jsonl"));
        require(args[2].matches("[0-9a-f]{64}") && args[4].matches("[0-9a-f]{64}"));
        require(args[3].matches("codex-host-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"));
        require(!(ordinary || ordinaryObserver) || NativeConnectedFixtureClient.PF2E_ARCHIVE_SHA256.equals(args[4]));
        return new Request(port, report, args[2], args[3], args[4], ordinary, ordinaryObserver);
    }

    public static void main(String[] args) {
        Report report;
        Request request;
        try {
            IsolatedNetworkGuard.requireMode("client");
            require(GraphicsEnvironment.isHeadless() && Boolean.getBoolean("maptool.stageOne"));
            Path root = Path.of(System.getProperty("isolated.root")).toRealPath();
            Path data = Path.of(System.getProperty("MAPTOOL_DATADIR")).toRealPath();
            require(data.startsWith(root) && !root.equals(data));
            request = request(args, root, System.getProperty("isolated.port"));
            report = new Report(request.report());
        } catch (Throwable failure) {
            System.exit(1);
            return;
        }

        // Native transfer, parser and authentication logs may include campaign or secret data.
        System.setOut(new PrintStream(OutputStream.nullOutputStream()));
        System.setErr(new PrintStream(OutputStream.nullOutputStream()));
        Thread.ofVirtual().start(() -> {
            try { TimeUnit.SECONDS.sleep(request.ordinary() ? 360 : PROCESS_SECONDS); }
            catch (InterruptedException stopped) { return; }
            report.failure("timeout");
            Runtime.getRuntime().halt(2);
        });

        int exit = 1;
        NativeConnectedFixtureClient client = null;
        try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            stage = "credentials";
            String password = input.readLine();
            require(password != null && !password.isBlank() && password.length() <= 256);
            String username = request.ordinary() ? NativeConnectedFixtureClient.PF2E_RUNNER : USERNAME;
            var player = new LocalPlayer(username, password);
            password = null;
            var profile = new NativeConnectedFixtureClient.PassiveFixture(REFERENCE,
                    request.campaignIdSha256(), request.archiveSha256());
            var connection = ConnectionFactory.getInstance().createConnection(username,
                    new RemoteServerConfig.Socket("127.0.0.1", request.port()));
            var runner = request.ordinary() ? new Runner() : null;
            report.runner = runner;
            client = runner == null
                    ? new NativeConnectedFixtureClient(player, connection, request.hostName(), profile)
                    : new NativeConnectedFixtureClient(player, connection, request.hostName(),
                            new NativeConnectedFixtureClient.ConnectedRehearsal(profile, runner.effects, runner::acceptFrame));
            if (runner != null) runner.client = client;
            run(request, report, input, client, runner);
            exit = 0;
        } catch (Throwable failure) {
            report.failure(client == null || client.failureCategory() == null ? "rejected" : client.failureCategory());
        }
        System.exit(exit);
    }

    private static void run(Request request, Report report, BufferedReader input,
                            NativeConnectedFixtureClient client, Runner runner) throws Exception {
        boolean initialized = false;
        boolean cleanStop = false;
        NativeServerSnapshot baseline = null;
        NativeServerSnapshot finalSnapshot = null;
        try {
            stage = "passive-runtime";
            MapTool.initializeStageOne(client);
            initialized = true;
            stage = "native-connect";
            try { IsolatedNetworkGuard.allowClientConnection(); }
            catch (Throwable failure) {
                report.connectionFailure("guard-arm", failure, client.failureCategory());
                throw failure;
            }
            try { client.start(); }
            catch (Throwable failure) {
                report.connectionFailure(startSubphase(failure), failure, client.failureCategory());
                throw failure;
            } finally {
                try { IsolatedNetworkGuard.closeClientAccess(); }
                catch (Throwable failure) {
                    report.connectionFailure("guard-close", failure, client.failureCategory());
                    throw failure;
                }
            }

            stage = "passive-baseline";
            awaitReady(client, request);
            baseline = capture(client, request);
            stage = "archive-transfer";
            prepare(client, request);
            stage = "passive-ready";
            require(baseline.fingerprint().equals(capture(client, request).fingerprint()));
            require(client.assetRequested() && client.assetCompletelyReceived());
            DataStoreDto data = null;
            if (runner != null || request.ordinaryObserver()) {
                data = settledData();
                require(baseline.fingerprint().equals(capture(client, request).fingerprint()));
            }
            var ready = readyReport(request, client.wireCampaignSha256(), client.wireGameDataSha256(), data);
            if (runner != null) {
                report.write(ready);
                stage = "ordinary-grant";
                awaitControl(input, client, request, false, "RUN");
                require(baseline.fingerprint().equals(capture(client, request).fingerprint()));
                var grantBaseline = settledData();
                require(IsolatedPf2eWrites.normalizedDigest(data).equals(IsolatedPf2eWrites.normalizedDigest(grantBaseline)));
                require(baseline.fingerprint().equals(capture(client, request).fingerprint()));
                finalSnapshot = ordinaryInitialization(client, request, report, runner, grantBaseline);
            } else {
                report.write(ready);
                finalSnapshot = baseline;
            }

            stage = runner == null ? "observation" : "ordinary-observation";
            awaitControl(input, client, request, runner != null, "STOP");
            stage = runner == null ? "final-passive-comparison" : "final-ordinary-comparison";
            require(finalSnapshot.fingerprint().equals(capture(client, request, runner != null).fingerprint()));
            cleanStop = true;
        } finally {
            if (!cleanStop) StageOne.stopping.countDown();
            try {
                client.close();
                require(client.getState() == MapToolClient.State.Closed && !client.getConnection().isAlive()
                        && !client.guardedConnection().isAlive());
                if (cleanStop) {
                    // Native receiver has joined. Drain queued messages before comparing again.
                    require(client.clean() && StageOne.stopping.getCount() != 0);
                    require(finalSnapshot.fingerprint().equals(NativeServerSnapshot.capture(client).fingerprint()));
                    onEdt(() -> { requireRegistration(runner != null); return null; });
                }
            } catch (Throwable failure) {
                report.connectionCleanupFailure("client-cleanup", failure);
                throw failure;
            } finally {
                StageOne.stopping.countDown();
                try {
                    if (initialized) {
                        onEdt(() -> {
                            NativeLibraryAssets.close();
                            NativeGameData.clear();
                            return null;
                        });
                        NativeLibraryAssets.awaitVerificationCleanup();
                    }
                } catch (Throwable failure) {
                    report.connectionCleanupFailure("runtime-cleanup", failure);
                    throw failure;
                }
            }
        }
        require(cleanStop && client.clean());
        stage = "closed";
        report.write(runner == null ? stoppedReport() : ordinaryStoppedReport());
    }

    private static void awaitControl(BufferedReader input, NativeConnectedFixtureClient client, Request request,
                                     boolean registered, String expected) throws Exception {
        var control = new CompletableFuture<String>();
        Thread.ofVirtual().start(() -> {
            try { control.complete(input.readLine()); }
            catch (Exception error) { control.completeExceptionally(error); }
        });
        while (!control.isDone()) {
            onEdt(() -> { requireReady(client, request, registered); return null; });
            Thread.sleep(100);
        }
        require(expected.equals(control.get()));
    }

    private static NativeServerSnapshot ordinaryInitialization(NativeConnectedFixtureClient client, Request request,
            Report report, Runner runner, DataStoreDto baseline) throws Exception {
        stage = "ordinary-initialization";
        require(runner.writes.compareAndSet(null, new IsolatedPf2eWrites(baseline)));
        var grant = onEdt(() -> {
            requireReady(client, request);
            runner.effects.begin(baseline, client.getCampaign());
            return NativeExecution.authorizeConnectedRehearsal(client, client.getCampaign().getId().toString());
        });
        // initialize() begins an asynchronous native datastore preflight and returns
        // before the EDT enters the potentially long native callback.
        var initialization = onEdt(() -> {
            runner.initialization = NativeExecution.initialize(grant);
            return runner.initialization;
        });
        initialization.await(120, TimeUnit.SECONDS);
        stage = "ordinary-effects-verification";
        var before = capture(client, request, true);
        var data = settledData();
        runner.writes.get().requireComplete();
        require(runner.writes.get().count() == 23 && client.rehearsalWrites() == 23);
        onEdt(() -> {
            requireReady(client, request, true);
            require(Pf2eRehearsal.ordinaryComplete(initialization.state(), initialization.phase(),
                    initialization.nativeFinished(), initialization.uncertain(), NativeExecution.executionReady(grant),
                    NativeConnectedFixtureClient.ordinaryData(data, REFERENCE.namespace()), client.clean(),
                    true, Pf2eRehearsal.expectedWithholding(initialization.dispatchAttempts()),
                    initialization.presentation().size()));
            runner.effects.verify(data, client.getCampaign());
            var effects = runner.effects.summary();
            require(effects.get("reusedGmButtons").getAsInt() == 50 && effects.get("reusedCampaignButtons").getAsInt() == 1
                    && effects.get("createdGmButtons").getAsInt() == 0 && effects.get("createdCampaignButtons").getAsInt() == 0);
            return null;
        });
        var after = capture(client, request, true);
        require(before.fingerprint().equals(after.fingerprint()));
        var result = new JsonObject();
        result.addProperty("status", "applied");
        result.add("effects", runner.effects.summary());
        result.addProperty("nativeState", initialization.state().name());
        result.addProperty("nativeFinished", initialization.nativeFinished());
        result.addProperty("uncertain", initialization.uncertain());
        result.addProperty("presentationObservations", initialization.presentation().size());
        result.addProperty("dispatchAttempts", initialization.dispatchAttempts().size());
        result.addProperty("wireWrites", client.rehearsalWrites());
        result.addProperty("registered", true);
        result.addProperty("executionReady", false);
        result.addProperty("nativeFlagFalse", true);
        result.addProperty("nativeGameDataSha256", IsolatedPf2eWrites.normalizedDigest(data));
        report.write(result);
        return after;
    }

    private static DataStoreDto settledData() throws Exception {
        onEdt(() -> null);
        var first = new DataStoreManager().toDto().get(5, TimeUnit.SECONDS);
        onEdt(() -> null);
        var second = new DataStoreManager().toDto().get(5, TimeUnit.SECONDS);
        require(IsolatedPf2eWrites.normalizedDigest(first).equals(IsolatedPf2eWrites.normalizedDigest(second)));
        return second;
    }

    private static void awaitReady(NativeConnectedFixtureClient client, Request request) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        require(StageOne.campaignReady.await(45, TimeUnit.SECONDS));
        while (true) {
            if (onEdt(() -> {
                require(client.clean() && StageOne.stopping.getCount() != 0);
                require(StageOne.campaignGeneration() == 1 && campaignMatches(client, request));
                return client.getState() == MapToolClient.State.Connected && client.rosterMatches()
                        && "ready".equals(NativeGameData.status()) && NativeAdapter.selection.hasCurrentMap(client);
            })) break;
            require(System.nanoTime() < deadline);
            Thread.sleep(25);
        }
        onEdt(() -> { requireReady(client, request); return null; });
    }

    private static boolean campaignMatches(NativeConnectedFixtureClient client, Request request) {
        return request.campaignIdSha256().equals(NativeConnectedFixtureClient.sha256(
                client.getCampaign().getId().toString().getBytes(StandardCharsets.UTF_8)));
    }

    private static void requireReady(NativeConnectedFixtureClient client, Request request) {
        requireReady(client, request, false);
    }

    private static void requireReady(NativeConnectedFixtureClient client, Request request, boolean registered) {
        require(MapTool.getClient() == client && StageOne.passiveRuntimeReady() && client.clean()
                && StageOne.stopping.getCount() != 0 && client.getState() == MapToolClient.State.Connected
                && client.getConnection().isAlive() && client.rosterMatches() && client.getPlayer().isGM()
                && StageOne.campaignGeneration() == 1 && campaignMatches(client, request)
                && !NativeEvents.synchronizing() && "ready".equals(NativeGameData.status())
                && NativeAdapter.selection.hasCurrentMap(client) && NativeAddOns.isOnlyReference(REFERENCE)
                && Window.getWindows().length == 0);
        requireRegistration(registered);
    }

    private static void requireRegistration(boolean registered) {
        require(registered == new LibraryManager().addOnLibraryExists(REFERENCE.namespace()));
    }

    private static NativeServerSnapshot capture(NativeConnectedFixtureClient client, Request request) throws Exception {
        return capture(client, request, false);
    }

    private static NativeServerSnapshot capture(NativeConnectedFixtureClient client, Request request, boolean registered) throws Exception {
        onEdt(() -> { requireReady(client, request, registered); return null; });
        var flag = new DataStoreManager().getDefaultDataStoreForRemoteUpdate()
                .getProperty("addon:", REFERENCE.namespace(), "internal:needsInit").get(5, TimeUnit.SECONDS);
        require(flag != null && !flag.isUndefined() && flag.getDataType() == DataType.BOOLEAN && !flag.asBoolean());
        var snapshot = NativeServerSnapshot.capture(client);
        require(request.campaignIdSha256().equals(NativeConnectedFixtureClient.sha256(
                snapshot.campaignId().getBytes(StandardCharsets.UTF_8))));
        onEdt(() -> { requireReady(client, request, registered); return null; });
        return snapshot;
    }

    private static void prepare(NativeConnectedFixtureClient client, Request request) throws Exception {
        var parameters = new JsonObject();
        parameters.addProperty("namespace", REFERENCE.namespace());
        parameters.addProperty("assetKey", REFERENCE.assetKey());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TRANSFER_SECONDS);
        while (true) {
            var status = onEdt(() -> {
                requireReady(client, request);
                return (Map<?, ?>) NativeLibraryAssets.request(parameters, client.getServerCommand()::getAsset);
            });
            require(System.nanoTime() < deadline);
            if ("ready".equals(status.get("state"))) {
                require(Boolean.TRUE.equals(status.get("prepared")) && client.assetCompletelyReceived());
                onEdt(() -> {
                    require(request.archiveSha256().equals(NativeConnectedFixtureClient.sha256(
                            NativeLibraryAssets.verifiedArchive(parameters))));
                    requireReady(client, request);
                    return null;
                });
                return;
            }
            require("requested".equals(status.get("state")) || "receiving".equals(status.get("state"))
                    || "verifying".equals(status.get("state")));
            Thread.sleep(100);
        }
    }

    static JsonObject readyReport(Request request, String wireCampaign, String wireData, DataStoreDto nativeData) {
        require(wireCampaign != null && wireCampaign.matches("[0-9a-f]{64}")
                && wireData != null && wireData.matches("[0-9a-f]{64}"));
        require((request.ordinary() || request.ordinaryObserver()) == (nativeData != null));
        var result = new JsonObject();
        result.addProperty("status", "ready");
        result.addProperty("campaignIdSha256", request.campaignIdSha256());
        result.addProperty("archiveSha256", request.archiveSha256());
        result.addProperty("wireCampaignSha256", wireCampaign);
        result.addProperty("wireGameDataSha256", wireData);
        if (nativeData != null) result.addProperty("nativeGameDataSha256", IsolatedPf2eWrites.normalizedDigest(nativeData));
        result.addProperty("archiveVerified", true);
        result.addProperty("nativeFlagFalse", true);
        result.addProperty("noRegistration", true);
        result.addProperty("rosterVerified", true);
        result.addProperty("rosterCount", 2);
        result.addProperty("username", request.ordinary() ? NativeConnectedFixtureClient.PF2E_RUNNER : USERNAME);
        result.addProperty("role", "GM");
        return result;
    }

    static JsonObject stoppedReport() {
        var result = new JsonObject();
        result.addProperty("status", "stopped");
        result.addProperty("unchanged", true);
        result.addProperty("clientClosed", true);
        result.addProperty("noRegistration", true);
        return result;
    }

    static JsonObject ordinaryStoppedReport() {
        var result = new JsonObject();
        result.addProperty("status", "stopped");
        result.addProperty("clientClosed", true);
        result.addProperty("verified", true);
        result.addProperty("registered", true);
        return result;
    }

    private static <T> T onEdt(Callable<T> operation) throws Exception {
        var result = new CompletableFuture<T>();
        EventQueue.invokeLater(() -> {
            if (result.isCancelled()) return;
            try { result.complete(operation.call()); }
            catch (Exception | LinkageError failure) { result.completeExceptionally(failure); }
        });
        try { return result.get(5, TimeUnit.SECONDS); }
        finally { result.cancel(false); }
    }

    // Only pinned connection-related Java frames distinguish the two synchronous native start steps.
    static String startSubphase(Throwable failure) {
        String subphase = startSubphaseFromTrace(failure);
        if (subphase != null) return subphase;
        subphase = startSubphaseFromTrace(failure.getCause());
        return subphase == null ? "client-start" : subphase;
    }

    private static String startSubphaseFromTrace(Throwable failure) {
        if (failure == null) return null;
        for (var frame : failure.getStackTrace()) {
            switch (allowedFrame(frame)) {
                case "SocketConnection.open", "NativeConnectedFixtureClient$Guard.open" -> { return "socket-open"; }
                case "ClientHandshake.startHandshake", "ClientHandshake.startHandshakeInternal",
                     "ClientHandshake.sendMessage", "PublicPrivateKeyStore.getKeys" -> { return "handshake-start"; }
                default -> { }
            }
        }
        return null;
    }

    private static String allowedFrame(StackTraceElement frame) {
        // Match fully-qualified class and exact method together before returning any derived label.
        if (frame.getMethodName().contains(".")) return "unknown";
        return switch (frame.getClassName() + "." + frame.getMethodName()) {
            case "net.rptools.maptool.headless.IsolatedNetworkGuard.requireMode",
                 "net.rptools.maptool.headless.IsolatedNetworkGuard.allowClientConnection",
                 "net.rptools.maptool.headless.IsolatedNetworkGuard.closeClientAccess",
                 "net.rptools.maptool.headless.IsolatedNetworkGuard.checkConnect",
                 "net.rptools.maptool.headless.IsolatedNetworkGuard.checkPermission",
                 "net.rptools.maptool.headless.IsolatedNetworkGuard.checkListen",
                 "net.rptools.maptool.headless.IsolatedNetworkGuard.checkAccept",
                 "net.rptools.maptool.headless.NativeConnectedFixtureClient.start",
                 "net.rptools.maptool.headless.NativeConnectedFixtureClient.close",
                 "net.rptools.maptool.headless.NativeConnectedFixtureClient$Guard.open",
                 "net.rptools.maptool.headless.NativeConnectedFixtureClient$Guard.reject",
                 "net.rptools.maptool.headless.NativeConnectedFixtureClient$Guard.sendMessage",
                 "net.rptools.maptool.headless.NativeConnectedFixtureClient$Guard.finishClose",
                 "net.rptools.clientserver.simple.connection.SocketConnection.open",
                 "net.rptools.clientserver.simple.connection.SocketConnection.initialize",
                 "net.rptools.clientserver.simple.connection.SocketConnection.isAlive",
                 "net.rptools.clientserver.simple.connection.SocketConnection.onClose",
                 "java.net.Socket.connect", "java.net.Socket.<init>", "java.net.Socket.getInputStream",
                 "java.net.Socket.getOutputStream", "java.net.InetAddress.getByName",
                 "java.net.InetAddress.getAllByName", "java.net.InetAddress.getLocalHost",
                 "java.net.InetSocketAddress.<init>", "sun.nio.ch.NioSocketImpl.connect",
                 "net.rptools.maptool.client.MapToolClient.start", "net.rptools.maptool.client.MapToolClient.close",
                 "net.rptools.maptool.client.MapToolConnection.start", "net.rptools.maptool.client.MapToolConnection.close",
                 "net.rptools.maptool.server.ClientHandshake.startHandshake",
                 "net.rptools.maptool.server.ClientHandshake.startHandshakeInternal",
                 "net.rptools.maptool.server.ClientHandshake.sendMessage",
                 "net.rptools.maptool.util.cipher.PublicPrivateKeyStore.getKeys",
                 "net.rptools.maptool.headless.NativeLibraryAssets.close",
                 "net.rptools.maptool.headless.NativeLibraryAssets.awaitVerificationCleanup",
                 "net.rptools.maptool.headless.NativeGameData.clear",
                 "net.rptools.maptool.headless.IsolatedPf2eClient.run",
                 "net.rptools.maptool.headless.IsolatedPf2eClient.require" ->
                    frame.getClassName().substring(frame.getClassName().lastIndexOf('.') + 1) + "." + frame.getMethodName();
            default -> "unknown";
        };
    }

    private static String allowedExceptionType(Throwable failure) {
        return switch (failure.getClass().getName()) {
            case "java.lang.SecurityException", "java.security.AccessControlException", "java.io.IOException",
                 "java.net.SocketException", "java.net.ConnectException", "java.net.SocketTimeoutException",
                 "java.net.UnknownHostException", "java.net.BindException", "java.net.NoRouteToHostException",
                 "java.lang.IllegalStateException", "java.lang.IllegalArgumentException", "java.lang.NullPointerException",
                 "java.lang.UnsupportedOperationException", "java.lang.InterruptedException",
                 "java.util.concurrent.ExecutionException", "java.util.concurrent.CompletionException",
                 "java.util.concurrent.TimeoutException", "java.awt.HeadlessException",
                 "java.lang.ExceptionInInitializerError", "java.lang.NoClassDefFoundError", "java.lang.LinkageError",
                 "java.lang.AssertionError", "java.lang.RuntimeException" -> failure.getClass().getSimpleName();
            default -> "unknown";
        };
    }

    private static JsonObject exceptionEvidence(Throwable failure) {
        var result = new JsonObject();
        result.addProperty("exceptionType", allowedExceptionType(failure));
        String label = "unknown";
        int line = 0;
        for (var frame : failure.getStackTrace()) {
            var allowed = allowedFrame(frame);
            if ("unknown".equals(allowed)) continue;
            label = allowed;
            line = Math.max(0, frame.getLineNumber());
            break;
        }
        result.addProperty("frame", label);
        result.addProperty("line", line);
        return result;
    }

    private static JsonObject connectionEvidence(String subphase, Throwable failure) {
        var result = exceptionEvidence(failure);
        result.addProperty("subphase", subphase);
        if (failure.getCause() != null) result.add("cause", exceptionEvidence(failure.getCause()));
        return result;
    }

    static final class Report {
        private final Path path;
        private boolean started;
        private boolean finished;
        private JsonObject connectionFailure;
        private String connectionCategory;
        private JsonObject cleanupFailure;
        private volatile Runner runner;

        Report(Path path) { this.path = path; }

        synchronized void write(JsonObject result) throws Exception {
            require(!finished);
            var option = started ? StandardOpenOption.APPEND : StandardOpenOption.CREATE_NEW;
            Files.writeString(path, result.toString() + "\n", StandardCharsets.UTF_8, option, StandardOpenOption.WRITE);
            started = true;
            String status = result.get("status").getAsString();
            finished = !"ready".equals(status) && !"applied".equals(status);
        }

        synchronized void connectionFailure(String subphase, Throwable failure, String category) {
            // Capture the original failure before either the network guard or native runtime is closed.
            if (connectionFailure == null) {
                connectionFailure = connectionEvidence(subphase, failure);
                connectionCategory = category == null ? "rejected" : category;
            } else {
                connectionCleanupFailure(subphase, failure);
            }
        }

        synchronized void connectionCleanupFailure(String subphase, Throwable failure) {
            if (connectionFailure != null && cleanupFailure == null)
                cleanupFailure = connectionEvidence(subphase, failure);
        }

        synchronized JsonObject failureRecord(String failedStage, String category) {
            var result = new JsonObject();
            result.addProperty("status", "failed");
            result.addProperty("stage", connectionFailure == null ? failedStage : "native-connect");
            result.addProperty("category", connectionFailure == null ? category : connectionCategory);
            if (connectionFailure != null) result.add("connectionFailure", connectionFailure);
            if (cleanupFailure != null) result.add("cleanupFailure", cleanupFailure);
            if (runner != null) result.add("ordinaryProgress", runner.failureProgress(category));
            return result;
        }

        synchronized void failure(String category) {
            if (finished) return;
            var result = failureRecord(stage, category);
            try { write(result); }
            catch (Exception ignored) { /* No fallback to unsanitized logs. */ }
        }
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("Isolated passive client prerequisite failed");
    }
}
