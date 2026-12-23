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

/** Socket-free checks of exact grouped writes and complete authoritative readback boundaries. */
public final class IsolatedFrameworkPursuitTransportTests {
    public static void main(String[] args) {
        int exit = 1;
        try {
            check(args.length == 0 && Boolean.getBoolean("maptool.stageOne"));
            IsolatedNetworkGuard.abortClientConnectionAfterChecksForTest();
            var client = new MapToolClient(new LocalPlayer("framework-transport-test", "synthetic"),
                    connection("framework-transport-test"));
            MapTool.initializeStageOne(client);
            EventQueue.invokeAndWait(() -> {
                try { run(client); }
                catch (Exception failure) { throw new IllegalStateException(failure); }
            });
            System.out.println("PASS synthetic framework pursuit transport restrictions");
            exit = 0;
        } catch (Throwable failure) {
            for (int i = 0; i < 8 && failure.getCause() != null; i++) failure = failure.getCause();
            System.err.println("Framework pursuit transport check failed: " + failure.getClass().getSimpleName());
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
        var writerPath = root.resolve("framework-transport-writer.jsonl");
        var writer = transport(IsolatedFixtureTransport.WRITER, writerPath, campaign);
        var policy = ServerPolicyDto.newBuilder().setUsingAstarPathfinding(true).setVblBlocksMove(false);
        check(writer.validServerPolicy(policy.setMovementMetric(WalkerMetricDto.ONE_TWO_ONE).build()));
        check(!writer.validServerPolicy(policy.setVblBlocksMove(true).build()));
        var first = FrameworkPursuitFixture.envelope(baseline, 1);
        rejected(() -> send(writer, first));
        send(writer, writer.read);
        rejected(() -> send(writer, first));
        check(writer.validIncomingScenarioMessage(zoneMessage(baseline)));

        int completed = 0;
        for (int frame = 1; frame <= FrameworkPursuitFixture.FRAME_COUNT; frame++) {
            var expected = FrameworkPursuitFixture.envelope(baseline, frame);
            var wrong = FrameworkPursuitFixture.envelope(baseline, frame == 1 ? 2 : frame - 1);
            rejected(() -> send(writer, wrong));
            rejected(() -> writer.checkOutgoingApplication(wrong.toByteArray(), expected));
            if (expected.hasUpdateTokenPropertyMsg()) {
                var delta = expected.getUpdateTokenPropertyMsg();
                var changed = expected.toBuilder().setUpdateTokenPropertyMsg(delta.toBuilder()
                        .setTokenGuid(ChaseFixture.ACTOR_IDS.getFirst().equals(delta.getTokenGuid())
                                ? ChaseFixture.ACTOR_IDS.getLast() : ChaseFixture.ACTOR_IDS.getFirst())).build();
                var wrongMap = expected.toBuilder().setUpdateTokenPropertyMsg(delta.toBuilder()
                        .setZoneGuid(VanillaFixture.CAMPAIGN_ID)).build();
                var wrongValue = expected.toBuilder().setUpdateTokenPropertyMsg(delta.toBuilder()
                        .setValues(1, TokenPropertyValueDto.newBuilder().setBoolValue(false))).build();
                rejected(() -> send(writer, changed));
                rejected(() -> send(writer, wrongMap));
                rejected(() -> send(writer, wrongValue));
                // Initiative cannot precede the fixed incoming actor effect.
                var next = FrameworkPursuitFixture.envelope(baseline, frame + 1);
                rejected(() -> send(writer, next));
            }
            send(writer, expected);
            check(writer.wireWrites() == frame && writer.verified() == FrameworkPursuitFixture.framesAfterStep(completed));
            rejected(() -> send(writer, expected));
            if (expected.hasUpdateInitiativeMsg()) {
                check(writer.validIncomingScenarioMessage(expected));
                check(!writer.validIncomingScenarioMessage(expected));
            }
            if (expected.hasUpdateTokenPropertyMsg()) check(!writer.validIncomingScenarioMessage(expected));
            send(writer, writer.read);
            var zone = FrameworkPursuitFixture.expectedZone(baseline, frame);
            check(writer.validIncomingScenarioMessage(zoneMessage(zone)));
            if (!expected.hasUpdateTokenPropertyMsg()) completed++;
            check(writer.verified() == FrameworkPursuitFixture.framesAfterStep(completed)
                    && writer.initiativeWrites() == frame / 3 && writer.movementWrites() == (frame + 2) / 3
                    && writer.deltaWrites() == (frame + 1) / 3 && Files.readAllLines(writerPath).size() == completed + 1);
            // A partial read certifies only the prefix. The following group cannot start.
            if (expected.hasUpdateTokenPropertyMsg() && frame + 2 <= FrameworkPursuitFixture.FRAME_COUNT) {
                var followingMove = FrameworkPursuitFixture.envelope(baseline, frame + 2);
                rejected(() -> send(writer, followingMove));
            }
        }
        check(!writer.validIncomingScenarioMessage(zoneMessage(writer.finalZone())));
        rejected(() -> send(writer, first));

        var finalCampaign = campaign.toBuilder().setZones(0, writer.finalZone()).build();
        var observer = transport(IsolatedFixtureTransport.OBSERVER, root.resolve("framework-transport-observer.jsonl"),
                finalCampaign);
        client.setCampaign(Campaign.fromDto(finalCampaign));
        var anyDelta = FrameworkPursuitFixture.envelope(baseline, 2);
        rejected(() -> send(observer, anyDelta));
        send(observer, observer.read);
        check(observer.validIncomingScenarioMessage(zoneMessage(writer.finalZone())));
        rejected(() -> send(observer, observer.read));
        rejected(() -> send(observer, anyDelta));
        check(observer.wireWrites() == 0 && observer.deltaWrites() == 0);
        StageOne.stopping.countDown();
        writer.close();
        observer.close();
        check(writer.complete() && observer.complete());
    }

    private static IsolatedFrameworkPursuitTransport transport(String username, Path path, CampaignDto campaign)
            throws Exception {
        var report = new IsolatedEncounterClient.Report(path, username.equals(IsolatedFixtureTransport.WRITER));
        var transport = new IsolatedFrameworkPursuitTransport(connection(username), username, report);
        transport.acceptCampaign(campaign);
        transport.initialCampaign = campaign;
        return transport;
    }

    private static void send(IsolatedFrameworkPursuitTransport transport, Message frame) {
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
        throw new AssertionError("Unexpected framework pursuit transport acceptance");
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected framework pursuit transport state");
    }
}
