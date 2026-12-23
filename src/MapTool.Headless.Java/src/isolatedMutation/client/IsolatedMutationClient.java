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
import java.util.stream.Collectors;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.rptools.clientserver.ConnectionFactory;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.RemoteServerConfig;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.proto.InitiativeListDto;
import net.rptools.maptool.server.proto.TokenDto;
import net.rptools.maptool.server.proto.ZoneDto;

/** Supervised single-use writer or independently launched passive observer for MVP 2E. */
public final class IsolatedMutationClient {
    private static volatile String stage = "arguments";
    private static volatile IsolatedMutationTransport transport;
    private static volatile NativeMutation.Result latestResult;
    private static volatile boolean possibleDispatch;
    private static final int PROCESS_SECONDS = 180;

    private IsolatedMutationClient() {}

    public static void main(String[] args) {
        Report report;
        int port;
        boolean writer;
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
        // Runtime diagnostics can include authentication and campaign payloads. Emit only
        // the bounded, synthetic evidence from this report channel.
        System.setOut(new PrintStream(OutputStream.nullOutputStream()));
        System.setErr(new PrintStream(OutputStream.nullOutputStream()));
        Thread.ofVirtual().start(() -> {
            try { TimeUnit.SECONDS.sleep(PROCESS_SECONDS); }
            catch (InterruptedException stopped) { return; }
            report.failure("timeout", null);
            Runtime.getRuntime().halt(2);
        });

        int exit = 1;
        try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            stage = "credentials";
            String password = input.readLine();
            require(password != null && !password.isBlank() && password.length() <= 256);
            String username = writer ? IsolatedMutationTransport.WRITER : IsolatedMutationTransport.OBSERVER;
            var player = new LocalPlayer(username, password);
            password = null;
            var connection = ConnectionFactory.getInstance().createConnection(username,
                    new RemoteServerConfig.Socket("127.0.0.1", port));
            transport = new IsolatedMutationTransport(connection, username);
            var client = new MapToolClient(player, transport);
            run(client, report, input, writer);
            exit = 0;
        } catch (Throwable failure) {
            report.failure(transport != null && transport.failureCategory() != null
                    ? transport.failureCategory() : "rejected",
                    transport != null && transport.failureCause() != null ? transport.failureCause() : failure);
        }
        System.exit(exit);
    }

    private static void run(MapToolClient client, Report report, BufferedReader input, boolean writer) throws Exception {
        boolean cleanStop = false;
        boolean initialized = false;
        ZoneDto settled = null;
        GUID mapId = GUID.valueOf(VanillaFixture.MAP_ID);
        GUID tokenId = GUID.valueOf(VanillaFixture.SECOND_ID);
        try {
            stage = "passive-runtime";
            MapTool.initializeStageOne(client);
            initialized = true;
            stage = "connection";
            IsolatedNetworkGuard.allowClientConnection();
            try { client.start(); }
            finally { IsolatedNetworkGuard.closeClientAccess(); }

            stage = "initial-campaign";
            awaitReady(client);
            var imported = transport.initialCampaign();
            require(imported != null && imported.getId().equals(VanillaFixture.CAMPAIGN_ID));
            var importedZone = imported.getZones(0);
            var baseline = VanillaFixture.baselineFor(importedZone);
            var expectedNext = VanillaFixture.expectedNext(baseline);
            var expectedMoved = VanillaFixture.expectedMoved(baseline);
            var initialExpected = writer ? baseline : expectedMoved;
            // Crucial for a fresh observer: verify its *initial* wire campaign and reconstructed
            // model before requesting a map replacement, which could conceal join-time loss.
            VanillaFixture.assertCampaign(imported, initialExpected);
            onEdt(() -> {
                VanillaFixture.assertCampaign(client.getCampaign().toDto(), initialExpected);
                var zone = client.getCampaign().getZone(mapId);
                require(zone != null);
                NativeAdapter.selection.switchTo(zone);
                setReady(true);
                requireReady(client);
                require(NativeAdapter.pathPreviewAvailable(client));
                return null;
            });

            stage = "initial-authoritative-read";
            settled = readAndVerify(client, mapId, initialExpected);
            report.state("ready", settled);
            if (writer) {
                var coordinator = onEdt(() -> NativeMutation.forClient(client));
                stage = "await-next";
                awaitControl(input, client, "NEXT");
                stage = "next-proposal";
                var nextEnvelope = VanillaFixture.nextEnvelope(baseline);
                var next = onEdt(() -> coordinator.prepare(mapId, NativeInitiativeAdvance.operation(mapId, true,
                        message -> dispatch(nextEnvelope, message)))).get(15, TimeUnit.SECONDS);
                require(next.operation().equals("advance_initiative") && next.target().equals(VanillaFixture.MAP_ID)
                        && InitiativeListDto.parseFrom(next.expected()).equals(baseline.getInitiative())
                        && InitiativeListDto.parseFrom(next.proposed()).equals(expectedNext.getInitiative()));
                stage = "next-approval-verification";
                verifyResult(onEdt(() -> coordinator.approve(new NativeMutation.Approval(next, true))), next);
                require(transport.initiativeWrites() == 1 && transport.movementWrites() == 0);
                settled = readAndVerify(client, mapId, expectedNext);
                possibleDispatch = false;
                report.state("nextVerified", settled);

                stage = "await-move";
                awaitControl(input, client, "MOVE");
                latestResult = null;
                stage = "move-proposal";
                var moveEnvelope = VanillaFixture.moveEnvelope(baseline);
                var move = onEdt(() -> coordinator.prepare(mapId, NativeTokenMovement.operation(client, mapId,
                        tokenId, VanillaFixture.DEST_X, VanillaFixture.DEST_Y, true,
                        message -> dispatch(moveEnvelope, message)))).get(20, TimeUnit.SECONDS);
                require(move.operation().equals("move_token") && move.target().equals(VanillaFixture.SECOND_ID)
                        && TokenDto.parseFrom(move.expected()).equals(VanillaFixture.token(expectedNext, VanillaFixture.SECOND_ID))
                        && TokenDto.parseFrom(move.proposed()).equals(VanillaFixture.token(expectedMoved, VanillaFixture.SECOND_ID)));
                stage = "move-approval-verification";
                verifyResult(onEdt(() -> coordinator.approve(new NativeMutation.Approval(move, true))), move);
                require(transport.initiativeWrites() == 1 && transport.movementWrites() == 1);
                settled = readAndVerify(client, mapId, expectedMoved);
                possibleDispatch = false;
                report.state("moveVerified", settled);
                onEdt(() -> { coordinator.close(); return null; });
            }
            stage = "await-stop";
            awaitControl(input, client, "stop");
            stage = "final-cache-comparison";
            var expectedFinal = settled;
            onEdt(() -> {
                requireReady(client);
                VanillaFixture.assertCampaign(client.getCampaign().toDto(), expectedFinal);
                return null;
            });
            cleanStop = true;
        } finally {
            if (cleanStop) stage = "client-cleanup";
            try {
                if (initialized) onEdt(() -> {
                    setReady(false);
                    StageOne.stopping.countDown();
                    NativePathPreview.close();
                    return null;
                });
            } finally {
                transport.beginClose();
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
        require(cleanStop && transport.clean() && client.getState() == MapToolClient.State.Closed
                && !client.getConnection().isAlive() && !transport.isAlive());
        stage = "closed";
        report.state("stopped", settled);
    }

    private static void dispatch(net.rptools.maptool.server.proto.Message expected,
                                 net.rptools.maptool.server.proto.Message proposed) {
        possibleDispatch = true;
        transport.dispatch(expected, proposed);
    }

    private static void verifyResult(CompletableFuture<NativeMutation.Result> pending,
                                     NativeMutation.Proposal proposal) throws Exception {
        latestResult = pending.get(25, TimeUnit.SECONDS);
        require(latestResult.outcome() == NativeMutation.Outcome.VERIFIED
                && latestResult.reason() == NativeMutation.Reason.VERIFIED
                && proposal.equals(latestResult.proposal()) && latestResult.activityCursorReset());
    }

    private static ZoneDto readAndVerify(MapToolClient client, GUID mapId, ZoneDto expected) throws Exception {
        var snapshot = onEdt(() -> {
            requireReady(client);
            return NativeMutationRefresh.request(client, mapId, 5_000);
        }).get(8, TimeUnit.SECONDS);
        require(snapshot.activityCursorReset());
        VanillaFixture.assertZone(expected, snapshot.zone());
        onEdt(() -> {
            requireReady(client);
            VanillaFixture.assertCampaign(client.getCampaign().toDto(), expected);
            return null;
        });
        return snapshot.zone();
    }

    private static void awaitReady(MapToolClient client) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        require(StageOne.campaignReady.await(45, TimeUnit.SECONDS));
        while (true) {
            if (onEdt(() -> {
                require(transport.clean() && StageOne.stopping.getCount() != 0);
                return client.getState() == MapToolClient.State.Connected && rosterMatches(client)
                        && "ready".equals(NativeGameData.status()) && NativeEvents.mutationPolicyAvailable()
                        && StageOne.campaignGeneration() == 1;
            })) break;
            require(System.nanoTime() < deadline);
            Thread.sleep(25);
        }
        onEdt(() -> { requireReady(client); return null; });
    }

    private static boolean rosterMatches(MapToolClient client) {
        var actual = client.getPlayerList();
        return actual.size() == 2 && actual.stream().collect(Collectors.toMap(Player::getName, Player::getRole))
                .equals(Map.of(IsolatedMutationTransport.HOST, Player.Role.GM, client.getPlayer().getName(), Player.Role.GM));
    }

    private static void requireReady(MapToolClient client) {
        require(EventQueue.isDispatchThread() && transport.clean() && StageOne.stopping.getCount() != 0
                && client == MapTool.getClient() && StageOne.passiveRuntimeReady()
                && client.getState() == MapToolClient.State.Connected && client.getConnection().isAlive()
                && client.getPlayer().isGM() && rosterMatches(client) && Window.getWindows().length == 0
                && StageOne.campaignGeneration() == 1 && NativeEvents.mutationPolicyAvailable()
                && client.getCampaign().getId().toString().equals(VanillaFixture.CAMPAIGN_ID)
                && "ready".equals(NativeGameData.status()));
    }

    private static void awaitControl(BufferedReader input, MapToolClient client, String expected) throws Exception {
        var control = new CompletableFuture<String>();
        Thread.ofVirtual().start(() -> {
            try { control.complete(input.readLine()); }
            catch (Exception failure) { control.completeExceptionally(failure); }
        });
        while (!control.isDone()) {
            onEdt(() -> { requireReady(client); return null; });
            Thread.sleep(50);
        }
        require(expected.equals(control.get()));
        onEdt(() -> { requireReady(client); return null; });
    }

    private static void setReady(boolean ready) throws ReflectiveOperationException {
        // The normal NativeAdapter main owns its process/IPC. Mark test-only lifecycle readiness
        // exactly as the existing socket-free NativeMovementSessionTests do.
        var field = NativeAdapter.class.getDeclaredField("ready");
        field.setAccessible(true);
        field.setBoolean(null, ready);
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
        if (!condition) throw new IllegalStateException("Fixture validation failed");
    }

    private static final class Report {
        final Path path;
        final boolean writer;
        boolean failed;

        Report(Path path, boolean writer) throws Exception {
            this.path = path;
            this.writer = writer;
            Files.createFile(path);
        }

        synchronized void state(String type, ZoneDto zone) throws Exception {
            require(!failed);
            var result = status(type);
            result.addProperty("zoneSha256", VanillaFixture.zoneSha256(zone));
            if (type.equals("ready")) {
                result.addProperty("role", "GM");
                result.addProperty("campaignId", VanillaFixture.CAMPAIGN_ID);
            }
            if (type.equals("nextVerified") || type.equals("moveVerified")) {
                result.addProperty("activityCursorReset", latestResult.activityCursorReset());
                result.addProperty("outcome", latestResult.outcome().name());
            }
            if (type.equals("stopped")) result.addProperty("clientClosed", true);
            write(result);
        }

        synchronized void failure(String category, Throwable cause) {
            if (failed) return;
            failed = true;
            var result = status("failure");
            result.addProperty("stage", stage);
            result.addProperty("category", category);
            result.addProperty("uncertain", possibleDispatch);
            if (latestResult != null) {
                result.addProperty("lastOutcome", latestResult.outcome().name());
                result.addProperty("lastReason", latestResult.reason().name());
            }
            if (cause != null) {
                // Only Java type and pinned source location leave the child. Never emit
                // exception messages, arbitrary frames or stack traces.
                for (int depth = 0; depth < 8 && cause.getCause() != null && cause.getCause() != cause; depth++)
                    cause = cause.getCause();
                result.addProperty("exceptionType", cause.getClass().getName());
                for (var frame : cause.getStackTrace()) {
                    if (frame.getClassName().startsWith("net.rptools.maptool.")
                            && frame.getLineNumber() > 0 && !frame.getMethodName().equals("require")) {
                        result.addProperty("frame", frame.getClassName() + "." + frame.getMethodName()
                                + ":" + frame.getLineNumber());
                        break;
                    }
                }
            }
            try { write(result); }
            catch (Exception ignored) { /* Supervisor also detects failed child exit. */ }
        }

        private JsonObject status(String type) {
            var result = new JsonObject();
            result.addProperty("type", type);
            result.addProperty("username", writer ? IsolatedMutationTransport.WRITER : IsolatedMutationTransport.OBSERVER);
            int next = transport == null ? 0 : transport.initiativeWrites();
            int move = transport == null ? 0 : transport.movementWrites();
            result.addProperty("initiativeWrites", next);
            result.addProperty("movementWrites", move);
            result.addProperty("wireWrites", next + move);
            return result;
        }

        private void write(JsonObject result) throws Exception {
            Files.writeString(path, result + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        }
    }
}
