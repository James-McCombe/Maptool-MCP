// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.proto.AddOnLibraryListDto;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.server.ServerPolicy;
import net.rptools.maptool.server.proto.*;

/** Exercise the real datastore transport and native command encoder with a socket-free scripted peer. */
public final class IsolatedDatastoreTransportTests {
    private IsolatedDatastoreTransportTests() {}

    public static void main(String[] args) {
        int exit = 1;
        try {
            require(args.length == 1 && Boolean.getBoolean("maptool.stageOne") && IsolatedPreferencesFactory.isActive()
                    && "1".equals(System.getProperty("isolated.port")));
            IsolatedNetworkGuard.abortClientConnectionAfterChecksForTest();
            run(args[0]);
            System.out.println("PASS isolated datastore transport " + args[0]);
            exit = 0;
        } catch (Throwable failure) {
            // Preserve only an allowlisted class and source line, without messages or payloads.
            for (int i = 0; i < 8 && failure.getCause() != null; i++) failure = failure.getCause();
            System.err.println("Synthetic datastore transport check failed: " + failure.getClass().getSimpleName());
            for (var frame : failure.getStackTrace()) {
                if (frame.getClassName().startsWith("net.rptools.maptool.") && !frame.getMethodName().equals("require")) {
                    System.err.println(frame.getClassName() + "." + frame.getMethodName() + ":" + frame.getLineNumber());
                    break;
                }
            }
        }
        System.exit(exit);
    }

