// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.util.List;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.MacroButtonProperties;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.gamedata.proto.GameDataDto;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.ConnectionSuccessfulMsg;
import net.rptools.maptool.server.proto.MacroButtonPropertiesDto;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.SetCampaignMsg;
import net.rptools.maptool.server.proto.TokenDto;
import net.rptools.maptool.server.proto.ZoneDto;

/** Socket-free checks of native snapshot completeness and deterministic comparison. */
public final class NativeServerSnapshotTests {
    private static final String FLAG = "internal:needsInit";
    private static final MacroButtonPropertiesDto CAMPAIGN_BUTTON = MacroButtonPropertiesDto.newBuilder()
            .setMacroId("fixture-campaign-button").setLabel("Campaign button").setIndex(2)
            .setCommand("[h: x = 1]").build();
    private static final MacroButtonPropertiesDto GM_BUTTON = MacroButtonPropertiesDto.newBuilder()
            .setMacroId("fixture-gm-button").setLabel("GM button").setIndex(3)
            .setCommand("[h: x = 2]").build();

    public static void main(String[] args) {
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(50_000); }
            catch (InterruptedException ignored) { return; }
            Runtime.getRuntime().halt(2);
        });
        try {
            comparisons();
            synchronizedCapture();
            System.out.println("PASS native server snapshot tests");
            System.exit(0);
        } catch (Throwable error) {
            System.err.println("FAILED native server snapshot tests: " + error.getClass().getSimpleName());
            if (error instanceof AssertionError) System.err.println(error.getMessage());
            System.exit(1);
        }
    }

    private static void comparisons() throws Exception {
        var sentinel = TokenDto.newBuilder().setId("sentinel").setName("Sentinel")
                .putProperties("preserve", "unchanged").build();
        var other = TokenDto.newBuilder().setId("other").build();
        var zone = ZoneDto.newBuilder().setId("fixture-map").addTokens(sentinel).addTokens(other).build();
        var campaign = CampaignDto.newBuilder().setId("fixture-campaign").setName("Fixture")
                .setLandingMapId(zone.getId()).addZones(zone)
                .addMacroButtonProperties(CAMPAIGN_BUTTON).addGmMacroButtonProperties(GM_BUTTON)
                .putExportSettings("a", true).putExportSettings("b", false).build();
        var data = data(booleanFlag(false), "keep");
        var baseline = NativeServerSnapshot.fromDtos(campaign, data);
        baseline.requireOrdinaryData();
        check(baseline.fingerprint().matches("[0-9a-f]{64}"), "SHA-256 evidence format");

        var reordered = campaign.toBuilder().setZones(0, zone.toBuilder().clearTokens()
                .addTokens(other).addTokens(sentinel)).clearExportSettings()
                .putExportSettings("b", false).putExportSettings("a", true).build();
        var reversedData = data.toBuilder().clearData().addData(data.getData(1))
                .addData(data.getData(0).toBuilder().clearValues().addValues(data.getData(0).getValues(1))
                        .addValues(data.getData(0).getValues(0))).build();
        NativeServerSnapshot.fromDtos(reordered, reversedData)
                .requireBaseline(baseline.campaignId(), baseline.fingerprint());
        rejects(() -> baseline.requireBaseline("different-id", baseline.fingerprint()), "campaign identity");

        var changedSentinel = sentinel.toBuilder().putProperties("preserve", "changed");
        mismatch(baseline, campaign.toBuilder().setZones(0, zone.toBuilder().setTokens(0, changedSentinel)).build(), data,
                "token sentinel");
        mismatch(baseline, campaign.toBuilder().setMacroButtonProperties(0,
                CAMPAIGN_BUTTON.toBuilder().setCommand("[h: x = 3]")).build(), data, "campaign button command");
        mismatch(baseline, campaign.toBuilder().setGmMacroButtonProperties(0,
                GM_BUTTON.toBuilder().setMacroId("changed")).build(), data, "GM button identity");
        mismatch(baseline, campaign.toBuilder().clearGmMacroButtonProperties().build(), data, "GM button removal");
        mismatch(baseline, campaign, data(booleanFlag(false), "changed"), "datastore sentinel");
        mismatch(baseline, campaign, data(booleanFlag(true), "keep"), "flag value");

        var stringFalse = GameDataValueDto.newBuilder().setName(FLAG).setStringValue("false").build();
        var wrongType = NativeServerSnapshot.fromDtos(campaign, data(stringFalse, "keep"));
        rejects(wrongType::requireOrdinaryData, "ordinary flag must be typed");
        mismatch(baseline, campaign, data(stringFalse, "keep"), "native data type");
        rejects(NativeServerSnapshot.fromDtos(campaign, data(booleanFlag(true), "keep"))::requireOrdinaryData, "true flag");
        var noFlag = data.toBuilder().setData(0, data.getData(0).toBuilder().clearValues()).build();
        rejects(NativeServerSnapshot.fromDtos(campaign, noFlag)::requireOrdinaryData, "absent flag");
        var noNamespace = data.toBuilder().removeData(0).build();
        rejects(NativeServerSnapshot.fromDtos(campaign, noNamespace)::requireOrdinaryData, "absent namespace");
        mismatch(baseline, campaign, noFlag, "missing flag");
        mismatch(baseline, campaign, noNamespace, "missing namespace");
        rejects(() -> NativeServerSnapshot.fromDtos(campaign, data.toBuilder().addData(data.getData(0)).build()),
                "duplicate namespace");
        rejects(() -> NativeServerSnapshot.fromDtos(campaign, data.toBuilder().setData(0,
                data.getData(0).toBuilder().addValues(booleanFlag(false))).build()), "duplicate property");
    }

    private static void synchronizedCapture() throws Exception {
        var client = new NativeFixtureClient();
        MapTool.initializeStageOne(client);
        try {
            rejects(() -> NativeServerSnapshot.capture(client), "uninitialized synchronization");
            EventQueue.invokeAndWait(() -> {
                client.getPlayer().setRole(Player.Role.GM);
                var campaign = new Campaign();
                var zone = new Zone();
                zone.setName("Synthetic snapshot map");
                zone.setGrid(new SquareGrid());
                zone.setBackgroundPaint(new DrawableColorPaint(0));
                var sentinel = new Token();
                sentinel.setName("Synthetic sentinel");
                sentinel.setProperty("preserve", "unchanged");
                zone.putToken(sentinel);
                campaign.putZone(zone);
                campaign.setMacroButtonPropertiesArray(List.of(MacroButtonProperties.fromDto(CAMPAIGN_BUTTON)));
                campaign.setGmMacroButtonPropertiesArray(List.of(MacroButtonProperties.fromDto(GM_BUTTON)));
                NativeEvents.enqueue(client, Message.newBuilder().setSetCampaignMsg(
                        SetCampaignMsg.newBuilder().setCampaign(campaign.toDto())).build());
            });
            receiveData(data(booleanFlag(false), "keep"));
            var before = NativeServerSnapshot.capture(client);
            before.requireOrdinaryData();
            NativeServerSnapshot.capture(client).requireBaseline(before.campaignId(), before.fingerprint());

            receiveData(data(booleanFlag(false), "changed"));
            var differentData = NativeServerSnapshot.capture(client);
            rejects(() -> differentData.requireBaseline(before.campaignId(), before.fingerprint()), "actual synchronized datastore drift");
            receiveData(data(booleanFlag(false), "keep"));
            NativeServerSnapshot.capture(client).requireBaseline(before.campaignId(), before.fingerprint());

            EventQueue.invokeAndWait(() -> client.getCampaign().getZones().getFirst().getAllTokens().getFirst()
                    .setProperty("preserve", "changed"));
            var differentCampaign = NativeServerSnapshot.capture(client);
            rejects(() -> differentCampaign.requireBaseline(before.campaignId(), before.fingerprint()), "actual synchronized campaign drift");
            check(client.attempts().isEmpty(), "snapshot must never send outbound work");
        } finally {
            client.close();
        }
    }

    private static void receiveData(DataStoreDto data) {
        NativeGameData.receiveHandshake(ConnectionSuccessfulMsg.newBuilder().setGameDataDto(data).build());
    }

    private static GameDataValueDto booleanFlag(boolean value) {
        return GameDataValueDto.newBuilder().setName(FLAG).setBooleanValue(value).build();
    }

    private static DataStoreDto data(GameDataValueDto flag, String sentinel) {
        return DataStoreDto.newBuilder().setDataStoreType("default")
                .addData(GameDataDto.newBuilder().setType("addon:").setNamespace("fixture.sixb").addValues(flag)
                        .addValues(GameDataValueDto.newBuilder().setName("unrelated").setLongValue(42)))
                .addData(GameDataDto.newBuilder().setType("addon:").setNamespace("fixture.sentinel")
                        .addValues(GameDataValueDto.newBuilder().setName("preserve").setStringValue(sentinel))).build();
    }

    private static void mismatch(NativeServerSnapshot baseline, CampaignDto campaign, DataStoreDto data,
                                 String condition) throws Exception {
        var changed = NativeServerSnapshot.fromDtos(campaign, data);
        rejects(() -> changed.requireBaseline(baseline.campaignId(), baseline.fingerprint()), condition);
    }

    private interface CheckedOperation { void run() throws Exception; }

    private static void rejects(CheckedOperation operation, String condition) throws Exception {
        try { operation.run(); }
        catch (IllegalStateException expected) { return; }
        catch (java.util.concurrent.ExecutionException expected) {
            if (expected.getCause() instanceof IllegalStateException) return;
            throw expected;
        }
        throw new AssertionError("Expected rejection: " + condition);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
