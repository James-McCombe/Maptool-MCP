// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.server.ServerPolicy;
import net.rptools.maptool.server.proto.*;

/** Real combined client and native callback path with an independent socket-free peer. */
public final class IsolatedCombinedTests {
    private static final String WRITER = IsolatedFixtureTransport.WRITER;
    private static final GUID MAP = GUID.valueOf(VanillaFixture.MAP_ID);
    private static volatile IsolatedFrameworkPursuitTransport offlineWire;

    private IsolatedCombinedTests() {}

    static boolean offlinePeer(IsolatedFrameworkPursuitTransport wire) {
        return wire != null && wire == offlineWire;
    }

    public static void main(String[] args) {
        int exit = 1;
        try {
            require(args.length == 1 && Boolean.getBoolean("maptool.stageOne") && IsolatedPreferencesFactory.isActive()
                    && "1".equals(System.getProperty("isolated.port")));
            IsolatedNetworkGuard.abortClientConnectionAfterChecksForTest();
            if (args[0].startsWith("restricted-")) runRestricted(args[0]);
            else if (args[0].startsWith("linked-")) runLinked(args[0]);
            else run(args[0]);
            System.out.println("PASS isolated combined " + args[0]);
            exit = 0;
        } catch (Throwable failure) {
            // The fixed test uses no private data. Match neighboring suites' bounded failure reporting.
            for (int i = 0; i < 8 && failure.getCause() != null; i++) failure = failure.getCause();
            System.err.println("Synthetic combined check failed: " + failure.getClass().getSimpleName());
            int remaining = 8;
            for (var frame : failure.getStackTrace()) {
                if (frame.getClassName().startsWith("net.rptools.maptool.") && !frame.getMethodName().equals("require")) {
                    System.err.println(frame.getClassName() + "." + frame.getMethodName() + ":" + frame.getLineNumber());
                    if (--remaining == 0) break;
                }
            }
        }
        System.exit(exit);
    }

