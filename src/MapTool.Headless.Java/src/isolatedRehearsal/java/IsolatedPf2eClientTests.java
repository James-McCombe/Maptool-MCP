// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.ByteString;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.EventQueue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.gamedata.proto.GameDataDto;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.proto.AddOnLibraryDto;
import net.rptools.maptool.model.library.proto.AddOnLibraryListDto;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.server.proto.*;

/** Offline admission tests; application and handshake traffic use an in-memory connection. */
public final class IsolatedPf2eClientTests {
    private static final String OWNER = "codex-host-12345678-1234-1234-1234-123456789abc";
    private static final String USER = IsolatedPf2eClient.USERNAME;
    private static final NativeAddOns.Reference REFERENCE = NativeProbeLibrary.reference();

    public static void main(String[] args) {
        try {
            check(args.length <= 1, "Optional scenario name");
            String scenario = args.length == 0 ? "pure" : args[0];
            pureChecks();
            if (scenario.startsWith("runner-")) runRunner(scenario);
            else if (!scenario.equals("pure")) run(scenario);
            System.out.println("PASS IsolatedPf2eClient " + scenario);
            System.exit(0);
        } catch (Throwable error) {
            error.printStackTrace();
            System.exit(1);
        }
    }

    private static void pureChecks() throws Exception {
        Pf2eWriteEvidenceTests.run();
        var digest = "a".repeat(64);
        var root = Path.of(System.getProperty("isolated.root", ".")).toAbsolutePath().normalize();
        var report = root.resolve("never-created-test-client.jsonl");
        var args = new String[]{"23456", report.toString(), digest, OWNER, digest};
        var request = IsolatedPf2eClient.request(args, root, "23456");
        check(request.port() == 23456 && request.hostName().equals(OWNER), "Strict request accepted");
        rejects(() -> IsolatedPf2eClient.request(args, root, "23457"));
        String[] wrongTarget = args.clone();
        wrongTarget[1] = root.resolve("subdir").resolve("client.jsonl").toString();
        rejects(() -> IsolatedPf2eClient.request(wrongTarget, root, "23456"));
        check(IsolatedPf2eClient.readyReport(request, digest, digest, null).get("archiveVerified").getAsBoolean(),
                "Ready evidence contains verified archive");
        rejects(() -> IsolatedPf2eClient.readyReport(request, "bad", digest, null));
        check(IsolatedPf2eClient.stoppedReport().get("clientClosed").getAsBoolean(), "Stop evidence contains disconnect");
        var runnerArgs = new String[]{args[0], args[1], args[2], args[3],
                NativeConnectedFixtureClient.PF2E_ARCHIVE_SHA256, IsolatedPf2eClient.ORDINARY_MODE};
        var runnerRequest = IsolatedPf2eClient.request(runnerArgs, root, "23456");
        check(runnerRequest.ordinary() && !request.ordinary() && !runnerRequest.ordinaryObserver(), "Ordinary mode explicit and separate");
        var flagValue = GameDataValueDto.newBuilder().setName("internal:needsInit").setBooleanValue(false).build();
        var property = GameDataValueDto.newBuilder().setName("test-value").setStringValue("fixture").build();
        var nativeData = DataStoreDto.newBuilder().setDataStoreType("default").addData(GameDataDto.newBuilder()
                .setType("addon:").setNamespace(IsolatedPf2eClient.REFERENCE.namespace()).addValues(flagValue)
                .addValues(property)).build();
        check(IsolatedPf2eClient.readyReport(runnerRequest, digest, digest, nativeData).get("username").getAsString()
                .equals(NativeConnectedFixtureClient.PF2E_RUNNER), "Runner evidence preserves fixed username");
        rejects(() -> IsolatedPf2eClient.readyReport(runnerRequest, digest, digest, null));
        check(IsolatedPf2eClient.ordinaryStoppedReport().get("verified").getAsBoolean(),
                "Runner stop evidence includes verified effects");
        runnerArgs[4] = digest;
        rejects(() -> IsolatedPf2eClient.request(runnerArgs, root, "23456"));
        runnerArgs[4] = NativeConnectedFixtureClient.PF2E_ARCHIVE_SHA256;
        runnerArgs[5] = IsolatedPf2eClient.ORDINARY_OBSERVER_MODE;
        var observerRequest = IsolatedPf2eClient.request(runnerArgs, root, "23456");
        check(observerRequest.ordinaryObserver() && !observerRequest.ordinary() && !request.ordinaryObserver(),
                "Fresh ordinary observer remains distinct from the runner and earlier passive mode");
        var observerReport = IsolatedPf2eClient.readyReport(observerRequest, digest, digest, nativeData);
        check(observerReport.get("username").getAsString().equals(USER)
                        && observerReport.get("wireGameDataSha256").getAsString().equals(digest)
                        && observerReport.get("nativeGameDataSha256").getAsString()
                            .equals(IsolatedPf2eWrites.normalizedDigest(nativeData)),
                "Fresh observer reports both actual native and exact wire fingerprints");
        var reordered = nativeData.toBuilder().setData(0, nativeData.getData(0).toBuilder().clearValues()
                .addValues(property).addValues(flagValue)).build();
        var reorderedReport = IsolatedPf2eClient.readyReport(observerRequest, digest, digest, reordered);
        check(reorderedReport.equals(observerReport), "Native datastore enumeration order is irrelevant to observer evidence");
        var changed = nativeData.toBuilder().setData(0, nativeData.getData(0).toBuilder().setValues(1,
                property.toBuilder().setStringValue("changed"))).build();
        check(!IsolatedPf2eClient.readyReport(observerRequest, digest, digest, changed).equals(observerReport),
                "Changed imported data produces different observer evidence");
        rejects(() -> IsolatedPf2eClient.readyReport(observerRequest, digest, digest, null));
        runnerArgs[4] = digest;
        rejects(() -> IsolatedPf2eClient.request(runnerArgs, root, "23456"));
        runnerArgs[4] = NativeConnectedFixtureClient.PF2E_ARCHIVE_SHA256;
        runnerArgs[5] = "unexpected";
        rejects(() -> IsolatedPf2eClient.request(runnerArgs, root, "23456"));
        connectionFailureChecks(report);
        terminalTimeoutReport(root.resolve("timeout-test-" + UUID.randomUUID() + ".jsonl"));
        var flag = GameDataValueDto.newBuilder().setName("internal:needsInit");
        var ordinary = data(flag.setBooleanValue(false).build());
        check(NativeConnectedFixtureClient.ordinaryData(ordinary, REFERENCE.namespace()), "Authentic false flag accepted");
        check(!NativeConnectedFixtureClient.ordinaryData(data(flag.setBooleanValue(true).build()), REFERENCE.namespace()),
                "True ordinary flag rejected");
        check(!NativeConnectedFixtureClient.ordinaryData(data(flag.setStringValue("false").build()), REFERENCE.namespace()),
                "String false rejected");
        check(!NativeConnectedFixtureClient.ordinaryData(data(), REFERENCE.namespace()), "Absent flag rejected");
        check(!NativeConnectedFixtureClient.ordinaryData(data(flag.setBooleanValue(false).build(), flag.build()), REFERENCE.namespace()),
                "Duplicate flag rejected");
    }

