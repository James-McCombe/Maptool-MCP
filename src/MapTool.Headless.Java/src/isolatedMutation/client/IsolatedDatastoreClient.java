// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import net.rptools.clientserver.ConnectionFactory;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.MapToolMacroContext;
import net.rptools.maptool.client.RemoteServerConfig;
import net.rptools.maptool.client.macro.MacroLocationFactory;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.MTScriptDataConversion;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.ServerCommand;
import net.rptools.maptool.server.proto.ZoneDto;

/** One fixed synthetic datastore write or a fresh passive datastore observer. */
public final class IsolatedDatastoreClient {
    private static final int PROCESS_SECONDS = 180;
    private static final String SCRIPT = "[h:data.setData('" + DatastoreFixture.TYPE + "','"
            + DatastoreFixture.NAMESPACE + "','" + DatastoreFixture.PROPERTY + "','" + DatastoreFixture.AFTER_JSON + "')]";
    private static final GUID MAP_ID = GUID.valueOf(VanillaFixture.MAP_ID);

    private IsolatedDatastoreClient() {}

    public static void main(String[] args) {
        Session session;
        try {
            IsolatedNetworkGuard.requireMode("client");
            require(IsolatedPreferencesFactory.isActive() && GraphicsEnvironment.isHeadless()
                    && Boolean.getBoolean("maptool.stageOne"));
            Path root = Path.of(System.getProperty("isolated.root")).toRealPath();
            Path data = Path.of(System.getProperty("MAPTOOL_DATADIR")).toRealPath();
            require(data.startsWith(root) && !root.equals(data));
            require(args.length == 2 && java.util.List.of("writer", "callback-writer", "observer", "ordinary-writer",
                    "ordinary-observer").contains(args[1]));
            Path destination = Path.of(args[0]).toAbsolutePath().normalize();
            require(args[0].equals(destination.toString()) && destination.getParent().equals(root)
                    && destination.getFileName().toString().endsWith(".jsonl") && !Files.exists(destination));
            String port = System.getProperty("isolated.port");
            require(port != null && port.matches("[1-9][0-9]{0,4}") && Integer.parseInt(port) <= 65535);
            session = new Session(args[1], Integer.parseInt(port), destination);
        } catch (Exception | LinkageError error) {
            System.exit(1);
            return;
        }

        // Native diagnostic strings may include the fixture secret or values. Keep only the
        // bounded status records written by the synthetic session.
        System.setErr(new PrintStream(OutputStream.nullOutputStream()));
        System.setOut(System.err);
        Thread.ofVirtual().start(() -> {
            try { TimeUnit.SECONDS.sleep(PROCESS_SECONDS); }
            catch (InterruptedException stopped) { return; }
            session.evidence.fail("watchdog-timeout");
            session.failure(null);
            Runtime.getRuntime().halt(2);
        });

        int exit = 1;
        try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            session.run(input);
            exit = 0;
        } catch (Throwable failure) {
            if (!session.evidence.hasFailure()) session.evidence.fail("session-failure");
            session.failure(failure);
        }
        System.exit(exit);
    }

    private static final class Session {
        private final boolean writer;
        private final boolean callbackWriter;
        private final boolean ordinaryWriter, ordinaryObserver;
        private final int port;
        private final String username;
        private final Path report;
        private final DatastoreWriteEvidence evidence = new DatastoreWriteEvidence();
        private volatile String stage = "credentials";
        private volatile IsolatedDatastoreTransport transport;
        private MapToolClient client;
        private volatile ZoneDto baseline;
        private volatile boolean dataChanged, nativeDataVerified;
        private volatile boolean ordinaryArchivePrepared, ordinaryRegistered;
        private volatile Boolean ordinaryPreflightExecutionReady = false, ordinaryExecutionReady = false;
        private volatile NativeExecution.Initialization ordinaryInitialization;
        private boolean failed;

        Session(String role, int port, Path report) throws IOException {
            ordinaryWriter = role.equals("ordinary-writer");
            ordinaryObserver = role.equals("ordinary-observer");
            writer = !role.equals("observer") && !ordinaryObserver;
            callbackWriter = role.equals("callback-writer");
            this.port = port;
            this.report = report;
            username = writer ? IsolatedFixtureTransport.WRITER : IsolatedFixtureTransport.OBSERVER;
            Files.createFile(report);
        }

        void run(BufferedReader input) throws Throwable {
            Throwable primary = null;
            boolean initialized = false;
            try {
                var secret = input.readLine();
                require(secret != null && !secret.isBlank() && secret.length() <= 256);
                var player = new LocalPlayer(username, secret);
                var connection = ConnectionFactory.getInstance().createConnection(username,
                        new RemoteServerConfig.Socket("127.0.0.1", port));
                transport = new IsolatedDatastoreTransport(connection, username, evidence, ordinaryWriter || ordinaryObserver);
                client = new DatastoreClient(player, transport, writer, evidence, ordinaryWriter);

                stage = "native-runtime";
                MapTool.initializeStageOne(client);
                initialized = true;
                stage = "connection";
                client.start();
                stage = "initial-model";
                awaitReady();

                var imported = transport.initialCampaign();
                require(imported != null && transport.wireDataVerified());
                baseline = imported.getZones(0);
                onEdt(() -> { verifyCampaign(); return null; });
                verifyData(!writer); // Verify native import before GetZone could refresh model state.

                stage = "authoritative-zone-read";
                var refresh = onEdt(() -> NativeMutationRefresh.request(client, MAP_ID, 5_000, this::healthy));
                var current = refresh.get(8, TimeUnit.SECONDS);
                require(current.activityCursorReset() && transport.readVerified() && transport.reads() == 1);
                VanillaFixture.assertZone(baseline, current.zone());
                onEdt(() -> { verifyCampaign(); return null; });
                verifyData(!writer);
                JsonObject ordinaryParameters = null;
                if (ordinaryWriter) {
                    stage = "ordinary-archive-preparation";
                    onEdt(() -> {
                        require(healthy());
                        NativeContext.switchMap(client.getCampaign().getZone(MAP_ID));
                        return null;
                    });
                    ordinaryParameters = IsolatedOrdinaryWriter.prepare();
                    ordinaryArchivePrepared = true;
                }
                verifyOrdinaryRegistration(false);
                publish("ready");

                if (writer) {
                    stage = "await-run";
                    byte[] callbackFrame = null;
                    if (callbackWriter) {
                        String control = awaitControl(input, DatastoreCallbackTransfer.CONTROL_LENGTH);
                        stage = "callback-transfer-input";
                        callbackFrame = DatastoreCallbackTransfer.decodeRun(control, callbackWriter);
                    } else require("RUN".equals(awaitControl(input, 3)));
                    verifyData(false);
                    onEdt(() -> { verifyCampaign(); return null; });
                    if (callbackWriter) {
                        stage = "callback-transfer";
                        runCallbackTransfer(callbackFrame);
                    } else if (ordinaryWriter) {
                        stage = "ordinary-initialization";
                        runOrdinary(ordinaryParameters);
                    } else {
                        stage = "script";
                        runFixedScript();
                    }
                    stage = "notification-completion";
                    try { evidence.commandCompletion().get(5, TimeUnit.SECONDS); }
                    catch (TimeoutException expired) { throw evidence.fail("notification-timeout"); }
                    stage = "local-verification";
                    verifyData(true);
                    onEdt(() -> { verifyCampaign(); return null; });
                    evidence.complete();
                    publish("applied");
                }

                stage = "await-stop";
                require("STOP".equals(awaitControl(input, 4)));
                stage = "final-local-comparison";
                verifyData(true);
                onEdt(() -> { verifyCampaign(); return null; });
                verifyOrdinaryRegistration(ordinaryWriter);
            } catch (Throwable failure) {
                primary = failure;
                if (!evidence.hasFailure()) evidence.fail(stage);
                // Preserve primary stage and state before cleanup. The supervisor requires a
                // separate successful departure and can reconcile the host observation.
            } finally {
                try { cleanup(initialized); }
                catch (Throwable cleanupFailure) {
                    if (primary == null) {
                        primary = cleanupFailure;
                        stage = "client-cleanup";
                        evidence.fail(stage);
                    } else primary.addSuppressed(cleanupFailure);
                }
            }
            if (primary != null) throw primary;
            if (evidence.hasFailure()) {
                stage = "client-cleanup";
                throw new IllegalStateException("Synthetic datastore transport failed during cleanup");
            }
            stage = "closed";
            publish("stopped");
        }

        private void runFixedScript() throws Exception {
            onEdt(() -> {
                require(healthy());
                executeFixedScript(client, evidence);
                return null;
            });
        }

        private void runCallbackTransfer(byte[] capturedFrame) throws Exception {
            onEdt(() -> {
                require(healthy());
                executeCallbackTransfer(client, evidence, capturedFrame);
                return null;
            });
        }

        private void runOrdinary(JsonObject parameters) throws Exception {
            var fixture = (DatastoreClient) client;
            // Until measured around the grant and its completion, readiness is unknown.
            ordinaryPreflightExecutionReady = null;
            ordinaryExecutionReady = null;
            var run = onEdt(() -> {
                require(healthy() && ordinaryArchivePrepared);
                var initialized = IsolatedOrdinaryWriter.begin(fixture, parameters,
                        ready -> ordinaryPreflightExecutionReady = ready);
                ordinaryInitialization = initialized.initialization();
                return initialized;
            });
            ordinaryInitialization.await(25, TimeUnit.SECONDS);
            onEdt(() -> {
                require(healthy());
                ordinaryExecutionReady = NativeExecution.executionReady(run.authorization());
                require(Boolean.FALSE.equals(ordinaryExecutionReady));
                IsolatedOrdinaryWriter.verifyCompleted(fixture, run, evidence);
                ordinaryRegistered = true;
                return null;
            });
        }

        private void verifyOrdinaryRegistration(boolean registered) throws Exception {
            if (ordinaryWriter || ordinaryObserver) onEdt(() -> {
                require(new LibraryManager().addOnLibraryExists(DatastoreFixture.NAMESPACE) == registered);
                return null;
            });
        }

        private void cleanup(boolean initialized) throws Throwable {
            Throwable first = null;
            StageOne.stopping.countDown();
            try {
                if (transport != null) transport.beginClose();
                if (client != null) client.close();
            } catch (Throwable error) {
                evidence.cleanupFailed("client-close");
                first = error;
            }
            try {
                if (transport != null) transport.finishClose();
            } catch (Throwable error) {
                evidence.cleanupFailed("receiver-close");
                if (first == null) first = error;
                else first.addSuppressed(error);
            }
            try {
                if (initialized) {
                    onEdt(() -> { NativePathPreview.close(); NativeLibraryAssets.close(); NativeGameData.clear(); return null; });
                    NativeLibraryAssets.awaitVerificationCleanup();
                }
            } catch (Throwable error) {
                evidence.cleanupFailed("runtime-cleanup");
                if (first == null) first = error;
                else first.addSuppressed(error);
            }
            if (first != null) throw first;
            if (client != null && !(client.getState() == MapToolClient.State.Closed && !client.getConnection().isAlive())) {
                evidence.cleanupFailed("closure-verification");
                throw new IllegalStateException("Synthetic datastore closure rejected");
            }
            if (!evidence.hasFailure() && !(client != null && transport.complete())) {
                evidence.cleanupFailed("closure-verification");
                throw new IllegalStateException("Synthetic datastore closure rejected");
            }
        }

        private boolean healthy() {
            return EventQueue.isDispatchThread() && transport.clean() && StageOne.stopping.getCount() != 0
                    && client == MapTool.getClient() && StageOne.passiveRuntimeReady()
                    && client.getState() == MapToolClient.State.Connected && client.getConnection().isAlive()
                    && client.getPlayer().isGM() && Window.getWindows().length == 0
                    && StageOne.campaignGeneration() == 1 && NativeEvents.mutationPolicyAvailable()
                    && client.getCampaign() != null && client.getCampaign().getId().toString().equals(VanillaFixture.CAMPAIGN_ID)
                    && "ready".equals(NativeGameData.status()) && (ordinaryWriter || ordinaryObserver
                        ? transport.wireAddOnsVerified() && NativeAddOns.isOnlyReference(IsolatedOrdinaryWriter.reference())
                        : NativeAddOns.isUnchangedEmptyHandshake())
                    && client.getPlayerList().size() == 2 && client.getPlayerList().stream()
                        .collect(Collectors.toMap(Player::getName, Player::getRole))
                        .equals(Map.of(IsolatedFixtureTransport.HOST, Player.Role.GM, username, Player.Role.GM));
        }

        private void awaitReady() throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
            require(StageOne.campaignReady.await(45, TimeUnit.SECONDS));
            while (!onEdt(this::healthy)) {
                require(transport.clean() && !evidence.hasFailure() && System.nanoTime() < deadline);
                Thread.sleep(25);
            }
        }

        private String awaitControl(BufferedReader input, int limit) throws Exception {
            var control = new CompletableFuture<String>();
            Thread.ofVirtual().start(() -> {
                try { control.complete(callbackWriter || ordinaryWriter || ordinaryObserver
                        ? DatastoreCallbackTransfer.readControl(input, limit) : input.readLine()); }
                catch (Exception failure) { control.completeExceptionally(failure); }
            });
            while (!control.isDone()) {
                require(!evidence.hasFailure() && onEdt(this::healthy));
                Thread.sleep(50);
            }
            require(!evidence.hasFailure() && onEdt(this::healthy));
            return control.get();
        }

        private void verifyCampaign() {
            require(healthy());
            VanillaFixture.assertCampaign(client.getCampaign().toDto(), baseline);
        }

        private void verifyData(boolean changed) throws Exception {
            nativeDataVerified = false;
            var manager = new DataStoreManager();
            DatastoreFixture.assertData(manager.toDto().get(5, TimeUnit.SECONDS), changed);
            DatastoreFixture.assertData(manager.toDto().get(5, TimeUnit.SECONDS), changed);
            dataChanged = changed;
            nativeDataVerified = true;
        }

        private synchronized void publish(String type) throws IOException {
            require(!failed && nativeDataVerified && baseline != null);
            var record = status(type);
            record.addProperty("role", "GM");
            record.addProperty("campaignId", VanillaFixture.CAMPAIGN_ID);
            record.addProperty("zoneSha256", VanillaFixture.zoneSha256(baseline));
            record.addProperty("dataSha256", DatastoreFixture.digest(dataChanged));
            record.addProperty("dataChanged", dataChanged);
            if (type.equals("stopped")) record.addProperty("clientClosed", true);
            write(record);
        }

        synchronized void failure(Throwable cause) {
            if (failed) return;
            failed = true;
            var record = status("failure");
            record.addProperty("stage", stage);
            String category = transport == null ? null : transport.failureCategory();
            record.addProperty("category", category != null ? category
                    : cause == null ? "timeout" : "rejected");
            if (cause != null) {
                for (int depth = 0; depth < 8 && cause.getCause() != null && cause.getCause() != cause; depth++) {
                    cause = cause.getCause();
                }
                record.addProperty("exceptionType", cause.getClass().getName());
                for (var frame : cause.getStackTrace()) {
                    if (frame.getClassName().startsWith("net.rptools.maptool.") && frame.getLineNumber() > 0
                            && !frame.getMethodName().equals("require")) {
                        record.addProperty("frame", frame.getClassName() + "." + frame.getMethodName() + ":" + frame.getLineNumber());
                        break;
                    }
                }
            }
            try { write(record); }
            catch (IOException ignored) { /* Supervisor detects unsuccessful child exit. */ }
        }

        private JsonObject status(String type) {
            var result = new JsonObject();
            result.addProperty("type", type);
            result.addProperty("username", username);
            result.addProperty("callbackWriter", callbackWriter);
            if (ordinaryWriter || ordinaryObserver) {
                result.addProperty("ordinaryWriter", ordinaryWriter);
                result.addProperty("ordinaryObserver", ordinaryObserver);
                result.addProperty("ordinaryArchivePrepared", ordinaryArchivePrepared);
                result.addProperty("ordinaryRegistered", ordinaryRegistered);
                result.addProperty("ordinaryNativeFinished", ordinaryInitialization != null && ordinaryInitialization.nativeFinished());
                result.addProperty("ordinaryPreflightExecutionReady", ordinaryPreflightExecutionReady);
                result.addProperty("ordinaryExecutionReady", ordinaryExecutionReady);
                result.addProperty("ordinaryWriteCompleted", client instanceof DatastoreClient fixture && fixture.ordinaryWriteCompleted());
            }
            result.addProperty("getZoneCount", transport == null ? 0 : transport.reads());
            result.addProperty("wireDataVerified", transport != null && transport.wireDataVerified());
            result.addProperty("nativeDataVerified", nativeDataVerified);
            result.addProperty("readVerified", transport != null && transport.readVerified());
            var progress = evidence.report();
            // Retain evidence of local completion even if later verification or cleanup fails.
            result.addProperty("callbackApplied", callbackWriter && progress.get("completed").getAsBoolean());
            result.addProperty("dataWrites", progress.get("delegateReturned").getAsBoolean() ? 1 : 0);
            result.add("writeEvidence", progress);
            return result;
        }

        private void write(JsonObject result) throws IOException {
            Files.writeString(report, result + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        }
    }

    /** Invoke the same fixed top-level script in the socket-free and hosted writer. */
    static void executeFixedScript(MapToolClient client, DatastoreWriteEvidence evidence) {
        require(EventQueue.isDispatchThread() && client == MapTool.getClient() && client.getPlayer().isGM()
                && NativeExecution.activeCallbackInitialization() == null);
        var parser = MapTool.getParser();
        require(parser.getContext() == null);
        NativeContext.switchMap(client.getCampaign().getZone(MAP_ID));
        evidence.arm();
        var presentation = new ArrayList<NativePresentation.Observation>();
        try (var scope = new NativePresentation.Scope(null, presentation, "synthetic datastore")) {
            // runMacroBlock resolves its name relative to an existing macro context. At the
            // top level the pinned parser requires an explicit context via parseLine instead.
            var context = new MapToolMacroContext("fixture datastore",
                    MacroLocationFactory.getInstance().createGmLocation("fixture datastore"), true);
            parser.parseLine(null, SCRIPT, context);
        } catch (Exception | LinkageError error) {
            throw evidence.fail("script-error", error);
        }
        require(presentation.isEmpty() && parser.getContext() == null
                && NativeExecution.activeCallbackInitialization() == null);
        evidence.scriptReturned();
    }

    /** Apply the original offline notification through the native local store and guarded sender. */
    static void executeCallbackTransfer(MapToolClient client, DatastoreWriteEvidence evidence, byte[] capturedFrame) throws Exception {
        require(EventQueue.isDispatchThread() && client == MapTool.getClient() && client.getPlayer().isGM()
                && client.getState() == MapToolClient.State.Connected && client.getConnection().isAlive()
                && NativeExecution.activeCallbackInitialization() == null && MapTool.getParser().getContext() == null);
        var update = DatastoreCallbackTransfer.message(capturedFrame).getUpdateDataMsg();
        var value = update.getValue();
        var nativeValue = new MTScriptDataConversion().parseMTScriptString(value.getName(), value.getJsonValue());
        evidence.arm();
        try {
            new DataStoreManager().getDefaultDataStore().setProperty(update.getType(), update.getNamespace(), nativeValue)
                    .get(5, TimeUnit.SECONDS);
        } catch (Exception | LinkageError failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            throw evidence.fail("callback-transfer-error", failure);
        }
        evidence.callbackTransferReturned();
    }

    /** Native commands are independently confined before entering ServerCommandClientImpl. */
    static final class DatastoreClient extends MapToolClient implements NativeRehearsalClient {
        private final ServerCommand commands;
        private final IsolatedDatastoreTransport transport;
        private final IsolatedOrdinaryWriter ordinary;
        private boolean ordinaryGranted;

        DatastoreClient(LocalPlayer player, IsolatedDatastoreTransport transport, boolean writer, DatastoreWriteEvidence evidence) {
            this(player, transport, writer, evidence, false);
        }

        DatastoreClient(LocalPlayer player, IsolatedDatastoreTransport transport, boolean writer, DatastoreWriteEvidence evidence,
                        boolean ordinaryWriter) {
            super(player, transport);
            require(!ordinaryWriter || writer);
            this.transport = transport;
            ordinary = ordinaryWriter ? new IsolatedOrdinaryWriter(evidence) : null;
            var nativeCommands = super.getServerCommand();
            commands = (ServerCommand) Proxy.newProxyInstance(ServerCommand.class.getClassLoader(), new Class<?>[]{ServerCommand.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("getZone") && args != null && args.length == 1
                                && MAP_ID.equals(args[0]) && EventQueue.isDispatchThread() && transport.clean()) {
                            nativeCommands.getZone(MAP_ID);
                            return null;
                        }
                        if (!writer || !method.getName().equals("updateData") || args == null || args.length != 3
                                || !(args[0] instanceof String type) || !(args[1] instanceof String namespace)
                                || !(args[2] instanceof GameDataValueDto value) || !transport.clean())
                            throw evidence.fail("command-rejected");
                        if (ordinary == null) evidence.acceptNotification(type, namespace, value);
                        else ordinary.acceptWrite(type, namespace, value);
                        try {
                            nativeCommands.updateData(type, namespace, value);
                            evidence.commandReturned();
                        } catch (RuntimeException | LinkageError error) {
                            throw evidence.fail("native-command-error", error);
                        }
                        return null;
                    });
        }

        @Override public ServerCommand getServerCommand() { return commands; }

        void requireOrdinaryContext(boolean granted) {
            require(ordinary != null && ordinaryGranted == granted && "client".equals(System.getProperty("isolated.mode"))
                    && transport.clean() && transport.wireDataVerified() && transport.wireAddOnsVerified()
                    && transport.readVerified() && transport.reads() == 1 && getState() == State.Connected
                    && getConnection().isAlive() && getPlayer().getName().equals(IsolatedFixtureTransport.WRITER)
                    && StageOne.campaignGeneration() == 1 && Window.getWindows().length == 0
                    && getCampaign().getId().toString().equals(VanillaFixture.CAMPAIGN_ID)
                    && NativeAddOns.isOnlyReference(IsolatedOrdinaryWriter.reference())
                    && getPlayerList().size() == 2 && getPlayerList().stream().collect(Collectors.toMap(Player::getName, Player::getRole))
                        .equals(Map.of(IsolatedFixtureTransport.HOST, Player.Role.GM, IsolatedFixtureTransport.WRITER, Player.Role.GM)));
        }

        void grantOrdinary() {
            requireOrdinaryContext(false);
            ordinaryGranted = true;
        }

        boolean ordinaryWriteCompleted() { return ordinary != null && ordinary.completed(); }

        @Override public NativeFixtureClient.Rehearsal rehearsal() { return ordinary; }
        @Override public void beforeWrite(String type, String namespace, String property) { ordinary.beforeWrite(type, namespace, property); }
        @Override public void afterWrite() { ordinary.afterWrite(); }
        @Override public void cancelPendingWrite() { ordinary.cancelPendingWrite(); }
    }

    static <T> T onEdt(Callable<T> operation) throws Exception {
        var result = new CompletableFuture<T>();
        EventQueue.invokeLater(() -> {
            if (result.isCancelled()) return;
            try { result.complete(operation.call()); }
            catch (Throwable failure) { result.completeExceptionally(failure); }
        });
        try { return result.get(8, TimeUnit.SECONDS); }
        finally { result.cancel(false); }
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("Synthetic datastore session rejected");
    }
}