    private static void runRestricted(String scenario) throws Exception {
        require(List.of("restricted-success", "restricted-first", "restricted-middle", "restricted-last",
                "restricted-fog-failure", "restricted-stale-fog", "restricted-stale-linked", "restricted-callback-failure").contains(scenario));
        var campaign = RestrictedFixture.initialCampaign();
        var policy = new ServerPolicy();
        RestrictedFog.configurePolicy(policy);
        var success = ConnectionSuccessfulMsg.newBuilder().setRoleDto(RoleDto.GM)
                .setGameDataDto(LinkedFixture.data(0)).setAddOnLibraryListDto(RestrictedFixture.advertisement())
                .setServerPolicyDto(policy.toDto().toBuilder().setUsingAstarPathfinding(true)
                        .setVblBlocksMove(false).setMovementMetric(WalkerMetricDto.ONE_TWO_ONE)).build();
        var fake = new FakePeer(success, campaign, scenario);
        var report = new IsolatedEncounterClient.Report(Path.of(System.getProperty("isolated.root"))
                .resolve("combined-test-" + scenario + ".jsonl"), true);
        var wire = new IsolatedFrameworkPursuitTransport(fake.connection(), WRITER, report, true, true, true);
        var client = new IsolatedFrameworkPursuitIpc(new LocalPlayer(WRITER,
                NativeConnectedTransportTests.TEST_PASSWORD), wire);
        MapTool.initializeStageOne(client);
        require(offlineWire == null);
        offlineWire = wire;
        try {
            client.start();
            require(fake.peer.awaitHandshake() && wire.clean() && client.getState() == MapToolClient.State.Connected);
            fake.application = true;
            fake.peer.deliver(roster(WRITER));
            fake.peer.deliver(roster(IsolatedFixtureTransport.HOST));
            fake.peer.deliver(roster(WRITER));
            fake.peer.deliver(Message.newBuilder().setSetCampaignMsg(SetCampaignMsg.newBuilder().setCampaign(campaign)).build());
            require(StageOne.campaignReady.await(5, TimeUnit.SECONDS));
            client.prepareCombined();
            denied(() -> onEdt(() -> { client.combinedExercise(0); return null; }));
            require(wire.clean() && wire.dataUntouched() && fake.frames.isEmpty());
            client.initializeCombined();
            require(wire.clean() && wire.dataComplete() && fake.dataChanged && fake.frames.isEmpty());
            client.confirmCombined();
            checkValid(client, 0);
            int failedFrame = fake.restrictedFailedFrame();
            for (int step = 0; step < RestrictedFixture.OPERATION_COUNT; step++) {
                int before = RestrictedFixture.framesAfterStep(step);
                int after = RestrictedFixture.framesAfterStep(step + 1);
                int operation = step;
                if (scenario.equals("restricted-callback-failure") && step == 2) {
                    denied(() -> onEdt(() -> { client.combinedExercise(operation); return null; }));
                    require(wire.wireWrites() == 20 && wire.verified() == 19 && wire.fogWrites() == 0
                            && fake.frames.size() == 20 && wire.dataConfirmed());
                    denied(() -> onEdt(() -> { client.combinedExercise(operation); return null; }));
                    require(fake.frames.size() == 20);
                    return;
                }
                if (failedFrame > before && failedFrame <= after) {
                    denied(() -> onEdt(() -> { client.combinedExercise(operation); return null; }));
                    require(!wire.clean() && wire.verified() == before && wire.wireWrites() == failedFrame
                            && fake.frames.size() == failedFrame - 1 && wire.dataConfirmed());
                    denied(() -> onEdt(() -> { client.combinedExercise(operation); return null; }));
                    require(fake.frames.size() == failedFrame - 1);
                    return;
                }
                onEdt(() -> { client.combinedExercise(operation); return null; });
                readLinked(client);
                require(wire.clean() && wire.verified() == after && wire.wireWrites() == after && fake.frames.size() == after);
                checkValid(client, RestrictedFixture.callbacksAfterStep(step + 1));
                onEdt(() -> {
                    RestrictedFixture.assertCampaign(fake.restrictedTimeline.campaign(after), client.getCampaign().toDto());
                    return null;
                });
                boolean stale = scenario.equals("restricted-stale-linked") && step == 1
                        || scenario.equals("restricted-stale-fog") && step == 2;
                if (stale) {
                    denied(() -> readLinked(client));
                    require(fake.staleReturned && !wire.clean() && wire.verified() == after && wire.wireWrites() == after);
                    denied(() -> onEdt(() -> { client.combinedExercise(operation + 1); return null; }));
                    return;
                }
            }
            require(scenario.equals("restricted-success") && wire.wireWrites() == 148 && wire.verified() == 148
                    && wire.deltaWrites() == 102 && wire.fogWrites() == 6 && wire.chatWrites() == 20
                    && wire.movementWrites() == 10 && wire.initiativeWrites() == 10 && client.combinedCalls() == 30);
            client.verifyCombinedCompletion();
        } finally {
            try { fake.stopResponses(); }
            finally {
                try { onEdt(() -> { client.cleanup(); NativePathPreview.close(); return null; }); }
                finally {
                    try {
                        StageOne.stopping.countDown();
                        wire.beginClose();
                        try { client.close(); }
                        finally { wire.finishClose(); }
                        onEdt(() -> { NativeLibraryAssets.close(); NativeGameData.clear(); return null; });
                        NativeLibraryAssets.awaitVerificationCleanup();
                        require(client.getState() == MapToolClient.State.Closed
                                && !client.getConnection().isAlive() && !fake.peer.isAlive());
                    } finally { offlineWire = null; }
                }
            }
        }
    }
    private static void runLinked(String scenario) throws Exception {
        require(List.of("linked-success", "linked-prefix", "linked-partial", "linked-data-failure",
                "linked-cancel", "linked-stale").contains(scenario));
        var campaign = LinkedFixture.initialCampaign();
        var success = ConnectionSuccessfulMsg.newBuilder().setRoleDto(RoleDto.GM)
                .setGameDataDto(LinkedFixture.data(0)).setAddOnLibraryListDto(LinkedFixture.advertisement())
                .setServerPolicyDto(new ServerPolicy().toDto().toBuilder().setUsingAstarPathfinding(true)
                        .setVblBlocksMove(false).setMovementMetric(WalkerMetricDto.ONE_TWO_ONE)).build();
        var fake = new FakePeer(success, campaign, scenario);
        var report = new IsolatedEncounterClient.Report(Path.of(System.getProperty("isolated.root"))
                .resolve("combined-test-" + scenario + ".jsonl"), true);
        var wire = new IsolatedFrameworkPursuitTransport(fake.connection(), WRITER, report, true, true);
        var client = new IsolatedFrameworkPursuitIpc(new LocalPlayer(WRITER,
                NativeConnectedTransportTests.TEST_PASSWORD), wire);
        MapTool.initializeStageOne(client);
        require(offlineWire == null);
        offlineWire = wire;
        try {
            client.start();
            require(fake.peer.awaitHandshake() && wire.clean() && client.getState() == MapToolClient.State.Connected);
            fake.application = true;
            fake.peer.deliver(roster(WRITER));
            fake.peer.deliver(roster(IsolatedFixtureTransport.HOST));
            fake.peer.deliver(roster(WRITER));
            fake.peer.deliver(Message.newBuilder().setSetCampaignMsg(SetCampaignMsg.newBuilder().setCampaign(campaign)).build());
            require(StageOne.campaignReady.await(5, TimeUnit.SECONDS));
            client.prepareCombined();
            require(wire.clean() && wire.reads() == 3 && fake.reads == 3
                    && wire.dataUntouched() && fake.frames.isEmpty() && wire.wireWrites() == 0);
            if (scenario.equals("linked-data-failure")) {
                denied(client::initializeCombined);
                var first = wire.dataEvidence(0).report();
                var second = wire.dataEvidence(1).report();
                require(!wire.clean() && fake.dataAttempts == 2 && wire.dataWrites() == 2 && !wire.dataComplete()
                        && wire.hasDataFailure() && !wire.dataUntouched() && !wire.dataConfirmed()
                        && wire.dataReport().getAsJsonArray().size() == 2
                        && wire.dataSnapshotVerifiedWrites() == 0
                        && LinkedFixture.digest(0).equals(wire.dataSnapshotDigest())
                        && fake.acceptedDataFrames.size() == 1
                        && Arrays.equals(fake.acceptedDataFrames.getFirst(), LinkedFixture.update(1).toByteArray())
                        && !fake.dataChanged && wire.verified() == 0 && wire.wireWrites() == 0 && fake.frames.isEmpty());
                require(first.get("armed").getAsBoolean() && first.get("notification").getAsBoolean()
                        && first.get("exactNotification").getAsBoolean() && first.get("exactBaseline").getAsBoolean()
                        && first.get("delegateEntered").getAsBoolean() && first.get("delegateReturned").getAsBoolean()
                        && first.get("commandReturned").getAsBoolean() && !first.get("scriptReturned").getAsBoolean()
                        && !first.get("completed").getAsBoolean() && "none".equals(first.get("failureStage").getAsString()));
                require(second.get("armed").getAsBoolean() && second.get("notification").getAsBoolean()
                        && second.get("exactNotification").getAsBoolean() && second.get("exactBaseline").getAsBoolean()
                        && second.get("delegateEntered").getAsBoolean() && !second.get("delegateReturned").getAsBoolean()
                        && !second.get("commandReturned").getAsBoolean() && !second.get("scriptReturned").getAsBoolean()
                        && !second.get("completed").getAsBoolean() && second.get("uncertain").getAsBoolean()
                        && !"none".equals(second.get("failureStage").getAsString()));
                denied(client::confirmCombined);
                denied(() -> onEdt(() -> { client.combinedExercise(0); return null; }));
                require(fake.dataAttempts == 2 && fake.acceptedDataFrames.size() == 1
                        && wire.dataWrites() == 2 && fake.frames.isEmpty());
                return;
            }
            client.initializeCombined();
            require(wire.clean() && wire.dataComplete() && wire.dataWrites() == 2 && fake.dataAttempts == 2 && fake.dataChanged);
            client.confirmCombined();
            checkValid(client, 0);
            onEdt(() -> { client.combinedExercise(0); return null; });
            readLinked(client);
            require(wire.verified() == 1 && wire.wireWrites() == 1 && fake.reads == 6);
            if (scenario.equals("linked-cancel")) {
                var pending = onEdt(client::linkedReadForTest);
                // The first read of this group is already consumed. Hold its
                // second response, so concurrent admission and cancellation
                // can be exercised without sleeping or a timing race.
                var late = fake.heldResponse.get(5, TimeUnit.SECONDS);
                onEdt(() -> {
                    require(!pending.isDone() && wire.clean() && wire.readOutstanding && wire.reads() == 8
                            && !wire.canStartLinkedGroup());
                    denied(() -> client.linkedReadForTest());
                    require(!pending.isDone() && wire.clean() && fake.reads == 8 && wire.verified() == 1);
                    client.cancelLinkedReadForTest(pending);
                    require(pending.isCancelled() && !wire.clean());
                    return null;
                });
                fake.peer.deliver(late);
                onEdt(() -> {
                    require(pending.isCancelled() && !wire.clean() && wire.readOutstanding && wire.reads() == 8
                            && wire.verified() == 1 && wire.wireWrites() == 1);
                    LinkedFixture.assertCampaign(LinkedFixture.expectedCampaign(campaign, 1), client.getCampaign().toDto());
                    denied(wire::linkedGroup);
                    denied(() -> client.linkedReadForTest());
                    denied(() -> client.combinedExercise(1));
                    return null;
                });
                require(fake.reads == 8 && fake.frames.size() == 1 && wire.dataConfirmed());
                return;
            }
            if (scenario.equals("linked-partial")) {
                denied(() -> onEdt(() -> { client.combinedExercise(1); return null; }));
                require(!wire.clean() && wire.verified() == 1 && wire.wireWrites() == 3
                        && wire.deltaWrites() == 2 && wire.initiativeWrites() == 0 && fake.frames.size() == 2
                        && fake.deltaAttempts == 2 && fake.reads == 6);
                denied(() -> onEdt(() -> { client.combinedExercise(1); return null; }));
                require(fake.frames.size() == 2 && wire.dataComplete());
                return;
            }
            onEdt(() -> { client.combinedExercise(1); return null; });
            require(wire.wireWrites() == 6 && wire.deltaWrites() == 4 && fake.frames.size() == 6);
            readLinked(client);
            if (scenario.equals("linked-prefix")) {
                // Active map and third map are already final, but the independent
                // master's authoritative read still contains the earlier value.
                require(wire.verified() == 1 && fake.staleReturned);
                readLinked(client);
            }
            require(wire.verified() == 6 && wire.clean() && wire.initiativeWrites() == 1
                    && fake.reads == (scenario.equals("linked-prefix") ? 12 : 9));
            checkValid(client, 3);
            onEdt(() -> {
                LinkedFixture.assertCampaign(LinkedFixture.expectedCampaign(campaign, 6), client.getCampaign().toDto());
                return null;
            });
            LinkedFixture.assertData(new DataStoreManager().toDto().get(5, TimeUnit.SECONDS), 2);
            if (scenario.equals("linked-stale")) {
                // This is a valid earlier master-map DTO, not a corrupt frame.
                // Once the final projection was observed it cannot regress.
                denied(() -> readLinked(client));
                require(fake.staleReturned && !wire.clean() && wire.verified() == 6
                        && wire.reads() == 10 && fake.reads == 10 && fake.frames.size() == 6);
                onEdt(() -> {
                    LinkedFixture.assertCampaign(LinkedFixture.expectedCampaign(campaign, 6), client.getCampaign().toDto());
                    denied(() -> client.linkedReadForTest());
                    return null;
                });
            }
        } finally {
            try { fake.stopResponses(); }
            finally {
                try { onEdt(() -> { client.cleanup(); NativePathPreview.close(); return null; }); }
                finally {
                    try {
                        StageOne.stopping.countDown();
                        wire.beginClose();
                        try { client.close(); }
                        finally { wire.finishClose(); }
                        onEdt(() -> { NativeLibraryAssets.close(); NativeGameData.clear(); return null; });
                        NativeLibraryAssets.awaitVerificationCleanup();
                        require(client.getState() == MapToolClient.State.Closed
                                && !client.getConnection().isAlive() && !fake.peer.isAlive());
                    } finally { offlineWire = null; }
                }
            }
        }
    }