    private static void terminalTimeoutReport(Path path) throws Exception {
        var report = new IsolatedPf2eClient.Report(path);
        try {
            var ready = new JsonObject();
            ready.addProperty("status", "ready");
            report.write(ready);
            report.failure("timeout");
            report.failure("outbound"); // Later cleanup or outer catch cannot replace the first failure.
            report.failure("timeout");  // The process watchdog cannot append another terminal report.
            var records = Files.readAllLines(path, StandardCharsets.UTF_8);
            check(records.size() == 2, "One terminal timeout record");
            var failure = JsonParser.parseString(records.get(1)).getAsJsonObject();
            check(failure.get("status").getAsString().equals("failed")
                    && failure.get("category").getAsString().equals("timeout"), "Original timeout retained");
        } finally {
            Files.deleteIfExists(path);
        }
    }

    private static void runRunner(String scenario) throws Exception {
        check(List.of("runner-before-grant", "runner-raw-write", "runner-unprepared-grant").contains(scenario),
                "Known ordinary runner scenario");
        String user = NativeConnectedFixtureClient.PF2E_RUNNER;
        var identity = NativeConnectedFixtureClient.PF2E_REFERENCE;
        var campaign = new Campaign().toDto();
        String campaignDigest = NativeConnectedFixtureClient.sha256(campaign.getId().getBytes(StandardCharsets.UTF_8));
        String archiveDigest = NativeConnectedFixtureClient.PF2E_ARCHIVE_SHA256;
        var profile = new NativeConnectedFixtureClient.PassiveFixture(identity, campaignDigest, archiveDigest);
        var value = GameDataValueDto.newBuilder().setName("image_dict").setJsonValue("{}").build();
        var store = DataStoreDto.newBuilder().setDataStoreType("default").addData(GameDataDto.newBuilder()
                .setType("addon:").setNamespace(identity.namespace())
                .addValues(GameDataValueDto.newBuilder().setName("internal:needsInit").setBooleanValue(false))).build();
        var libraries = AddOnLibraryListDto.newBuilder().addLibraries(AddOnLibraryListDto.AddOnLibraryEntryDto.newBuilder()
                .setMd5Hash(identity.assetKey()).setDetails(AddOnLibraryDto.newBuilder()
                        .setNamespace(identity.namespace()).setVersion(identity.version())));
        var success = ConnectionSuccessfulMsg.newBuilder().setRoleDto(RoleDto.GM)
                .setAddOnLibraryListDto(libraries).setGameDataDto(store).build();
        var transport = new NativeConnectedTransportTests.ScriptedConnection(user, success);
        var effects = new Pf2eEffects();
        var fixture = scenario.equals("runner-raw-write")
                ? new NativeConnectedFixtureClient.ConnectedRehearsal(profile, effects,
                        frame -> { throw new AssertionError("Unauthorized frame crossed command gate"); },
                        (stage, property) -> { throw new AssertionError("Unauthorized raw frame acquired write evidence"); })
                : new NativeConnectedFixtureClient.ConnectedRehearsal(profile, effects,
                        frame -> { throw new AssertionError("Unauthorized frame crossed command gate"); });
        var client = new NativeConnectedFixtureClient(new LocalPlayer(user, NativeConnectedTransportTests.TEST_PASSWORD),
                transport, OWNER, fixture);
        MapTool.initializeStageOne(client);
        try {
            client.start();
            check(transport.awaitHandshake(), "Runner native handshake settled");
            transport.deliver(roster(OWNER, "GM"));
            transport.deliver(roster(user, "GM"));
            transport.deliver(roster(user, "GM"));
            transport.deliver(Message.newBuilder().setSetCampaignMsg(SetCampaignMsg.newBuilder()
                    .setCampaign(campaign)).build());
            EventQueue.invokeAndWait(() -> check(client.clean() && client.rosterMatches()
                    && client.rehearsalCampaignMatches() && !client.rehearsalGranted(), "Runner remains passive"));
            switch (scenario) {
                case "runner-before-grant" ->
                    rejects(() -> client.getServerCommand().updateData("addon:", identity.namespace(), value));
                case "runner-raw-write" ->
                    rejects(() -> client.getConnection().sendMessage(Message.newBuilder().setUpdateDataMsg(
                            UpdateDataMsg.newBuilder().setType("addon:").setNamespace(identity.namespace())
                                    .setValue(value)).build()));
                case "runner-unprepared-grant" ->
                    EventQueue.invokeAndWait(() -> {
                        rejects(() -> NativeExecution.authorizeConnectedRehearsal(client, campaign.getId()));
                        check(!client.rehearsalGranted(), "Unprepared runner cannot obtain grant");
                        rejects(() -> client.beforeWrite("addon:", identity.namespace(), value.getName()));
                    });
                default -> throw new AssertionError("Unknown runner scenario");
            }
            check(!client.clean() && client.rehearsalWrites() == 0, "Unauthorized writes permanently reject runner");
            check(transport.applicationMessages().stream().noneMatch(
                    operation -> operation == Message.MessageTypeCase.UPDATE_DATA_MSG), "No native data frame crossed guard");
        } finally {
            client.close();
            EventQueue.invokeAndWait(NativeLibraryAssets::close);
            NativeLibraryAssets.awaitVerificationCleanup();
        }
    }