    private static void run(String scenario) throws Exception {
        require(List.of("success", "script-success", "callback-transfer-success", "wrong-target", "reordered", "duplicate", "observer", "unarmed", "raw-frame",
                "mismatched-frame", "delegate-error", "ordinary-success", "ordinary-observer", "ordinary-wrong-advertisement",
                "ordinary-wrong-identity", "ordinary-duplicate").contains(scenario));
        boolean ordinary = scenario.startsWith("ordinary-");
        boolean writer = !List.of("observer", "ordinary-observer").contains(scenario);
        boolean badAdvertisement = scenario.equals("ordinary-wrong-advertisement");
        String username = writer ? IsolatedFixtureTransport.WRITER : IsolatedFixtureTransport.OBSERVER;
        var evidence = new DatastoreWriteEvidence();
        var advertisement = ordinary ? OrdinaryFixture.advertisement() : AddOnLibraryListDto.getDefaultInstance();
        if (badAdvertisement) advertisement = advertisement.toBuilder().addLibraries(advertisement.getLibraries(0)).build();
        var success = ConnectionSuccessfulMsg.newBuilder().setRoleDto(RoleDto.GM)
                .setGameDataDto(DatastoreFixture.data(!writer)).setAddOnLibraryListDto(advertisement)
                .setServerPolicyDto(new ServerPolicy().toDto().toBuilder().setUsingAstarPathfinding(true)).build();
        var fake = new FakeDelegate(username, success, scenario.equals("delegate-error"));
        if (badAdvertisement) fake.peer.asynchronousHandshake(scenario);
        var transport = new IsolatedDatastoreTransport(fake.connection(), username, evidence, ordinary);
        var client = new IsolatedDatastoreClient.DatastoreClient(new LocalPlayer(username,
                NativeConnectedTransportTests.TEST_PASSWORD), transport, writer, evidence, ordinary && writer);
        MapTool.initializeStageOne(client);
        try {
            client.start();
            require(fake.peer.awaitHandshake());
            if (badAdvertisement) {
                require(!transport.clean() && !transport.wireAddOnsVerified() && fake.updateAttempts == 0
                        && fake.peer.applicationMessages().isEmpty());
                return;
            }
            require(transport.clean() && client.getState() == MapToolClient.State.Connected);
            fake.application = true;
            var campaign = VanillaFixture.initialCampaign();
            fake.peer.deliver(roster(username));
            fake.peer.deliver(roster(IsolatedFixtureTransport.HOST));
            fake.peer.deliver(roster(username));
            fake.peer.deliver(Message.newBuilder().setSetCampaignMsg(SetCampaignMsg.newBuilder().setCampaign(campaign)).build());
            require(StageOne.campaignReady.await(5, TimeUnit.SECONDS));
            EventQueue.invokeAndWait(() -> {
                require(transport.clean() && transport.wireDataVerified() && "ready".equals(NativeGameData.status()));
                VanillaFixture.assertCampaign(client.getCampaign().toDto(), campaign.getZones(0));
            });
            DatastoreFixture.assertData(new DataStoreManager().toDto().get(5, TimeUnit.SECONDS), !writer);

            var read = new AtomicReference<java.util.concurrent.CompletableFuture<NativeMutationRefresh.Snapshot>>();
            EventQueue.invokeAndWait(() -> read.set(NativeMutationRefresh.request(client, GUID.valueOf(VanillaFixture.MAP_ID),
                    5_000, transport::clean)));
            fake.peer.deliver(Message.newBuilder().setPutZoneMsg(PutZoneMsg.newBuilder().setZone(campaign.getZones(0))).build());
            VanillaFixture.assertZone(campaign.getZones(0), read.get().get(5, TimeUnit.SECONDS).zone());
            require(transport.readVerified() && transport.reads() == 1 && fake.updateAttempts == 0);

            var commands = client.getServerCommand();
            var value = DatastoreFixture.value(true);
            Runnable write = () -> commands.updateData(DatastoreFixture.TYPE, DatastoreFixture.NAMESPACE, value);
            String expectedFailure = "none";
            switch (scenario) {
                case "ordinary-success", "ordinary-duplicate", "ordinary-wrong-identity", "ordinary-observer" -> {
                    IsolatedDatastoreClient.onEdt(() -> {
                        require(transport.wireAddOnsVerified() && NativeAddOns.isOnlyReference(IsolatedOrdinaryWriter.reference()));
                        require(!new LibraryManager().addOnLibraryExists(DatastoreFixture.NAMESPACE));
                        NativeContext.switchMap(client.getCampaign().getZone(GUID.valueOf(VanillaFixture.MAP_ID)));
                        return null;
                    });
                    if (scenario.equals("ordinary-observer")) {
                        IsolatedDatastoreClient.onEdt(() -> {
                            denied(() -> IsolatedOrdinaryWriter.begin(client, IsolatedOrdinaryWriter.parameters()));
                            require(!new LibraryManager().addOnLibraryExists(DatastoreFixture.NAMESPACE));
                            return null;
                        });
                    } else {
                        var parameters = IsolatedOrdinaryWriter.prepare();
                        if (scenario.equals("ordinary-wrong-identity")) {
                            var wrong = parameters.deepCopy();
                            wrong.addProperty("namespace", "fixture.other");
                            IsolatedDatastoreClient.onEdt(() -> {
                                deniedIdentity(() -> IsolatedOrdinaryWriter.begin(client, wrong));
                                require(!new LibraryManager().addOnLibraryExists(DatastoreFixture.NAMESPACE));
                                return null;
                            });
                        } else {
                            var run = IsolatedDatastoreClient.onEdt(() -> IsolatedOrdinaryWriter.begin(client, parameters));
                            run.initialization().await(25, TimeUnit.SECONDS);
                            IsolatedDatastoreClient.onEdt(() -> {
                                IsolatedOrdinaryWriter.verifyCompleted(client, run, evidence);
                                if (scenario.equals("ordinary-duplicate")) {
                                    denied(() -> IsolatedOrdinaryWriter.begin(client, parameters));
                                    require(NativeExecution.initialize(run.authorization()) == run.initialization());
                                    require(!NativeExecution.executionReady(run.authorization()));
                                }
                                return null;
                            });
                            evidence.complete();
                            require(evidence.completeLocally() && client.ordinaryWriteCompleted());
                        }
                    }
                    require(fake.peer.applicationMessages().stream().noneMatch(type -> type == Message.MessageTypeCase.GET_ASSET_MSG));
                }
                case "script-success" -> {
                    EventQueue.invokeAndWait(() -> IsolatedDatastoreClient.executeFixedScript(client, evidence));
                    evidence.commandCompletion().get(5, TimeUnit.SECONDS);
                    evidence.complete();
                    require(evidence.completeLocally());
                    EventQueue.invokeAndWait(() -> VanillaFixture.assertCampaign(client.getCampaign().toDto(), campaign.getZones(0)));
                }
                case "callback-transfer-success" -> {
                    byte[] originalFrame = DatastoreFixture.update().toByteArray();
                    byte[] admittedFrame = DatastoreCallbackTransfer.decodeRun("RUN " + DatastoreCallbackTransfer.encode(originalFrame), true);
                    var transfer = new FutureTask<Void>(() -> {
                        IsolatedDatastoreClient.executeCallbackTransfer(client, evidence, admittedFrame);
                        return null;
                    });
                    EventQueue.invokeLater(transfer);
                    try { transfer.get(8, TimeUnit.SECONDS); }
                    finally { transfer.cancel(false); }
                    evidence.commandCompletion().get(5, TimeUnit.SECONDS);
                    evidence.complete();
                    require(evidence.completeLocally() && Arrays.equals(originalFrame, fake.lastUpdate));
                    require(evidence.report().get("exactNotification").getAsBoolean());
                    require(!evidence.report().get("scriptReturned").getAsBoolean());
                    EventQueue.invokeAndWait(() -> VanillaFixture.assertCampaign(client.getCampaign().toDto(), campaign.getZones(0)));
                }
                case "success", "duplicate" -> {
                    evidence.arm();
                    write.run();
                    evidence.scriptReturned();
                    evidence.complete();
                    require(evidence.completeLocally());
                    if (scenario.equals("duplicate")) {
                        denied(write);
                        expectedFailure = "notification-order";
                    }
                }
                case "wrong-target" -> {
                    evidence.arm();
                    denied(() -> commands.updateData(DatastoreFixture.TYPE, "other", value));
                    expectedFailure = "notification-target";
                }
                case "reordered" -> {
                    evidence.arm();
                    denied(() -> commands.updateData(DatastoreFixture.TYPE, DatastoreFixture.NAMESPACE,
                            value.toBuilder().setJsonValue("{\"beta\":2,\"alpha\":3}").build()));
                    expectedFailure = "frame-baseline";
                }
                case "observer" -> {
                    denied(write);
                    denied(() -> transport.sendMessage(null, DatastoreFixture.update().toByteArray()));
                    expectedFailure = "command-rejected";
                }
                case "unarmed" -> {
                    denied(write);
                    expectedFailure = "notification-order";
                }
                case "raw-frame" -> {
                    denied(() -> transport.sendMessage(null, DatastoreFixture.update().toByteArray()));
                    expectedFailure = "frame-order";
                }
                case "mismatched-frame" -> {
                    evidence.arm();
                    evidence.acceptNotification(DatastoreFixture.TYPE, DatastoreFixture.NAMESPACE, value);
                    var reordered = value.toBuilder().setJsonValue("{\"beta\":2,\"alpha\":3}").build();
                    denied(() -> transport.sendMessage(null, DatastoreFixture.update(reordered).toByteArray()));
                    expectedFailure = "frame-notification";
                }
                case "delegate-error" -> {
                    evidence.arm();
                    denied(write);
                    expectedFailure = "delegate-error";
                }
                default -> throw new AssertionError("Unknown transport test scenario");
            }

            var report = evidence.report();
            require(report.get("failureStage").getAsString().equals(expectedFailure));
            boolean delegateAttempted = List.of("success", "script-success", "callback-transfer-success", "duplicate", "delegate-error",
                    "ordinary-success", "ordinary-duplicate").contains(scenario);
            boolean delegateReturned = List.of("success", "script-success", "callback-transfer-success", "duplicate",
                    "ordinary-success", "ordinary-duplicate").contains(scenario);
            require(fake.updateAttempts == (delegateAttempted ? 1 : 0));
            require(report.get("delegateEntered").getAsBoolean() == delegateAttempted
                    && report.get("delegateReturned").getAsBoolean() == delegateReturned);
            if (delegateAttempted) DatastoreFixture.assertUpdate(fake.lastUpdate);
            if (scenario.equals("reordered") || scenario.equals("mismatched-frame")) {
                require(report.get("encoded").getAsBoolean() && report.get("typedEquivalent").getAsBoolean());
                require(!report.get("exactBaseline").getAsBoolean());
                require(report.get("exactNotification").getAsBoolean() == scenario.equals("reordered"));
            }
            require(report.get("uncertain").getAsBoolean() == List.of("duplicate", "delegate-error").contains(scenario));
            require(report.get("callbackTransferReturned").getAsBoolean() == scenario.equals("callback-transfer-success"));
            // The fixed script and callback transfer change the local native store. The direct command probes
            // exercise admission and encoding without inventing a store mutation.
            DatastoreFixture.assertData(new DataStoreManager().toDto().get(5, TimeUnit.SECONDS),
                    !writer || List.of("script-success", "callback-transfer-success", "ordinary-success", "ordinary-duplicate").contains(scenario));
        } finally {
            StageOne.stopping.countDown();
            transport.beginClose();
            try { client.close(); }
            finally { transport.finishClose(); }
            EventQueue.invokeAndWait(() -> { NativeLibraryAssets.close(); NativeGameData.clear(); });
            NativeLibraryAssets.awaitVerificationCleanup();
            require(client.getState() == MapToolClient.State.Closed && !client.getConnection().isAlive() && !fake.peer.isAlive());
        }
        require(transport.complete() == List.of("success", "script-success", "callback-transfer-success", "ordinary-success",
                "ordinary-observer", "ordinary-duplicate").contains(scenario));
    }

