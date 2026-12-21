// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Set;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.functions.UserDefinedMacroFunctions;
import net.rptools.maptool.client.script.javascript.JSMacro;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.MacroButtonProperties;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.gamedata.proto.GameDataDto;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.model.library.proto.AddOnLibraryDto;
import net.rptools.maptool.model.library.proto.AddOnLibraryListDto;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.ConnectionSuccessfulMsg;
import net.rptools.maptool.server.proto.MacroButtonPropertiesDto;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.PlayerConnectedMsg;
import net.rptools.maptool.server.proto.PlayerDto;
import net.rptools.maptool.server.proto.RoleDto;
import net.rptools.maptool.server.proto.SetCampaignMsg;

/** Each case uses the real native client with a socket-free synthetic server transport. */
public final class NativeConnectedSessionTests {
    private static final String CAMPAIGN_ID = "00000000000000000000000000000001";
    private static final String DIFFERENT_ID = "00000000000000000000000000000002";
    private static final String OWNER_GM = "sixb-test-gm";
    private static final String OWNER_PLAYER = "sixb-test-player";
    private static final Set<String> CASES = Set.of("observer", "runner", "post-observer", "wrong-campaign",
            "wrong-roster", "wrong-asset", "true-flag", "wrong-fingerprint", "replaced-campaign",
            "incomplete-transfer", "interrupted-transfer", "late-transfer");