    private static void readLinked(IsolatedFrameworkPursuitIpc client) throws Exception {
        var pending = onEdt(client::linkedReadForTest);
        var snapshot = pending.get(8, TimeUnit.SECONDS);
        require(snapshot.activityCursorReset() && snapshot.zone().getId().equals(VanillaFixture.MAP_ID));
    }

    private static void run(String scenario) throws Exception {
        require(List.of("success", "premature", "duplicate", "stale", "failed-write", "extra-write",
                "lost-registration", "failed-delta").contains(scenario));
        var campaign = ChaseFixture.initialCampaign();
        var baseline = campaign.getZones(0);
        var success = ConnectionSuccessfulMsg.newBuilder().setRoleDto(RoleDto.GM)
                .setGameDataDto(DatastoreFixture.data(false)).setAddOnLibraryListDto(CombinedFixture.advertisement())
                .setServerPolicyDto(new ServerPolicy().toDto().toBuilder().setUsingAstarPathfinding(true)
                        .setVblBlocksMove(false).setMovementMetric(WalkerMetricDto.ONE_TWO_ONE)).build();
        var fake = new FakePeer(success, baseline, scenario.equals("failed-write"), scenario.equals("failed-delta"));
        var report = new IsolatedEncounterClient.Report(Path.of(System.getProperty("isolated.root"))
                .resolve("combined-test-" + scenario + ".jsonl"), true);
        var wire = new IsolatedFrameworkPursuitTransport(fake.connection(), WRITER, report, true);
        var client = new IsolatedFrameworkPursuitIpc(new LocalPlayer(WRITER,
                NativeConnectedTransportTests.TEST_PASSWORD), wire);
        MapTool.initializeStageOne(client);
        require(offlineWire == null);
        offlineWire = wire;
        try {
            client.start();
            require(fake.peer.awaitHandshake() && wire.clean() && client.getState() == MapToolClient.State.Connected);
            fake.application = true;
            fake.peer.deliver(roster(WRITER));
            fake.peer.deliver(roster(IsolatedFixtureTransport.HOST));
            fake.peer.deliver(roster(WRITER));
            fake.peer.deliver(Message.newBuilder().setSetCampaignMsg(SetCampaignMsg.newBuilder().setCampaign(campaign)).build());
            require(StageOne.campaignReady.await(5, TimeUnit.SECONDS));
            onEdt(() -> {
                require(wire.wireDataVerified() && wire.wireAddOnsVerified() && "ready".equals(NativeGameData.status()));
                VanillaFixture.assertCampaign(client.getCampaign().toDto(), baseline);
                require(!new LibraryManager().addOnLibraryExists(CombinedFixture.NAMESPACE));
                return null;
            });
            assertData(false);

            client.prepareCombined();
            require(wire.clean() && wire.reads() == 1 && wire.wireWrites() == 0 && wire.dataWrites() == 0
                    && wire.dataEvidence().untouched() && fake.dataAttempts == 0 && fake.frames.isEmpty());
            onEdt(() -> {
                require(!client.combinedValid() && !new LibraryManager().addOnLibraryExists(CombinedFixture.NAMESPACE));
                VanillaFixture.assertZone(baseline, client.getCampaign().getZone(MAP).toDto());
                return null;
            });
            if (scenario.equals("premature")) {
                denied(() -> onEdt(() -> { client.combinedExercise(0); return null; }));
                denied(client::confirmCombined);
                denied(() -> onEdt(() -> {
                    wire.sendMessage(null, FrameworkPursuitFixture.envelope(baseline, 1).toByteArray());
                    return null;
                }));
                require(wire.dataWrites() == 0 && wire.wireWrites() == 0 && fake.dataAttempts == 0 && fake.frames.isEmpty());
                assertData(false);
                return;
            }
            if (scenario.equals("failed-write")) {
                denied(client::initializeCombined);
                var evidence = wire.dataEvidence().report();
                require(!wire.clean() && wire.dataWrites() == 1 && fake.dataAttempts == 1 && !fake.dataChanged
                        && wire.wireWrites() == 0 && fake.frames.isEmpty()
                        && evidence.get("delegateEntered").getAsBoolean() && !evidence.get("delegateReturned").getAsBoolean()
                        && evidence.get("uncertain").getAsBoolean() && !wire.dataEvidence().completeLocally());
                denied(client::confirmCombined);
                denied(() -> onEdt(() -> { client.combinedExercise(0); return null; }));
                require(fake.dataAttempts == 1 && fake.frames.isEmpty());
                return;
            }

            client.initializeCombined();
            require(wire.clean() && wire.dataWrites() == 1 && fake.dataAttempts == 1 && fake.dataChanged
                    && wire.dataEvidence().completeLocally() && wire.wireWrites() == 0 && fake.frames.isEmpty());
            assertData(true);
            onEdt(() -> {
                require(!client.combinedValid());
                VanillaFixture.assertZone(baseline, client.getCampaign().getZone(MAP).toDto());
                return null;
            });
            // This call models the explicit host receipt/verification grant. The peer's
            // changed data was recorded only by the exact admitted delegate call.
            client.confirmCombined();
            checkValid(client, 0);
            refresh(client, wire, baseline);

            if (scenario.equals("duplicate")) {
                denied(client::initializeCombined);
                denied(client::confirmCombined);
                require(fake.dataAttempts == 1 && wire.dataWrites() == 1 && fake.frames.isEmpty());
                return;
            }
            if (scenario.equals("stale")) {
                onEdt(() -> {
                    StageOne.campaignReceived();
                    require(!client.combinedValid());
                    denied(() -> client.combinedExercise(0));
                    return null;
                });
                require(fake.dataAttempts == 1 && fake.frames.isEmpty() && wire.wireWrites() == 0);
                return;
            }
            if (scenario.equals("extra-write")) {
                denied(() -> onEdt(() -> { wire.sendMessage(null, DatastoreFixture.update().toByteArray()); return null; }));
                require(!wire.clean() && fake.dataAttempts == 1 && wire.dataWrites() == 1 && fake.frames.isEmpty());
                onEdt(() -> {
                    require(!client.combinedValid());
                    denied(() -> client.combinedExercise(0));
                    return null;
                });
                return;
            }

            // The same registered closure survives the first authoritative replacement,
            // one native move, its readback, native request/commit, and their readback.
            onEdt(() -> { client.combinedExercise(0); return null; });
            require(wire.wireWrites() == 1 && wire.movementWrites() == 1 && fake.frames.size() == 1);
            refresh(client, wire, FrameworkPursuitFixture.expectedZone(baseline, 1));
            checkValid(client, 1);
            if (scenario.equals("lost-registration")) {
                onEdt(() -> {
                    var manager = new LibraryManager();
                    require(!MapTool.isHostingServer() && manager.addOnLibraryExists(CombinedFixture.NAMESPACE));
                    // Native deregistration is local on this synthetic non-host. Unlike
                    // removeAddOnLibrary, it does not set the persistent first-init flag.
                    manager.deregisterAddOnLibrary(CombinedFixture.NAMESPACE);
                    require(!manager.addOnLibraryExists(CombinedFixture.NAMESPACE) && wire.clean());
                    require(!client.combinedValid());
                    denied(() -> client.combinedExercise(1));
                    require(client.combinedCalls() == 1);
                    VanillaFixture.assertZone(FrameworkPursuitFixture.expectedZone(baseline, 1),
                            client.getCampaign().getZone(MAP).toDto());
                    return null;
                });
                require(wire.clean() && wire.verified() == 1 && wire.wireWrites() == 1
                        && wire.deltaWrites() == 0 && wire.initiativeWrites() == 0 && fake.frames.size() == 1
                        && fake.deltaAttempts == 0 && wire.reads() == 3 && fake.reads == 3);
                assertConfirmedData(wire, fake);
                return;
            }
            if (scenario.equals("failed-delta")) {
                denied(() -> onEdt(() -> { client.combinedExercise(1); return null; }));
                var delta = FrameworkPursuitFixture.envelope(baseline, 2);
                require(!wire.clean() && wire.verified() == 1 && wire.wireWrites() == 2
                        && wire.movementWrites() == 1 && wire.deltaWrites() == 1 && wire.initiativeWrites() == 0
                        && fake.frames.size() == 1 && fake.deltaAttempts == 1
                        && Arrays.equals(fake.lastDeltaAttempt, delta.toByteArray())
                        && wire.reads() == 3 && fake.reads == 3);
                onEdt(() -> {
                    // The native local setter precedes the failed delegate call; the
                    // authoritative peer has accepted only the earlier move. The
                    // attempted delta therefore cannot be reported as verified.
                    var target = delta.getUpdateTokenPropertyMsg().getTokenGuid();
                    var local = client.getCampaign().getZone(MAP).toDto();
                    require(VanillaFixture.token(local, target).equals(VanillaFixture.token(
                            FrameworkPursuitFixture.expectedZone(baseline, 2), target)));
                    require(!client.combinedValid() && client.combinedCalls() == 2);
                    denied(() -> client.combinedExercise(1));
                    return null;
                });
                require(wire.wireWrites() == 2 && wire.verified() == 1 && fake.deltaAttempts == 1
                        && wire.initiativeWrites() == 0 && fake.frames.size() == 1);
                assertConfirmedData(wire, fake);
                return;
            }
            onEdt(() -> { client.combinedExercise(1); return null; });
            require(wire.wireWrites() == 3 && wire.movementWrites() == 1 && wire.deltaWrites() == 1
                    && wire.initiativeWrites() == 1 && fake.frames.size() == 3);
            refresh(client, wire, FrameworkPursuitFixture.expectedZone(baseline, 3));
            checkValid(client, 3);
            require(wire.clean() && wire.verified() == 3 && wire.reads() == 4 && fake.reads == 4
                    && wire.dataWrites() == 1 && fake.dataAttempts == 1 && fake.dataChanged);
            for (int i = 0; i < fake.frames.size(); i++)
                require(Arrays.equals(fake.frames.get(i), FrameworkPursuitFixture.envelope(baseline, i + 1).toByteArray()));
            assertData(true);
        } finally {
            try {
                fake.stopResponses();
            } finally {
                try {
                    onEdt(() -> { client.cleanup(); NativePathPreview.close(); return null; });
                } finally {
                    try {
                        StageOne.stopping.countDown();
                        wire.beginClose();
                        try { client.close(); }
                        finally { wire.finishClose(); }
                        onEdt(() -> { NativeLibraryAssets.close(); NativeGameData.clear(); return null; });
                        NativeLibraryAssets.awaitVerificationCleanup();
                        require(client.getState() == MapToolClient.State.Closed && !client.getConnection().isAlive() && !fake.peer.isAlive());
                    } finally { offlineWire = null; }
                }
            }
        }
    }