    private static Message roster(String name) {
        return Message.newBuilder().setPlayerConnectedMsg(PlayerConnectedMsg.newBuilder()
                .setPlayer(PlayerDto.newBuilder().setName(name).setRole("GM"))).build();
    }

    private static final class FakeDelegate {
        private final NativeConnectedTransportTests.ScriptedConnection peer;
        private final boolean failWrite;
        private volatile boolean application;
        private int updateAttempts;
        private byte[] lastUpdate;

        FakeDelegate(String name, ConnectionSuccessfulMsg success, boolean failWrite) {
            peer = new NativeConnectedTransportTests.ScriptedConnection(name, success);
            this.failWrite = failWrite;
        }

        Connection connection() {
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                    (proxy, method, args) -> {
                        if (application && method.getName().equals("sendMessage") && args != null && args.length == 2
                                && args[1] instanceof byte[] frame && Message.parseFrom(frame).hasUpdateDataMsg()) {
                            updateAttempts++;
                            lastUpdate = frame.clone();
                            if (failWrite) throw new IllegalStateException("Synthetic delegate rejected");
                        }
                        try { return method.invoke(peer, args); }
                        catch (InvocationTargetException error) { throw error.getCause(); }
                    });
        }
    }

    private static void denied(Runnable write) {
        try { write.run(); }
        catch (IllegalStateException expected) { return; }
        throw new AssertionError("Unexpected datastore transport admission");
    }

    private static void deniedIdentity(Runnable write) {
        try { write.run(); }
        catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("Unexpected datastore library identity admission");
    }

    private static void require(boolean valid) {
        if (!valid) throw new AssertionError("Unexpected datastore transport state");
    }
}
