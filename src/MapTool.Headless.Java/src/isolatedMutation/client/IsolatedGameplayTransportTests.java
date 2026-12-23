// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonParser;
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

/** Socket-free checks of the actual application-level transport restrictions. */
public final class IsolatedGameplayTransportTests {
    public static void main(String[] args) {
        int exit = 1;
        try {
            check(args.length == 0 && Boolean.getBoolean("maptool.stageOne"));
            IsolatedNetworkGuard.abortClientConnectionAfterChecksForTest();
            var client = new MapToolClient(new LocalPlayer("fixture-transport-test", "synthetic"),
                    connection("fixture-transport-test"));
            MapTool.initializeStageOne(client);
            EventQueue.invokeAndWait(() -> {
                try {
                    run(client);
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            });
            System.out.println("PASS synthetic gameplay transport restrictions");
            exit = 0;
        } catch (Throwable failure) {
            // Never emit exception text, which might include a native payload.
            for (int i = 0; i < 8 && failure.getCause() != null; i++) failure = failure.getCause();
            System.err.println("Synthetic gameplay transport check failed: " + failure.getClass().getSimpleName());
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
        Path root = Path.of(System.getProperty("isolated.root"));
        var nativeCampaign = VanillaFixture.createCampaign();
        client.setCampaign(nativeCampaign);
        var campaign = nativeCampaign.toDto();
        var baseline = campaign.getZones(0);
        var finalZone = GameplayFixture.expectedZone(baseline, 5);
        var writerPath = root.resolve("gameplay-transport-writer.jsonl");
        var writerReport = new IsolatedEncounterClient.Report(writerPath, true);
        var writer = transport(IsolatedFixtureTransport.WRITER, writerReport, campaign);
        var identityReport = new IsolatedEncounterClient.Report(root.resolve("gameplay-transport-identity.jsonl"), true);
        rejected(() -> new IsolatedGameplayTransport(connection(IsolatedFixtureTransport.OBSERVER),
                IsolatedFixtureTransport.WRITER, identityReport));
        check(!writer.complete());
        var first = GameplayFixture.envelope(baseline, 1);
        var second = GameplayFixture.envelope(baseline, 2);

        rejected(() -> writer.checkOutgoingApplication(first)); // Before first authoritative read.
        rejected(() -> writer.checkOutgoingApplication(Message.newBuilder().setGetZoneMsg(
                GetZoneMsg.newBuilder().setZoneGuid(VanillaFixture.SECOND_ID)).build()));
        writer.checkOutgoingApplication(writer.read);
        rejected(() -> writer.checkOutgoingApplication(writer.read));
        rejected(() -> writer.checkOutgoingApplication(first)); // A read is outstanding.
        check(writer.validIncomingScenarioMessage(zoneMessage(baseline)));
        rejected(() -> writer.checkOutgoingApplication(second));
        rejected(() -> writer.checkOutgoingApplication(first.toBuilder().setPutTokenMsg(
                first.getPutTokenMsg().toBuilder().setZoneGuid(VanillaFixture.SECOND_ID)).build()));
        rejected(() -> writer.checkOutgoingApplication(first.toBuilder().setPutTokenMsg(
                first.getPutTokenMsg().toBuilder().setToken(first.getPutTokenMsg().getToken().toBuilder()
                        .setId(VanillaFixture.SECOND_ID))).build()));

        writer.checkOutgoingApplication(first);
        check(writer.wireWrites() == 1 && writer.verified() == 0);
        read(writer, GameplayFixture.expectedZone(baseline, 1));
        // Even a confirmed intermediate frame cannot permit the next operation,
        // produce a verification record, or count as completed callback authority.
        check(writer.verified() == 0 && Files.readAllLines(writerPath).size() == 1);
        rejected(() -> writer.checkOutgoingApplication(GameplayFixture.envelope(baseline, 3)));
        writer.checkOutgoingApplication(second);
        rejected(() -> writer.checkOutgoingApplication(second));
        read(writer, GameplayFixture.expectedZone(baseline, 1)); // Queued second write.
        check(Files.readAllLines(writerPath).size() == 1);
        read(writer, GameplayFixture.expectedZone(baseline, 2));
        check(writer.verified() == 2);
        audit(writerPath, 1, 2, 0, 2, GameplayFixture.expectedZone(baseline, 2));

        for (int frame = 3; frame <= 5; frame++) {
            writer.checkOutgoingApplication(GameplayFixture.envelope(baseline, frame));
            if (frame < 5) {
                var premature = GameplayFixture.envelope(baseline, frame + 1);
                rejected(() -> writer.checkOutgoingApplication(premature));
            } else {
                var initiative = GameplayFixture.envelope(baseline, frame);
                check(!writer.validIncomingScenarioMessage(initiative.toBuilder().setUpdateInitiativeMsg(
                        initiative.getUpdateInitiativeMsg().toBuilder().setList(
                                initiative.getUpdateInitiativeMsg().getList().toBuilder().setCurrent(0))).build()));
                check(writer.validIncomingScenarioMessage(initiative));
                check(!writer.validIncomingScenarioMessage(initiative)); // Duplicate broadcast.
            }
            read(writer, GameplayFixture.expectedZone(baseline, frame));
            check(writer.verified() == frame);
            audit(writerPath, frame - 1, Math.min(frame, 4), frame == 5 ? 1 : 0, frame,
                    GameplayFixture.expectedZone(baseline, frame));
        }
        check(!writer.validIncomingScenarioMessage(zoneMessage(finalZone))); // Unsolicited authoritative read.
        rejected(() -> writer.checkOutgoingApplication(first));
        check(!writer.complete());

        // An observer has no write authority and binds the exact final campaign,
        // including exposure identities and all unrelated fields.
        var observerPath = root.resolve("gameplay-transport-observer.jsonl");
        var observerReport = new IsolatedEncounterClient.Report(observerPath, false);
        var observer = transport(IsolatedFixtureTransport.OBSERVER, observerReport,
                campaign.toBuilder().setZones(0, finalZone).build());
        client.setCampaign(Campaign.fromDto(campaign.toBuilder().setZones(0, finalZone).build()));
        rejected(() -> observer.checkOutgoingApplication(first));
        read(observer, finalZone);
        rejected(() -> observer.checkOutgoingApplication(observer.read));
        rejected(() -> observer.checkOutgoingApplication(first));

        // The normal callback dispatches both writes before asking for verification.
        // A read may return the pre-move state while those writes queue on the host.
        var burstPath = root.resolve("gameplay-transport-burst.jsonl");
        var burst = transport(IsolatedFixtureTransport.WRITER,
                new IsolatedEncounterClient.Report(burstPath, true), campaign);
        client.setCampaign(Campaign.fromDto(campaign));
        read(burst, baseline);
        burst.checkOutgoingApplication(first);
        burst.checkOutgoingApplication(second);
        read(burst, baseline);
        check(Files.readAllLines(burstPath).size() == 1);
        read(burst, GameplayFixture.expectedZone(baseline, 2));
        audit(burstPath, 1, 2, 0, 2, GameplayFixture.expectedZone(baseline, 2));

        // A separate failed first operation must audit the possible dispatch as
        // uncertain even if only its first frame has a matching authoritative read.
        var incompletePath = root.resolve("gameplay-transport-incomplete.jsonl");
        var incompleteReport = new IsolatedEncounterClient.Report(incompletePath, true);
        var incomplete = transport(IsolatedFixtureTransport.WRITER, incompleteReport, campaign);
        client.setCampaign(Campaign.fromDto(campaign));
        read(incomplete, baseline);
        incomplete.checkOutgoingApplication(first);
        read(incomplete, GameplayFixture.expectedZone(baseline, 1));
        incomplete.checkOutgoingApplication(incomplete.read);
        check(!incomplete.validIncomingScenarioMessage(zoneMessage(baseline))); // Regressed authoritative state.
        incompleteReport.failure("rejected", null);
        var failure = JsonParser.parseString(Files.readAllLines(incompletePath).getLast()).getAsJsonObject();
        check(failure.get("uncertain").getAsBoolean() && failure.get("wireWrites").getAsInt() == 1);
        check(!incomplete.complete());

        StageOne.stopping.countDown();
        writer.close();
        observer.close();
        incomplete.close();
        burst.close();
        check(writer.complete() && observer.complete() && !incomplete.complete());
    }

    private static IsolatedGameplayTransport transport(String username, IsolatedEncounterClient.Report report,
                                                       CampaignDto campaign) throws Exception {
        var result = new IsolatedGameplayTransport(connection(username), username, report);
        result.acceptCampaign(campaign);
        result.initialCampaign = campaign;
        return result;
    }

    private static Message zoneMessage(ZoneDto zone) {
        return Message.newBuilder().setPutZoneMsg(PutZoneMsg.newBuilder().setZone(zone)).build();
    }

    private static void read(IsolatedGameplayTransport transport, ZoneDto zone) throws Exception {
        transport.checkOutgoingApplication(transport.read);
        check(transport.validIncomingScenarioMessage(zoneMessage(zone)));
    }

    private static void audit(Path report, int step, int movement, int initiative, int frames, ZoneDto zone)
            throws Exception {
        var records = Files.readAllLines(report);
        check(records.size() == step + 1);
        var record = JsonParser.parseString(records.getLast()).getAsJsonObject();
        check(record.get("type").getAsString().equals("verified") && record.get("step").getAsInt() == step
                && record.get("movementWrites").getAsInt() == movement
                && record.get("initiativeWrites").getAsInt() == initiative
                && record.get("wireWrites").getAsInt() == frames
                && record.get("zoneSha256").getAsString().equals(VanillaFixture.zoneSha256(zone)));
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
        throw new AssertionError("Unexpected transport acceptance");
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected transport state");
    }
}