    private static void refresh(IsolatedFrameworkPursuitIpc client, IsolatedFrameworkPursuitTransport wire,
                                ZoneDto expected) throws Exception {
        var pending = onEdt(() -> NativeMutationRefresh.request(client, MAP, 5_000, wire::clean));
        var snapshot = pending.get(8, TimeUnit.SECONDS);
        require(snapshot.activityCursorReset());
        VanillaFixture.assertZone(expected, snapshot.zone());
        onEdt(() -> { VanillaFixture.assertZone(expected, client.getCampaign().getZone(MAP).toDto()); return null; });
    }

    private static void checkValid(IsolatedFrameworkPursuitIpc client, int calls) throws Exception {
        onEdt(() -> { require(client.combinedValid() && client.combinedCalls() == calls); return null; });
    }

    private static void assertData(boolean changed) throws Exception {
        DatastoreFixture.assertData(new DataStoreManager().toDto().get(5, TimeUnit.SECONDS), changed);
    }

    private static void assertConfirmedData(IsolatedFrameworkPursuitTransport wire, FakePeer fake) throws Exception {
        require(wire.dataWrites() == 1 && !wire.dataArmed() && wire.dataEvidence().completeLocally()
                && !wire.dataEvidence().report().get("uncertain").getAsBoolean()
                && fake.dataAttempts == 1 && fake.dataChanged);
        assertData(true);
    }