    private static void connectionFailureChecks(Path reportPath) {
        // Synthetic traces exercise diagnostics without a socket, native authentication or a report file.
        var rejected = new SecurityException("synthetic-private-message");
        rejected.setStackTrace(new StackTraceElement[]{
                frame("synthetic.private.unapproved", "synthetic-private-method", 19),
                frame("net.rptools.maptool.headless.IsolatedNetworkGuard", "checkConnect", 42),
                frame("net.rptools.clientserver.simple.connection.SocketConnection", "open", 65)});
        var failure = new java.io.IOException("synthetic-private-wrapper", rejected);
        failure.setStackTrace(new StackTraceElement[]{
                frame("net.rptools.maptool.client.MapToolConnection", "start", 96)});
        check(IsolatedPf2eClient.startSubphase(failure).equals("socket-open"), "Socket open inferred from cause");

        var report = new IsolatedPf2eClient.Report(reportPath);
        report.connectionFailure(IsolatedPf2eClient.startSubphase(failure), failure, null);
        var primary = report.failureRecord("native-connect", "rejected").getAsJsonObject("connectionFailure");
        check(primary.get("subphase").getAsString().equals("socket-open")
                        && primary.get("exceptionType").getAsString().equals("IOException")
                        && primary.get("frame").getAsString().equals("MapToolConnection.start")
                        && primary.get("line").getAsInt() == 96, "Original failure identified");
        var cause = primary.getAsJsonObject("cause");
        check(cause.get("exceptionType").getAsString().equals("SecurityException")
                        && cause.get("frame").getAsString().equals("IsolatedNetworkGuard.checkConnect")
                        && cause.get("line").getAsInt() == 42, "First allowlisted guard frame and line preserved");

        var cleanup = new IllegalStateException("synthetic-private-cleanup");
        cleanup.setStackTrace(new StackTraceElement[]{
                frame("net.rptools.maptool.headless.IsolatedNetworkGuard", "closeClientAccess", 121)});
        report.connectionFailure("guard-close", cleanup, "disconnect");
        report.connectionCleanupFailure("client-cleanup", new IllegalStateException("synthetic-private-later"));
        var result = report.failureRecord("native-connect", "disconnect-before-close");
        check(result.get("category").getAsString().equals("rejected")
                        && result.getAsJsonObject("connectionFailure").equals(primary),
                "Cleanup cannot overwrite original category or exception");
        check(result.getAsJsonObject("cleanupFailure").get("subphase").getAsString().equals("guard-close"),
                "First cleanup failure retained separately");
        check(!result.toString().contains("synthetic"), "Messages, arbitrary frames and source file names omitted");

        var handshake = new SecurityException("synthetic-private-handshake");
        handshake.setStackTrace(new StackTraceElement[]{
                frame("net.rptools.maptool.headless.IsolatedNetworkGuard", "checkPermission", 62),
                frame("net.rptools.maptool.server.ClientHandshake", "startHandshakeInternal", 136)});
        check(IsolatedPf2eClient.startSubphase(handshake).equals("handshake-start"), "Handshake start inferred from trace");

        var unknown = new RuntimeException("synthetic-private-unknown") {};
        unknown.setStackTrace(new StackTraceElement[]{
                frame("synthetic.private.IsolatedNetworkGuard", "checkConnect", 17)});
        check(IsolatedPf2eClient.startSubphase(unknown).equals("client-start"), "Unknown start has conservative subphase");
        var unknownReport = new IsolatedPf2eClient.Report(reportPath);
        unknownReport.connectionFailure("guard-arm", unknown, "outbound");
        var unknownEvidence = unknownReport.failureRecord("native-connect", "rejected").getAsJsonObject("connectionFailure");
        check(unknownEvidence.get("exceptionType").getAsString().equals("unknown")
                        && unknownEvidence.get("frame").getAsString().equals("unknown")
                        && unknownEvidence.get("line").getAsInt() == 0
                        && !unknownEvidence.has("cause") && !unknownEvidence.toString().contains("synthetic"),
                "Unapproved type, class name and trace details omitted");
        var cleanupOnly = new IsolatedPf2eClient.Report(reportPath);
        cleanupOnly.connectionFailure("guard-close", cleanup, null);
        check(!cleanupOnly.failureRecord("native-connect", "rejected").has("cleanupFailure"),
                "Guard closure itself is primary when native start succeeded");
        var other = new IsolatedPf2eClient.Report(reportPath);
        other.connectionCleanupFailure("runtime-cleanup", cleanup);
        check(other.failureRecord("archive-transfer", "timeout").size() == 3,
                "Other failures keep existing report shape");
    }