    public static void main(String[] args) {
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(65_000); }
            catch (InterruptedException ignored) { return; }
            Runtime.getRuntime().halt(2);
        });
        try {
            check(args.length >= 1 && CASES.contains(args[0]), "Known connected session case required");
            boolean initialObserver = args[0].equals("observer");
            check(args.length == (initialObserver ? 1 : 2), "Prior observer fingerprint argument required");
            String fingerprint = initialObserver ? null : args[1];
            check(initialObserver || fingerprint.matches("[0-9a-f]{64}"), "Invalid synthetic observer fingerprint format");
            run(args[0], fingerprint);
            System.out.println("PASS native connected session " + args[0]);
            System.exit(0);
        } catch (Throwable error) {
            System.err.println("FAILED native connected session tests");
            if (error instanceof AssertionError) System.err.println(error.getMessage());
            reportFailure(error);
            System.exit(1);
        }
    }

    private static void run(String scenario, String baseline) throws Exception {
        boolean observer = scenario.equals("observer") || scenario.equals("post-observer");
        boolean success = observer || scenario.equals("runner");
        String username = observer ? NativeConnectedFixtureClient.OBSERVER : NativeConnectedFixtureClient.RUNNER;
        var dataDirectory = Path.of(System.getProperty("MAPTOOL_DATADIR"));
        var fixturePath = dataDirectory.getParent().resolve("fixture-campaign.pb");
        var connection = new NativeConnectedTransportTests.ScriptedConnection(username, handshake(scenario));
        if (!observer) connection.serveProbeArchive(scenario);
        var client = new NativeConnectedFixtureClient(new LocalPlayer(username, NativeConnectedTransportTests.TEST_PASSWORD),
                connection, OWNER_GM, OWNER_PLAYER);
        String approvedFingerprint = scenario.equals("wrong-fingerprint")
                ? (baseline.startsWith("0") ? "1" : "0") + baseline.substring(1) : baseline;
        String observed = null;
        Exception failure = null;
        try {
            observed = NativeConnectedSession.run(client, CAMPAIGN_ID, approvedFingerprint,
                    () -> deliverFixture(connection, username, scenario, fixturePath));
        } catch (Exception error) {
            failure = error;
        }

        if (success && failure != null) throw failure;
        check(client.getState() == MapToolClient.State.Closed && !connection.isAlive(), "Clean native disconnect required");
        long assets = connection.applicationMessages().stream()
                .filter(kind -> kind == Message.MessageTypeCase.GET_ASSET_MSG).count();
        check(connection.applicationMessages().stream().allMatch(kind -> kind == Message.MessageTypeCase.GET_ASSET_MSG
                        || kind == Message.MessageTypeCase.HEARTBEAT_MSG), "Unexpected synthetic outbound frame");
        boolean ranProbe = scenario.equals("runner");
        boolean requestedProbe = ranProbe || Set.of("incomplete-transfer", "interrupted-transfer", "late-transfer")
                .contains(scenario);
        check(assets == (requestedProbe ? 1 : 0) && client.assetRequested() == requestedProbe,
                "Exact probe asset request count");
        check(JSMacro.isFunctionDefined("js.fixture.sixbprobe") == ranProbe, "Exact JavaScript callback registration outcome");
        check(UserDefinedMacroFunctions.getInstance().isFunctionDefined("fixture.sixbalias") == ranProbe,
                "Exact MTScript callback registration outcome");

        if (success) {
            check(observed != null && observed.matches("[0-9a-f]{64}"), "Missing synthetic snapshot fingerprint");
            check(baseline == null || baseline.equals(observed), "Independent native baseline mismatch");
            check(client.clean() && StageOne.failure.get() == null, "Connected fixture reported failure");
            Files.writeString(dataDirectory.resolve("snapshot.sha256"), observed, StandardOpenOption.CREATE_NEW);
        } else {
            check(failure != null && observed == null, "Invalid fixture was accepted");
            String required = switch (scenario) {
                case "wrong-campaign" -> "Unexpected synthetic campaign identity";
                case "wrong-roster", "wrong-asset", "replaced-campaign" -> "Connected fixture failed during startup";
                case "incomplete-transfer" -> "Approved probe asset transfer timed out";
                case "interrupted-transfer", "late-transfer" -> "Connected synthetic fixture is no longer ready";
                case "true-flag" -> "Synthetic ordinary initialization requires a native Boolean false flag";
                case "wrong-fingerprint" -> "Native campaign or datastore fingerprint mismatch";
                default -> throw new IllegalStateException("Unknown failure case");
            };
            if (!hasCause(failure, required)) reportFailure(failure);
            check(hasCause(failure, required), "Unexpected failure phase for " + scenario);
            if (Set.of("wrong-roster", "wrong-asset", "replaced-campaign", "interrupted-transfer", "late-transfer")
                    .contains(scenario))
                check("Connected fixture inbound traffic rejected".equals(StageOne.failure.get()),
                        "Native ingress guard did not reject unexpected traffic or disconnect");
        }
    }

    /** Identify originating code without exception messages or argument/data dumps. */
    private static void reportFailure(Throwable error) {
        for (Throwable next = error; next != null; next = next.getCause()) {
            System.err.println(next.getClass().getSimpleName());
            for (var frame : next.getStackTrace()) {
                if (frame.getClassName().startsWith("net.rptools.maptool.headless.")) {
                    System.err.println("  at " + frame);
                    break;
                }
            }
        }
    }

    private static boolean hasCause(Throwable error, String message) {
        for (Throwable next = error; next != null; next = next.getCause()) {
            if (message.equals(next.getMessage())) return true;
        }
        return false;
    }

    private static ConnectionSuccessfulMsg handshake(String scenario) {
        var probe = NativeProbeLibrary.reference();
        String key = scenario.equals("wrong-asset") ? "00000000000000000000000000000000" : probe.assetKey();
        var addOns = AddOnLibraryListDto.newBuilder().addLibraries(AddOnLibraryListDto.AddOnLibraryEntryDto.newBuilder()
                .setDetails(AddOnLibraryDto.newBuilder().setNamespace(probe.namespace()).setVersion(probe.version()))
                .setMd5Hash(key));
        var store = DataStoreDto.newBuilder().setDataStoreType("default")
                .addData(GameDataDto.newBuilder().setType("addon:").setNamespace(NativeProbeLibrary.NAMESPACE)
                        .addValues(GameDataValueDto.newBuilder().setName("internal:needsInit")
                                .setBooleanValue(scenario.equals("true-flag"))))
                .addData(GameDataDto.newBuilder().setType("addon:").setNamespace("fixture.sentinel")
                        .addValues(GameDataValueDto.newBuilder().setName("preserve").setStringValue("unchanged")));
        return ConnectionSuccessfulMsg.newBuilder().setRoleDto(RoleDto.GM)
                .setAddOnLibraryListDto(addOns).setGameDataDto(store).build();
    }

    private static void deliverFixture(NativeConnectedTransportTests.ScriptedConnection connection, String username,
                                       String scenario, Path fixturePath) {
        try {
            CampaignDto fixture;
            if (scenario.equals("observer")) {
                fixture = createFixture();
                // The observer creates the synthetic data once. The independent runner JVM
                // receives identical native campaign bytes, including generated IDs and timestamps.
                Files.write(fixturePath, fixture.toByteArray(), StandardOpenOption.CREATE_NEW);
            } else {
                fixture = CampaignDto.parseFrom(Files.readAllBytes(fixturePath));
            }
            connection.deliver(player(username, "GM"));
            connection.deliver(player(OWNER_GM, "GM"));
            connection.deliver(player(OWNER_PLAYER, scenario.equals("wrong-roster") ? "GM" : "PLAYER"));
            connection.deliver(player(username, "GM")); // Native server repeats the connecting player's announcement.
            if (scenario.equals("wrong-campaign")) fixture = fixture.toBuilder().setId(DIFFERENT_ID).build();
            var message = Message.newBuilder().setSetCampaignMsg(SetCampaignMsg.newBuilder().setCampaign(fixture)).build();
            connection.deliver(message);
            if (scenario.equals("replaced-campaign")) connection.deliver(message);
        } catch (IOException error) {
            throw new UncheckedIOException("Synthetic fixture file operation failed", error);
        }
    }

    private static Message player(String username, String role) {
        return Message.newBuilder().setPlayerConnectedMsg(PlayerConnectedMsg.newBuilder()
                .setPlayer(PlayerDto.newBuilder().setName(username).setRole(role))).build();
    }

    private static CampaignDto createFixture() {
        var campaign = new Campaign();
        campaign.setId(new GUID(CAMPAIGN_ID));
        campaign.setName("Synthetic connected fixture");
        var zone = new Zone();
        zone.setName("Synthetic test map");
        zone.setGrid(new SquareGrid());
        zone.setBackgroundPaint(new DrawableColorPaint(0));
        var sentinel = new Token();
        sentinel.setName("Synthetic sentinel");
        sentinel.setProperty("preserve", "unchanged");
        zone.putToken(sentinel);
        campaign.putZone(zone);
        campaign.setLandingMapId(zone.getId());
        campaign.setMacroButtonPropertiesArray(List.of(button(5, "campaign-button", "[h: x = 1]")));
        campaign.setGmMacroButtonPropertiesArray(List.of(button(6, "gm-button", "[h: x = 2]")));
        return campaign.toDto();
    }

    private static MacroButtonProperties button(int index, String label, String command) {
        return MacroButtonProperties.fromDto(MacroButtonPropertiesDto.newBuilder().setIndex(index)
                .setMacroId("sixb-" + label).setLabel(label).setCommand(command).build());
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