    private static <T> T onEdt(Callable<T> operation) throws Exception {
        return IsolatedDatastoreClient.onEdt(operation);
    }

    private static Message roster(String name) {
        return Message.newBuilder().setPlayerConnectedMsg(PlayerConnectedMsg.newBuilder()
                .setPlayer(PlayerDto.newBuilder().setName(name).setRole("GM"))).build();
    }

    private static final class FakePeer {
        final NativeConnectedTransportTests.ScriptedConnection peer;
        final List<byte[]> frames = new CopyOnWriteArrayList<>();
        final List<byte[]> acceptedDataFrames = new CopyOnWriteArrayList<>();
        final CompletableFuture<Message> heldResponse = new CompletableFuture<>();
        final ZoneDto baseline;
        final CampaignDto linkedBaseline;
        final RestrictedFixture.Timeline restrictedTimeline;
        final String linkedScenario;
        final boolean failWrite;
        final boolean failDelta;
        final java.util.concurrent.ExecutorService responses = Executors.newSingleThreadExecutor(Thread.ofVirtual().factory());
        final AtomicReference<Throwable> responseFailure = new AtomicReference<>();
        volatile boolean application, dataChanged;
        volatile int dataAttempts, reads, deltaAttempts;
        volatile byte[] lastDeltaAttempt;
        volatile boolean staleReturned;