    private static StackTraceElement frame(String className, String method, int line) {
        return new StackTraceElement(className, method, "synthetic-private-path", line);
    }

    private static DataStoreDto data(GameDataValueDto... values) {
        return DataStoreDto.newBuilder().setDataStoreType("default").addData(GameDataDto.newBuilder()
                .setType("addon:").setNamespace(REFERENCE.namespace()).addAllValues(List.of(values))).build();
    }

    private static void run(String scenario) throws Exception {
        check(List.of("success", "wrong-campaign", "wrong-roster", "bad-flag", "bad-archive", "raw-write", "local-write",
                "raw-asset", "late-write").contains(scenario), "Known test scenario");
        var archive = NativeProbeLibrary.archive();
        var campaign = new Campaign().toDto();
        var campaignDigest = NativeConnectedFixtureClient.sha256(campaign.getId().getBytes(StandardCharsets.UTF_8));
        var archiveDigest = NativeConnectedFixtureClient.sha256(archive);
        var profile = new NativeConnectedFixtureClient.PassiveFixture(REFERENCE,
                scenario.equals("wrong-campaign") ? "0".repeat(64) : campaignDigest, archiveDigest);
        var flag = GameDataValueDto.newBuilder().setName("internal:needsInit")
                .setBooleanValue(scenario.equals("bad-flag")).build();
        var store = data(flag);
        var libraries = AddOnLibraryListDto.newBuilder().addLibraries(AddOnLibraryListDto.AddOnLibraryEntryDto.newBuilder()
                .setMd5Hash(REFERENCE.assetKey()).setDetails(AddOnLibraryDto.newBuilder()
                        .setNamespace(REFERENCE.namespace()).setVersion(REFERENCE.version())));
        var success = ConnectionSuccessfulMsg.newBuilder().setRoleDto(RoleDto.GM)
                .setAddOnLibraryListDto(libraries).setGameDataDto(store).build();
        var transport = new NativeConnectedTransportTests.ScriptedConnection(USER, success);
        var client = new NativeConnectedFixtureClient(new LocalPlayer(USER, NativeConnectedTransportTests.TEST_PASSWORD),
                transport, OWNER, profile);
        MapTool.initializeStageOne(client);
        try {
            client.start();
            check(transport.awaitHandshake(), "Native handshake settled");
            if (scenario.equals("bad-flag")) {
                check(!client.clean() && transport.applicationMessages().isEmpty(), "Pre-dispatch flag rejection");
                return;
            }
            check(client.clean() && client.getState() == MapToolClient.State.Connected, "Native handshake succeeded");
            transport.deliver(roster(OWNER, scenario.equals("wrong-roster") ? "PLAYER" : "GM"));
            transport.deliver(roster(USER, "GM"));
            transport.deliver(roster(USER, "GM"));
            transport.deliver(Message.newBuilder().setSetCampaignMsg(SetCampaignMsg.newBuilder()
                    .setCampaign(campaign)).build());
            if (scenario.equals("wrong-campaign") || scenario.equals("wrong-roster")) {
                EventQueue.invokeAndWait(() -> check(!client.clean() && StageOne.campaignGeneration() == 0,
                        "Pre-dispatch campaign or roster rejection"));
                return;
            }
            EventQueue.invokeAndWait(() -> check(client.rosterMatches() && StageOne.campaignGeneration() == 1
                    && NativeAddOns.isOnlyReference(REFERENCE), "Exact native startup and two-GM roster"));
            check(client.wireGameDataSha256().equals(NativeConnectedFixtureClient.wireDigest(store))
                    && client.wireCampaignSha256().equals(NativeConnectedFixtureClient.wireDigest(campaign)),
                    "Wire payload digest before native model conversion");
            if (scenario.equals("raw-write")) {
                rejects(() -> client.getConnection().sendMessage(Message.newBuilder()
                        .setRemoveDataStoreMsg(RemoveDataStoreMsg.getDefaultInstance()).build()));
            } else if (scenario.equals("raw-asset")) {
                rejects(() -> client.getConnection().sendMessage(Message.newBuilder().setGetAssetMsg(
                        GetAssetMsg.newBuilder().setAssetId(REFERENCE.assetKey())).build()));
            } else if (scenario.equals("local-write")) {
                var previous = client.getCampaign().getLandingMapId();
                rejects(() -> client.getServerCommand().setLandingMap(new GUID()));
                check(java.util.Objects.equals(previous, client.getCampaign().getLandingMapId()), "Local effect rejected before native call");
            } else {
                var parameters = NativeProbeLibrary.parameters();
                EventQueue.invokeAndWait(() -> NativeLibraryAssets.request(parameters, client.getServerCommand()::getAsset));
                transport.deliver(Message.newBuilder().setStartAssetTransferMsg(StartAssetTransferMsg.newBuilder()
                        .setHeader(AssetTransferHeaderDto.newBuilder().setId(REFERENCE.assetKey())
                                .setName("synthetic-review").setSize(archive.length))).build());
                if (scenario.equals("bad-archive")) archive[archive.length - 1] ^= 1;
                int middle = archive.length / 2;
                transport.deliver(chunk(archive, 0, middle));
                transport.deliver(chunk(archive, middle, archive.length - middle));
                if (scenario.equals("bad-archive")) {
                    check(!client.clean() && !client.assetCompletelyReceived(), "Tampered archive rejected at raw boundary");
                } else {
                    check(client.clean() && client.assetCompletelyReceived(), "Pinned archive received completely");
                    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(25);
                    var status = new AtomicReference<Map<?, ?>>();
                    while (true) {
                        EventQueue.invokeAndWait(() -> status.set((Map<?, ?>) NativeLibraryAssets.request(parameters,
                                client.getServerCommand()::getAsset)));
                        if ("ready".equals(status.get().get("state"))) break;
                        check("verifying".equals(status.get().get("state")) && System.nanoTime() < deadline,
                                "Native passive archive preparation settles");
                        Thread.sleep(50);
                    }
                    EventQueue.invokeAndWait(() -> check(!new LibraryManager().addOnLibraryExists(REFERENCE.namespace()),
                            "No native registration after preparation"));
                    if (scenario.equals("late-write")) {
                        transport.deliverDuringClose(Message.newBuilder().setRemoveDataStoreMsg(
                                RemoveDataStoreMsg.getDefaultInstance()).build());
                        client.close();
                    }
                }
            }
            if (!scenario.equals("success")) check(!client.clean(), "Violations permanently reject the session");
            check(transport.applicationMessages().stream().allMatch(operation -> operation == Message.MessageTypeCase.GET_ASSET_MSG
                    || operation == Message.MessageTypeCase.HEARTBEAT_MSG), "Only approved read-only frames cross guard");
        } finally {
            client.close();
            EventQueue.invokeAndWait(NativeLibraryAssets::close);
            NativeLibraryAssets.awaitVerificationCleanup();
        }
        check(client.getState() == MapToolClient.State.Closed && !transport.isAlive(), "Client closed");
    }

    private static Message chunk(byte[] archive, int offset, int length) {
        return Message.newBuilder().setUpdateAssetTransferMsg(UpdateAssetTransferMsg.newBuilder().setChunk(
                AssetChunkDto.newBuilder().setId(REFERENCE.assetKey()).setData(ByteString.copyFrom(archive, offset, length))))
                .build();
    }

    private static Message roster(String name, String role) {
        return Message.newBuilder().setPlayerConnectedMsg(PlayerConnectedMsg.newBuilder().setPlayer(
                PlayerDto.newBuilder().setName(name).setRole(role))).build();
    }

    private static void check(boolean result, String description) {
        if (!result) throw new AssertionError(description);
    }

    private static void rejects(Runnable operation) {
        try { operation.run(); }
        catch (IllegalStateException expected) { return; }
        throw new AssertionError("Expected rejection");
    }
}
