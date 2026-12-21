// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.awt.Window;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.functions.UserDefinedMacroFunctions;
import net.rptools.maptool.client.script.javascript.JSMacro;
import net.rptools.maptool.model.library.LibraryManager;

/** One bounded connected synthetic observer or ordinary registration session per JVM. */
final class NativeConnectedSession {
    private NativeConnectedSession() {}

    static String run(NativeConnectedFixtureClient client, String campaignId, String expectedFingerprint,
                      Runnable afterStart) throws Exception {
        require(!EventQueue.isDispatchThread(), "Connected probe must run off the EDT");
        require(campaignId != null && !campaignId.isBlank(), "Approved campaign ID required");
        String username = client.getPlayer().getName();
        boolean runner = NativeConnectedFixtureClient.RUNNER.equals(username);
        require(runner || NativeConnectedFixtureClient.OBSERVER.equals(username), "Unexpected fixture identity");
        if (runner) require(expectedFingerprint != null, "Prior observer fingerprint required");
        require(expectedFingerprint == null || expectedFingerprint.matches("[0-9a-f]{64}"),
                "Invalid approved snapshot fingerprint");

        String fingerprint;
        boolean initialized = false;
        boolean completed = false;
        try {
            MapTool.initializeStageOne(client);
            initialized = true;
            client.start();
            afterStart.run();
            awaitReady(client, campaignId);

            var baseline = capture(client, campaignId);
            baseline.requireOrdinaryData();
            if (expectedFingerprint != null) baseline.requireBaseline(campaignId, expectedFingerprint);
            if (runner) {
                fingerprint = runProbe(client, campaignId, baseline.fingerprint());
            } else {
                fingerprint = baseline.fingerprint();
            }
            onEdt(() -> {
                requireReady(client, campaignId);
                requireRegistrationOutcome(client, runner);
                return null;
            });
            completed = true;
        } finally {
            // Close intake and drain already queued native messages before declaring
            // success. Stopping first would discard pending native event work.
            if (!completed) StageOne.stopping.countDown();
            try {
                client.close();
                require(client.getState() == MapToolClient.State.Closed && !client.getConnection().isAlive()
                                && !client.guardedConnection().isAlive(),
                        "Connected fixture failed to disconnect cleanly");
                if (completed) onEdt(() -> {
                    require(client.clean() && StageOne.failure.get() == null
                                    && StageOne.stopping.getCount() != 0,
                            "Connected fixture failed before clean disconnect");
                    requireRegistrationOutcome(client, runner);
                    return null;
                });
            } finally {
                StageOne.stopping.countDown();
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
        require(client.clean() && StageOne.failure.get() == null, "Connected fixture failed during cleanup");
        return fingerprint;
    }

    private static void requireRegistrationOutcome(NativeConnectedFixtureClient client, boolean runner) {
        require(client.assetRequested() == runner, "Unexpected probe asset request outcome");
        var aliases = UserDefinedMacroFunctions.getInstance();
        require(new LibraryManager().addOnLibraryExists(NativeProbeLibrary.NAMESPACE) == runner
                        && JSMacro.isFunctionDefined("js.fixture.sixbprobe") == runner
                        && aliases.isFunctionDefined("fixture.sixbalias") == runner,
                "Unexpected native registration outcome");
        if (runner) require(("target@lib:" + NativeProbeLibrary.NAMESPACE)
                        .equals(aliases.getFunctionLocation("fixture.sixbalias")),
                "Expected native MTScript alias location missing");
    }

    private static void awaitReady(NativeConnectedFixtureClient client, String campaignId) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        require(StageOne.campaignReady.await(10, TimeUnit.SECONDS), "Initial campaign receipt timed out");
        while (true) {
            if (onEdt(() -> {
                require(client.clean() && StageOne.failure.get() == null && StageOne.stopping.getCount() != 0,
                        "Connected fixture failed during startup");
                require(client.getState() == MapToolClient.State.Connected && client.getConnection().isAlive(),
                        "Connected fixture did not establish its native session");
                require(StageOne.campaignGeneration() == 1 && campaignId.equals(client.getCampaign().getId().toString()),
                        "Unexpected synthetic campaign identity");
                // Native handshake queues its add-on advertisement before initial campaign receipt.
                require(NativeAddOns.isOnlyReference(NativeProbeLibrary.reference()), "Unexpected synthetic add-on identity");
                // Roster and campaign readiness messages can arrive on separate native frames.
                return client.rosterMatches() && "ready".equals(NativeGameData.status())
                        && NativeAdapter.selection.hasCurrentMap(client);
            })) break;
            require(System.nanoTime() < deadline, "Synthetic campaign, roster or datastore readiness timed out");
            Thread.sleep(20);
        }
        onEdt(() -> { requireReady(client, campaignId); return null; });
    }

    private static void requireReady(NativeConnectedFixtureClient client, String campaignId) {
        require(MapTool.getClient() == client && StageOne.passiveRuntimeReady()
                        && StageOne.failure.get() == null && StageOne.stopping.getCount() != 0
                        && client.getState() == MapToolClient.State.Connected && client.getConnection().isAlive()
                        && client.clean() && client.rosterMatches() && client.getPlayer().isGM()
                        && client.getPlayerList().stream().anyMatch(player ->
                                player.getName().equals(client.getPlayer().getName()) && player.isGM())
                        && StageOne.campaignGeneration() == 1 && campaignId.equals(client.getCampaign().getId().toString())
                        && !NativeEvents.synchronizing() && "ready".equals(NativeGameData.status())
                        && NativeAdapter.selection.hasCurrentMap(client)
                        && NativeAddOns.isOnlyReference(NativeProbeLibrary.reference())
                        && Window.getWindows().length == 0,
                "Connected synthetic fixture is no longer ready");
    }

    private static NativeServerSnapshot capture(NativeConnectedFixtureClient client, String campaignId) throws Exception {
        onEdt(() -> { requireReady(client, campaignId); return null; });
        var snapshot = NativeServerSnapshot.capture(client);
        require(campaignId.equals(snapshot.campaignId()), "Snapshot campaign identity mismatch");
        onEdt(() -> { requireReady(client, campaignId); return null; });
        return snapshot;
    }

    private static String runProbe(NativeConnectedFixtureClient client, String campaignId, String fingerprint)
            throws Exception {
        var parameters = NativeProbeLibrary.parameters();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        while (true) {
            var status = onEdt(() -> {
                requireReady(client, campaignId);
                return (Map<?, ?>) NativeLibraryAssets.request(parameters, client.getServerCommand()::getAsset);
            });
            if ("ready".equals(status.get("state"))) break;
            require("requested".equals(status.get("state")) || "receiving".equals(status.get("state"))
                            || "verifying".equals(status.get("state")), "Approved probe asset transfer failed");
            require(System.nanoTime() < deadline, "Approved probe asset transfer timed out");
            Thread.sleep(20);
        }

        var before = capture(client, campaignId);
        before.requireOrdinaryData();
        before.requireBaseline(campaignId, fingerprint);
        var authorization = onEdt(() -> {
            requireReady(client, campaignId);
            require(client.assetRequested(), "Approved asset request was not sent");
            require(!new LibraryManager().addOnLibraryExists(NativeProbeLibrary.NAMESPACE)
                            && !JSMacro.isFunctionDefined("js.fixture.sixbprobe")
                            && !UserDefinedMacroFunctions.getInstance().isFunctionDefined("fixture.sixbalias"),
                    "Connected probe library or alias registered before authorization");
            return NativeExecution.authorizeConnectedSynthetic(client, campaignId);
        });
        var initialization = onEdt(() -> NativeExecution.initialize(authorization));
        initialization.await(20, TimeUnit.SECONDS);
        onEdt(() -> {
            requireReady(client, campaignId);
            require(initialization.state() == NativeExecution.State.READY && initialization.nativeFinished()
                            && !initialization.uncertain() && NativeExecution.executionReady(authorization)
                            && initialization.presentation().isEmpty() && initialization.dispatchAttempts().isEmpty(),
                    "Connected ordinary initialization did not settle cleanly");
            require(new LibraryManager().addOnLibraryExists(NativeProbeLibrary.NAMESPACE)
                            && JSMacro.isFunctionDefined("js.fixture.sixbprobe"),
                    "Expected native library and JavaScript registration missing");
            var aliases = UserDefinedMacroFunctions.getInstance();
            require(aliases.isFunctionDefined("fixture.sixbalias") && aliases.getFunctionLocation("fixture.sixbalias")
                            .equals("target@lib:" + NativeProbeLibrary.NAMESPACE),
                    "Expected native MTScript alias missing");
            return null;
        });
        var after = capture(client, campaignId);
        after.requireOrdinaryData();
        after.requireBaseline(campaignId, fingerprint);
        onEdt(() -> {
            require(NativeExecution.executionReady(authorization), "Connected initialization eligibility expired");
            return null;
        });
        return after.fingerprint();
    }

    private static <T> T onEdt(Callable<T> operation) throws Exception {
        var result = new CompletableFuture<T>();
        EventQueue.invokeLater(() -> {
            if (result.isCancelled()) return;
            try { result.complete(operation.call()); }
            catch (Exception | LinkageError error) { result.completeExceptionally(error); }
        });
        try { return result.get(5, TimeUnit.SECONDS); }
        finally { result.cancel(false); }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