        FakePeer(ConnectionSuccessfulMsg success, ZoneDto baseline, boolean failWrite, boolean failDelta) {
            peer = new NativeConnectedTransportTests.ScriptedConnection(WRITER, success);
            this.baseline = baseline;
            linkedBaseline = null;
            restrictedTimeline = null;
            linkedScenario = "";
            this.failWrite = failWrite;
            this.failDelta = failDelta;
        }

        FakePeer(ConnectionSuccessfulMsg success, CampaignDto baseline, String linkedScenario) {
            peer = new NativeConnectedTransportTests.ScriptedConnection(WRITER, success);
            linkedBaseline = baseline;
            this.baseline = LinkedFixture.zone(baseline, VanillaFixture.MAP_ID);
            this.linkedScenario = linkedScenario;
            restrictedTimeline = linkedScenario.startsWith("restricted-") ? RestrictedFixture.timeline(baseline) : null;
            failWrite = linkedScenario.equals("linked-data-failure");
            failDelta = linkedScenario.equals("linked-partial");
        }

        Connection connection() {
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                    (proxy, method, args) -> {
                        if (application && method.getName().equals("sendMessage") && args != null && args.length == 2
                                && args[1] instanceof byte[] bytes) {
                            var message = Message.parseFrom(bytes);
                            var response = accept(message, bytes);
                            // Record the native command in the existing scripted peer;
                            // then queue any stock-equivalent response in send order.
                            var returned = invoke(method, args);
                            if (response != null) {
                                if (linkedScenario.equals("linked-cancel") && message.hasGetZoneMsg() && reads == 8) {
                                    require(heldResponse.complete(response));
                                } else responses.execute(() -> {
                                    try { peer.deliver(response); }
                                    catch (Throwable failure) { responseFailure.compareAndSet(null, failure); }
                                });
                            }
                            return returned;
                        }
                        return invoke(method, args);
                    });
        }

