// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.server.proto.*;

/** Socket-free checks of the actual chase client transport's wire and refresh restrictions. */
public final class IsolatedChaseTransportTests {
    public static void main(String[] args) {
        int exit = 1;
        try {
            check(args.length == 0 && Boolean.getBoolean("maptool.stageOne"));
            IsolatedNetworkGuard.abortClientConnectionAfterChecksForTest();
            var client = new MapToolClient(new LocalPlayer("fixture-transport-test", "synthetic"),
                    connection("fixture-transport-test"));
            MapTool.initializeStageOne(client);
            EventQueue.invokeAndWait(() -> {
                try { run(client); }
                catch (Exception failure) { throw new IllegalStateException(failure); }
            });
            System.out.println("PASS synthetic pursuit transport restrictions");
            exit = 0;
        } catch (Throwable failure) {
            for (int i = 0; i < 8 && failure.getCause() != null; i++) failure = failure.getCause();
            System.err.println("Synthetic pursuit transport check failed: " + failure.getClass().getSimpleName());
            for (var frame : failure.getStackTrace()) {
                if (frame.getClassName().startsWith("net.rptools.maptool.")) {
                    System.err.println(frame.getClassName() + "." + frame.getMethodName() + ":" + frame.getLineNumber());
                    break;
                }
            }
        }
        System.exit(exit);
    }

    private static void run(MapToolClient client) throws Exception {
        var root = Path.of(System.getProperty("isolated.root"));
        var nativeCampaign = ChaseFixture.createCampaign();
        client.setCampaign(nativeCampaign);
        var campaign = nativeCampaign.toDto();
        var baseline = campaign.getZones(0);
        var writerPath = root.resolve("chase-transport-writer.jsonl");
        var writer = transport(IsolatedFixtureTransport.WRITER, writerPath, campaign);
        var policy = ServerPolicyDto.newBuilder().setUsingAstarPathfinding(true).setVblBlocksMove(false);
        check(writer.validServerPolicy(policy.setMovementMetric(WalkerMetricDto.ONE_TWO_ONE).build()));
        check(!writer.validServerPolicy(policy.setVblBlocksMove(true).build()));
        policy.setVblBlocksMove(false);
        check(!writer.validServerPolicy(policy.setMovementMetric(WalkerMetricDto.NO_DIAGONALS).build()));
        var first = ChaseFixture.envelope(baseline, 1);
        rejected(() -> send(writer, first)); // No first authoritative read.
        send(writer, writer.read);
        rejected(() -> send(writer, first)); // Pending read.
        check(writer.validIncomingScenarioMessage(zoneMessage(baseline)));

        for (int step = 1; step <= ChaseFixture.OPERATION_COUNT; step++) {
            var frame = ChaseFixture.envelope(baseline, step);
            var wrongFrame = ChaseFixture.envelope(baseline, step == 1 ? 2 : step - 1);
            rejected(() -> send(writer, wrongFrame));
            rejected(() -> writer.checkOutgoingApplication(wrongFrame.toByteArray(), frame));
            send(writer, frame);
            check(writer.wireWrites() == step && writer.verified() == step - 1);
            rejected(() -> send(writer, frame)); // Already dispatched; not yet verified.
            if (frame.hasUpdateInitiativeMsg()) {
                check(writer.validIncomingScenarioMessage(frame));
                check(!writer.validIncomingScenarioMessage(frame)); // Replay.
            }
            send(writer, writer.read);
            var expected = ChaseFixture.expectedZone(baseline, step);
            check(writer.validIncomingScenarioMessage(zoneMessage(expected)));
            check(writer.verified() == step && writer.movementWrites() == (step + 1) / 2
                    && writer.initiativeWrites() == step / 2 && Files.readAllLines(writerPath).size() == step + 1);
        }
        check(!writer.validIncomingScenarioMessage(zoneMessage(writer.finalZone())));
        rejected(() -> send(writer, first));

        var finalCampaign = campaign.toBuilder().setZones(0, writer.finalZone()).build();
        var observer = transport(IsolatedFixtureTransport.OBSERVER, root.resolve("chase-transport-observer.jsonl"),
                finalCampaign);
        client.setCampaign(Campaign.fromDto(finalCampaign));
        rejected(() -> send(observer, first));
        send(observer, observer.read);
        check(observer.validIncomingScenarioMessage(zoneMessage(writer.finalZone())));
        rejected(() -> send(observer, observer.read));
        rejected(() -> send(observer, first));
        StageOne.stopping.countDown();
        writer.close();
        observer.close();
        check(writer.complete() && observer.complete());
    }

    private static IsolatedChaseTransport transport(String username, Path path, CampaignDto campaign)
            throws Exception {
        var report = new IsolatedEncounterClient.Report(path, username.equals(IsolatedFixtureTransport.WRITER));
        var transport = new IsolatedChaseTransport(connection(username), username, report);
        transport.acceptCampaign(campaign);
        transport.initialCampaign = campaign;
        return transport;
    }

    private static void send(IsolatedChaseTransport transport, Message frame) {
        transport.checkOutgoingApplication(frame.toByteArray(), frame);
    }

    private static Message zoneMessage(ZoneDto zone) {
        return Message.newBuilder().setPutZoneMsg(PutZoneMsg.newBuilder().setZone(zone)).build();
    }

    private static Connection connection(String username) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getId" -> username;
                    case "isAlive" -> false;
                    case "getError", "addMessageHandler", "removeMessageHandler", "addDisconnectHandler",
                            "removeDisconnectHandler", "addActivityListener", "removeActivityListener" -> null;
                    default -> throw new AssertionError("Unexpected transport action");
                });
    }

    private static void rejected(Runnable operation) {
        try { operation.run(); }
        catch (IllegalStateException expected) { return; }
        throw new AssertionError("Unexpected chase transport acceptance");
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected chase transport state");
    }
}
