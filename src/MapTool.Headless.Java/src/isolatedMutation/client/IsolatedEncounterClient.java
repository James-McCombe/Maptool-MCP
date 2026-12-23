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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.rptools.clientserver.ConnectionFactory;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.RemoteServerConfig;
import net.rptools.maptool.client.script.javascript.JSMacro;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.proto.ZoneDto;

/** Supervised native adapter writer or separately launched, read-only fresh observer. */
public final class IsolatedEncounterClient {
    private static final int PROCESS_SECONDS = 720;
    private static volatile String stage = "arguments";
    private static volatile IsolatedEncounterTransport transport;

    private IsolatedEncounterClient() {}

    public static void main(String[] args) {
        run(args, false);
    }

    static void run(String[] args, boolean gameplay) {
        run(args, gameplay, false, false, false, false, false);
    }

    static void runChase(String[] args) {
        run(args, false, true, false, false, false, false);
    }

    static void runFrameworkPursuit(String[] args) {
        run(args, false, false, true, false, false, false);
    }

    static void runCombined(String[] args) {
        run(args, false, false, true, true, false, false);
    }

    static void runLinked(String[] args) {
        run(args, false, false, true, true, true, false);
    }

    static void runRestricted(String[] args) { run(args, false, false, true, true, true, true); }