        private Object invoke(java.lang.reflect.Method method, Object[] args) throws Throwable {
            try { return method.invoke(peer, args); }
            catch (InvocationTargetException error) { throw error.getCause(); }
        }

        private Message accept(Message message, byte[] bytes) {
            if (message.hasHeartbeatMsg()) return null;
            require(EventQueue.isDispatchThread());
            if (linkedBaseline != null) return acceptLinked(message, bytes);
            if (message.hasGetZoneMsg()) {
                require(message.getGetZoneMsg().getZoneGuid().equals(VanillaFixture.MAP_ID));
                reads++;
                return Message.newBuilder().setPutZoneMsg(PutZoneMsg.newBuilder()
                        .setZone(FrameworkPursuitFixture.expectedZone(baseline, frames.size()))).build();
            }
            if (message.hasUpdateDataMsg()) {
                dataAttempts++;
                DatastoreFixture.assertUpdate(bytes);
                require(dataAttempts == 1 && frames.isEmpty() && reads == 1);
                if (failWrite) throw new IllegalStateException("Synthetic delegate rejected exact datastore frame");
                dataChanged = true;
                return null;
            }
            require(dataChanged);
            var next = FrameworkPursuitFixture.envelope(baseline, frames.size() + 1);
            require(Arrays.equals(next.toByteArray(), bytes));
            if (message.hasUpdateTokenPropertyMsg()) {
                deltaAttempts++;
                lastDeltaAttempt = bytes.clone();
                if (failDelta) {
                    require(deltaAttempts == 1 && frames.size() == 1);
                    throw new IllegalStateException("Synthetic delegate rejected exact commit delta");
                }
            }
            frames.add(bytes.clone());
            // Pinned server broadcasts initiative to the sender; the move and token
            // property updates are already applied locally by their native senders.
            return message.hasUpdateInitiativeMsg() ? message : null;
        }

        private Message acceptLinked(Message message, byte[] bytes) {
            if (message.hasGetZoneMsg()) {
                var order = List.of(LinkedFixture.MAP_IDS.get(1), LinkedFixture.MAP_IDS.get(2), LinkedFixture.MAP_IDS.getFirst());
                String id = order.get(reads % order.size());
                require(message.getGetZoneMsg().getZoneGuid().equals(id));
                reads++;
                int frame = frames.size();
                if (linkedScenario.equals("linked-prefix") && frame == 6 && id.equals(order.getFirst()) && !staleReturned) {
                    frame = 1;
                    staleReturned = true;
                }
                if (restrictedTimeline != null && !staleReturned
                        && (linkedScenario.equals("restricted-stale-linked") && frame == 19 && reads == 10
                            || linkedScenario.equals("restricted-stale-fog") && frame == 23 && reads == 15)) {
                    frame = linkedScenario.equals("restricted-stale-linked") ? 1 : 20;
                    staleReturned = true;
                }
                if (linkedScenario.equals("linked-stale") && frame == 6 && reads == 10) {
                    frame = 1;
                    staleReturned = true;
                }
                return Message.newBuilder().setPutZoneMsg(PutZoneMsg.newBuilder()
                        .setZone(LinkedFixture.zone(restrictedTimeline == null ? LinkedFixture.expectedCampaign(linkedBaseline, frame) : restrictedTimeline.campaign(frame), id))).build();
            }
            if (message.hasUpdateDataMsg()) {
                dataAttempts++;
                LinkedFixture.assertUpdate(bytes, dataAttempts);
                require(dataAttempts <= 2 && frames.isEmpty() && reads == 3);
                if (failWrite && dataAttempts == 2) throw new IllegalStateException("Synthetic second data frame rejected");
                acceptedDataFrames.add(bytes.clone());
                dataChanged = dataAttempts == 2;
                return null;
            }
            require(dataChanged);
            var next = restrictedTimeline == null ? LinkedFixture.envelope(linkedBaseline, frames.size() + 1)
                    : restrictedTimeline.envelope(frames.size() + 1);
            require(Arrays.equals(next.toByteArray(), bytes));
            if (restrictedTimeline != null && frames.size() + 1 == restrictedFailedFrame())
                throw new IllegalStateException("Synthetic restricted delegate failure");
            if (message.hasUpdateTokenPropertyMsg()) {
                deltaAttempts++;
                if (failDelta && deltaAttempts == 2) throw new IllegalStateException("Synthetic second delta rejected");
            }
            frames.add(bytes.clone());
            // Deliberate synthetic context drift after the second move is published,
            // but before its native movement callback returns. Fog must remain unsent.
            if (linkedScenario.equals("restricted-callback-failure") && frames.size() == 20)
                MapTool.getCampaign().getZone(MAP).setName("Unexpected callback map name");
            return message.hasUpdateInitiativeMsg() ? message : null;
        }

        int restrictedFailedFrame() {
            return switch (linkedScenario) {
                case "restricted-first" -> 2;
                case "restricted-middle" -> 9;
                case "restricted-last" -> 19;
                case "restricted-fog-failure" -> 22;
                default -> -1;
            };
        }
        void stopResponses() throws InterruptedException {
            responses.shutdown();
            require(responses.awaitTermination(5, TimeUnit.SECONDS));
            if (responseFailure.get() != null) throw new AssertionError("Synthetic peer response failed", responseFailure.get());
        }
    }

    @FunctionalInterface
    private interface CheckedOperation { void run() throws Exception; }

    private static void denied(CheckedOperation operation) throws Exception {
        try { operation.run(); }
        catch (IllegalStateException | IllegalArgumentException expected) { return; }
        catch (ExecutionException rejected) {
            if (rejected.getCause() instanceof IllegalStateException || rejected.getCause() instanceof IllegalArgumentException) return;
            throw rejected;
        }
        throw new AssertionError("Unexpected combined operation admission");
    }

    private static void require(boolean valid) {
        if (!valid) throw new AssertionError("Unexpected combined fixture state");
    }
}