    private static void run(String[] args, boolean gameplay, boolean chase, boolean framework, boolean combined, boolean linked, boolean restricted) {
        int port;
        boolean writer;
        Report report;
        try {
            IsolatedNetworkGuard.requireMode("client");
            require(GraphicsEnvironment.isHeadless() && Boolean.getBoolean("maptool.stageOne"));
            Path root = Path.of(System.getProperty("isolated.root")).toRealPath();
            Path data = Path.of(System.getProperty("MAPTOOL_DATADIR")).toRealPath();
            require(data.startsWith(root) && !root.equals(data));
            require(args.length == 2 && (args[1].equals("writer") || args[1].equals("observer")));
            writer = args[1].equals("writer");
            Path destination = Path.of(args[0]).toAbsolutePath().normalize();
            require(destination.getParent().equals(root) && args[0].equals(destination.toString())
                    && destination.getFileName().toString().endsWith(".jsonl") && !Files.exists(destination));
            String portText = System.getProperty("isolated.port");
            require(portText != null && portText.matches("[1-9][0-9]{0,4}"));
            port = Integer.parseInt(portText);
            require(port <= 65535);
            report = new Report(destination, writer);
        } catch (Exception | LinkageError failure) {
            System.exit(1);
            return;
        }

        // Writer stdout is reserved for the actual NativeAdapter protocol. Suppress native
        // diagnostics that could contain the synthetic password or campaign payloads.
        var protocolOut = System.out;
        System.setErr(new PrintStream(OutputStream.nullOutputStream()));
        System.setOut(System.err);
        Thread.ofVirtual().start(() -> {
            try { TimeUnit.SECONDS.sleep(PROCESS_SECONDS); }
            catch (InterruptedException stopped) { return; }
            report.failure("timeout", null);
            Runtime.getRuntime().halt(2);
        });

        int exit = 1;
        try {
            stage = "credentials";
            String username = writer ? IsolatedEncounterTransport.WRITER : IsolatedEncounterTransport.OBSERVER;
            if (writer) {
                // Only the isolated supervisor supplies this distinct synthetic child secret.
                var player = player(username, System.getenv("MAPTOOL_ISOLATED_WRITER_SECRET"));
                createTransport(username, port, report, gameplay, chase, framework, combined, linked, restricted);
                System.setOut(protocolOut); // NativeAdapter.launch takes ownership of this stream.
                runWriter(port, player, report, gameplay, framework);
            } else {
                try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                    var player = player(username, input.readLine());
                    createTransport(username, port, report, gameplay, chase, framework, combined, linked, restricted);
                    runObserver(new MapToolClient(player, transport), report, input, combined);
                }
            }
            exit = 0;
        } catch (Throwable failure) {
            report.failure(transport != null && transport.failureCategory() != null
                    ? transport.failureCategory() : "rejected",
                    transport != null && transport.failureCause() != null ? transport.failureCause() : failure);
        }
        System.exit(exit);
    }

    private static LocalPlayer player(String username, String password) throws Exception {
        require(password != null && !password.isBlank() && password.length() <= 256);
        return new LocalPlayer(username, password);
    }

    private static void createTransport(String username, int port, Report report, boolean gameplay,
                                        boolean chase, boolean framework, boolean combined, boolean linked, boolean restricted) throws Exception {
        var connection = ConnectionFactory.getInstance().createConnection(username,
                new RemoteServerConfig.Socket("127.0.0.1", port));
        transport = framework ? new IsolatedFrameworkPursuitTransport(connection, username, report, combined, linked, restricted)
                : gameplay ? new IsolatedGameplayTransport(connection, username, report)
                : chase ? new IsolatedChaseTransport(connection, username, report)
                : new IsolatedEncounterTransport(connection, username, report);
    }

    private static void runWriter(int port, LocalPlayer player, Report report, boolean gameplay,
                                  boolean framework) throws Exception {
        System.setProperty("maptool.mcpObserver", "true");
        var config = new Configuration("127.0.0.1", port, IsolatedEncounterTransport.WRITER, 45, 30,
                gameplay || framework ? null : VanillaFixture.CAMPAIGN_ID + ":" + VanillaFixture.MAP_ID);
        stage = "adapter";
        int exit;
        try {
            exit = framework ? IsolatedFrameworkPursuitIpc.launch(config, player, transport)
                    : gameplay ? IsolatedGameplayIpc.launch(config, player, transport)
                    : NativeAdapter.launch(config, player, transport);
        } finally {
            // NativeAdapter performs the real session cleanup. Independently wait for its
            // socket reader to exit before publishing successful disconnection evidence.
            transport.finishClose();
        }
        stage = "client-cleanup";
        var client = MapTool.getClient();
        require(exit == 0 && transport.complete() && client != null
                && client.getState() == MapToolClient.State.Closed && !client.getConnection().isAlive());
        stage = "closed";
        report.state("stopped", transport.linked() ? transport.linkedGroup().get(VanillaFixture.MAP_ID)
                : transport.finalZone(), transport.operationCount());
    }

    private static void runObserver(MapToolClient client, Report report, BufferedReader input, boolean combined) throws Exception {
        boolean cleanStop = false;
        boolean initialized = false;
        ZoneDto settled = null;
        GUID mapId = GUID.valueOf(VanillaFixture.MAP_ID);
        try {
            stage = "passive-runtime";
            MapTool.initializeStageOne(client);
            initialized = true;
            stage = "connection";
            client.start(); // Only the guarded Connection.open can arm the loopback grant.

            stage = "initial-campaign";
            awaitReady(client);
            var imported = transport.initialCampaign();
            require(imported != null && imported.getId().equals(VanillaFixture.CAMPAIGN_ID));
            var expected = transport.finalZone();
            // Check late-join wire data and the native model before an authoritative read
            // could replace the model and hide an import defect.
            assertObserverCampaign(imported, expected);
            onEdt(() -> {
                assertObserverCampaign(client.getCampaign().toDto(), expected);
                require(client.getCampaign().getZone(mapId) != null);
                requireReady(client);
                return null;
            });
            if (combined) verifyCombinedObserver();

            stage = "initial-authoritative-read";
            if (transport.linked()) {
                for (String id : transport.linkedReadOrder()) {
                    var snapshot = onEdt(() -> NativeMutationRefresh.request(client, GUID.valueOf(id), 5_000,
                            () -> observerHealthy(client))).get(8, TimeUnit.SECONDS);
                    require(snapshot.activityCursorReset());
                    VanillaFixture.assertZone(LinkedFixture.zone(transport.linkedFinal(), id), snapshot.zone());
                    if (id.equals(VanillaFixture.MAP_ID)) settled = snapshot.zone();
                }
                require(settled != null);
            } else {
                var snapshot = onEdt(() -> NativeMutationRefresh.request(client, mapId, 5_000,
                        () -> observerHealthy(client))).get(8, TimeUnit.SECONDS);
                require(snapshot.activityCursorReset());
                VanillaFixture.assertCampaign(imported.toBuilder().setZones(0, snapshot.zone()).build(), expected);
                settled = snapshot.zone();
            }
            onEdt(() -> {
                requireReady(client);
                assertObserverCampaign(client.getCampaign().toDto(), expected);
                return null;
            });
            if (combined) verifyCombinedObserver();
            report.state("ready", settled, transport.operationCount());

            stage = "await-stop";
            awaitStop(input, client);
            stage = "final-cache-comparison";
            onEdt(() -> {
                requireReady(client);
                assertObserverCampaign(client.getCampaign().toDto(), expected);
                return null;
            });
            if (combined) verifyCombinedObserver();
            cleanStop = true;
        } finally {
            if (cleanStop) stage = "client-cleanup";
            try {
                StageOne.stopping.countDown();
                if (initialized) onEdt(() -> {
                    NativePathPreview.close();
                    return null;
                });
            } finally {
                try { client.close(); }
                finally { transport.finishClose(); }
                if (initialized) {
                    onEdt(() -> {
                        NativeLibraryAssets.close();
                        NativeGameData.clear();
                        return null;
                    });
                    NativeLibraryAssets.awaitVerificationCleanup();
                }
            }
        }
        require(cleanStop && transport.complete() && client.getState() == MapToolClient.State.Closed
                && !client.getConnection().isAlive());
        stage = "closed";
        report.state("stopped", settled, transport.operationCount());
    }

    private static void assertObserverCampaign(net.rptools.maptool.server.proto.CampaignDto actual, ZoneDto expected) {
        if (transport.linked()) LinkedFixture.assertCampaign(transport.linkedFinal(), actual);
        else VanillaFixture.assertCampaign(actual, expected);
    }

    private static void verifyCombinedObserver() throws Exception {
        var wire = (IsolatedFrameworkPursuitTransport) transport;
        require(wire.combined() && wire.wireDataVerified() && wire.wireAddOnsVerified()
                && wire.dataWrites() == 0 && wire.wireWrites() == 0 && wire.dataUntouched());
        var data = new DataStoreManager().toDto().get(5, TimeUnit.SECONDS);
        if (wire.linked()) wire.recordDataSnapshot(data, wire.expectedDataWrites());
        else DatastoreFixture.assertData(data, true);
        onEdt(() -> {
            var reference = IsolatedOrdinaryWriter.reference(wire.advertisement());
            require(NativeAddOns.isOnlyReference(reference)
                    && !new LibraryManager().addOnLibraryExists(reference.namespace())
                    && !JSMacro.isFunctionDefined("js." + (wire.function())));
            return null;
        });
    }

    private static boolean observerHealthy(MapToolClient client) {
        return EventQueue.isDispatchThread() && transport.clean() && StageOne.stopping.getCount() != 0
                && client == MapTool.getClient() && StageOne.passiveRuntimeReady()
                && client.getState() == MapToolClient.State.Connected && client.getConnection().isAlive()
                && client.getPlayer().isGM() && rosterMatches(client) && Window.getWindows().length == 0
                && StageOne.campaignGeneration() == 1 && NativeEvents.mutationPolicyAvailable()
                && client.getCampaign() != null && client.getCampaign().getId().toString().equals(VanillaFixture.CAMPAIGN_ID)
                && "ready".equals(NativeGameData.status());
    }

    private static void awaitReady(MapToolClient client) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        require(StageOne.campaignReady.await(45, TimeUnit.SECONDS));
        while (!onEdt(() -> observerHealthy(client))) {
            require(transport.clean() && StageOne.stopping.getCount() != 0 && System.nanoTime() < deadline);
            Thread.sleep(25);
        }
    }

    private static boolean rosterMatches(MapToolClient client) {
        var actual = client.getPlayerList();
        return actual.size() == 2 && actual.stream().collect(Collectors.toMap(Player::getName, Player::getRole))
                .equals(Map.of(IsolatedEncounterTransport.HOST, Player.Role.GM, client.getPlayer().getName(), Player.Role.GM));
    }

    private static void requireReady(MapToolClient client) { require(observerHealthy(client)); }

    private static void awaitStop(BufferedReader input, MapToolClient client) throws Exception {
        var control = new CompletableFuture<String>();
        Thread.ofVirtual().start(() -> {
            try { control.complete(input.readLine()); }
            catch (Exception failure) { control.completeExceptionally(failure); }
        });
        while (!control.isDone()) {
            onEdt(() -> { requireReady(client); return null; });
            Thread.sleep(50);
        }
        require("stop".equals(control.get()));
    }

    private static <T> T onEdt(Callable<T> operation) throws Exception {
        var result = new CompletableFuture<T>();
        EventQueue.invokeLater(() -> {
            if (result.isCancelled()) return;
            try { result.complete(operation.call()); }
            catch (Throwable failure) { result.completeExceptionally(failure); }
        });
        try { return result.get(5, TimeUnit.SECONDS); }
        finally { result.cancel(false); }
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("Encounter fixture validation failed");
    }

    static final class Report {
        private final Path path;
        private final boolean writer;
        private volatile IsolatedEncounterTransport transport;
        private boolean failed;
        private boolean registered;
        private int callbackCalls;

        Report(Path path, boolean writer) throws IOException {
            this.path = path;
            this.writer = writer;
            Files.createFile(path);
        }

        void bind(IsolatedEncounterTransport transport) {
            require(this.transport == null);
            this.transport = transport;
        }

        synchronized void state(String type, ZoneDto zone, int step) throws IOException {
            state(type, zone, step, transport.linked() ? transport.linkedReadDigests() : Map.of());
        }

        synchronized void state(String type, ZoneDto zone, int step, Map<String, String> mapDigests) throws IOException {
            require(!failed);
            if (type.equals("verified") && transport instanceof IsolatedFrameworkPursuitTransport wire && wire.combined()) {
                require(registered && MapTool.getClient() instanceof IsolatedFrameworkPursuitIpc);
                callbackCalls = ((IsolatedFrameworkPursuitIpc) MapTool.getClient()).combinedCalls();
            }
            var result = status(type);
            result.addProperty("step", step);
            result.addProperty("zoneSha256", VanillaFixture.zoneSha256(zone));
            if (transport.linked()) {
                require(mapDigests.keySet().equals(java.util.Set.copyOf(LinkedFixture.MAP_IDS))
                        && mapDigests.get(VanillaFixture.MAP_ID).equals(VanillaFixture.zoneSha256(zone)));
                var digests = new JsonObject();
                mapDigests.forEach(digests::addProperty);
                result.add("mapSha256", digests);
            }
            if (type.equals("ready")) {
                result.addProperty("role", "GM");
                result.addProperty("campaignId", VanillaFixture.CAMPAIGN_ID);
            }
            if (type.equals("stopped")) result.addProperty("clientClosed", true);
            write(result);
        }

        synchronized void milestone(String type, ZoneDto zone, int calls) throws IOException {
            require(!failed && writer);
            registered = type.equals("initialized") || type.equals("registered");
            callbackCalls = calls;
            state(type, zone, 0);
        }

        synchronized void failure(String category, Throwable cause) {
            if (failed) return;
            failed = true;
            var result = status("failure");
            result.addProperty("stage", stage);
            result.addProperty("category", category);
            boolean uncertain = transport != null && transport.wireWrites() > transport.verified();
            if (transport instanceof IsolatedFrameworkPursuitTransport wire && wire.combined()) {
                uncertain |= wire.dataWrites() > 0 && (!wire.dataComplete() || wire.dataArmed());
            }
            result.addProperty("uncertain", uncertain);
            if (cause != null) {
                // Do not emit exception messages, arbitrary stack frames or native payloads.
                for (int depth = 0; depth < 8 && cause.getCause() != null && cause.getCause() != cause; depth++)
                    cause = cause.getCause();
                result.addProperty("exceptionType", cause.getClass().getName());
                for (var frame : cause.getStackTrace()) {
                    if (frame.getClassName().startsWith("net.rptools.maptool.") && frame.getLineNumber() > 0
                            && !frame.getMethodName().equals("require")) {
                        result.addProperty("frame", frame.getClassName() + "." + frame.getMethodName()
                                + ":" + frame.getLineNumber());
                        break;
                    }
                }
            }
            try { write(result); }
            catch (IOException ignored) { /* Supervisor also detects failed child exit. */ }
        }

        private JsonObject status(String type) {
            var result = new JsonObject();
            result.addProperty("type", type);
            result.addProperty("username", writer ? IsolatedEncounterTransport.WRITER : IsolatedEncounterTransport.OBSERVER);
            result.addProperty("initiativeWrites", transport == null ? 0 : transport.initiativeWrites());
            result.addProperty("movementWrites", transport == null ? 0 : transport.movementWrites());
            if (transport instanceof IsolatedFrameworkPursuitTransport)
                result.addProperty("deltaWrites", transport.deltaWrites());
            if (transport != null && transport.restricted()) {
                result.addProperty("fogWrites", transport.fogWrites());
                result.addProperty("chatWrites", transport.chatWrites());
            }
            result.addProperty("wireWrites", transport == null ? 0 : transport.wireWrites());
            result.addProperty("getZoneCount", transport == null ? 0 : transport.reads());
            if (transport instanceof IsolatedFrameworkPursuitTransport wire && wire.combined()) {
                result.addProperty("wireWrites", wire.wireWrites() + wire.dataWrites());
                result.addProperty("dataWrites", wire.dataWrites());
                result.addProperty("wireDataVerified", wire.wireDataVerified());
                result.addProperty("wireAddOnsVerified", wire.wireAddOnsVerified());
                result.addProperty("registered", registered);
                result.addProperty("callbackCalls", callbackCalls);
                boolean changed = writer ? wire.dataComplete() : wire.wireDataVerified();
                result.addProperty("dataChanged", changed);
                result.addProperty("dataSha256", wire.linked() ? wire.dataSnapshotDigest() : DatastoreFixture.digest(changed));
                result.add("dataEvidence", wire.dataReport());
                if (wire.linked()) {
                    result.addProperty("verifiedFrames", wire.verified());
                    // This digest belongs to the most recent exact native read.
                    // An incomplete startup can already have changed local data.
                    result.addProperty("dataSnapshotVerifiedWrites", wire.dataSnapshotVerifiedWrites());
                    result.addProperty("dataConfirmed", wire.dataConfirmed());
                }
            }
            return result;
        }

        private void write(JsonObject result) throws IOException {
            Files.writeString(path, result + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        }
    }
}
