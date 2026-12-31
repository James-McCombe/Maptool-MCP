// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.util.List;
import java.util.Map;
import com.google.gson.*;
import net.rptools.clientserver.ConnectionFactory;
import net.rptools.maptool.client.ClientMessageHandler;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.RemoteServerConfig;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.server.proto.*;

public final class StageOneTests {
    public static void main(String[] args) {
        int exitCode = 1;
        try {
            run(args);
            exitCode = 0;
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
        } finally {
            // Native library services can own process-wide background threads.
            System.exit(exitCode);
        }
    }

    private static void run(String[] args) throws Exception {
        var env = Map.of("MAPTOOL_HOST", "localhost", "MAPTOOL_PORT", "12345",
                "MAPTOOL_USERNAME", "test", "MAPTOOL_GM_PASSWORD", "fixture");
        var config = Configuration.load(new String[] {"--observe", "1"}, env);
        check(config.port() == 12345 && config.observationSeconds() == 1, "configuration");
        rejects(() -> Configuration.load(new String[] {"--port", "65536"}, env));
        rejects(() -> Configuration.load(new String[] {"--password", "fixture"}, env));
        rejects(() -> Configuration.load(new String[0], Map.of()));
        check(GraphicsEnvironment.isHeadless(), "headless mode");
        var player = new LocalPlayer("synthetic-test", "fixture");
        var connection = ConnectionFactory.getInstance().createConnection(
                player.getName(), new RemoteServerConfig.Socket("127.0.0.1", 1));
        var outbound = new java.util.concurrent.atomic.AtomicInteger();
        var client = new MapToolClient(player, connection) {
            @Override public net.rptools.maptool.server.ServerCommand getServerCommand() {
                if (args.length == 0 || !List.of("game-data", "creature", "spatial", "distances", "obstruction", "vision", "activity-properties", "chat", "chat-observer").contains(args[0]))
                    return super.getServerCommand();
                return (net.rptools.maptool.server.ServerCommand) java.lang.reflect.Proxy.newProxyInstance(
                        net.rptools.maptool.server.ServerCommand.class.getClassLoader(),
                        new Class<?>[] {net.rptools.maptool.server.ServerCommand.class},
                        (proxy, method, arguments) -> {
                            outbound.incrementAndGet();
                            throw new IllegalStateException("Unexpected outbound command " + method.getName());
                        });
            }
        };
        try {
            MapTool.initializeStageOne(client);
            check(MapTool.getParser() != null && MapTool.getFrame() == null, "native initialization");
            check(StageOne.passiveRuntimeReady(), "passive runtime readiness");
            check(net.rptools.maptool.client.MapToolLineParser.expressionParser.evaluate("abs(-2)",
                    new net.rptools.maptool.client.MapToolVariableResolver(null), true) != null,
                    "native parser function");
            var manager = new net.rptools.maptool.model.library.LibraryManager();
            var builtin = manager.getLibrary(java.net.URI.create("lib://net.rptools.simpleStatSheet").toURL()).join();
            check(builtin.isPresent(), "native bundled library resolution");
            try (var resource = java.net.URI.create(
                    "lib://net.rptools.simpleStatSheet/sheets/stats/simple/index.hbs").toURL().openStream()) {
                check(resource.readAllBytes().length > 0, "native builtin resource bytes");
            }
            check(!manager.addOnLibraryExists("net.rptools.simpleStatSheet"), "no active addon registration");
            try {
                MapTool.initializeStageOne(client);
                throw new AssertionError("Duplicate passive setup accepted");
            } catch (IllegalStateException expected) {
                // One native runtime per JVM.
            }
            Campaign campaign = new Campaign();
            campaign.setName("Synthetic stage one");
            var libraryZone = new Zone();
            libraryZone.setName("Passive library fixture");
            libraryZone.setGrid(new SquareGrid());
            libraryZone.setBackgroundPaint(new DrawableColorPaint(0));
            var libraryToken = new Token();
            libraryToken.setName("Lib:PassiveFixture");
            libraryToken.setAllowURIAccess(true);
            libraryToken.getMacroPropertiesMap(false).put(1, MacroButtonProperties.fromDto(
                    MacroButtonPropertiesDto.newBuilder().setIndex(1).setLabel("onCampaignLoad")
                            .setCommand("[h: setProperty('callbackMarker', 'ran')]").build()));
            libraryZone.putToken(libraryToken);
            campaign.putZone(libraryZone);
            var message = Message.newBuilder().setSetCampaignMsg(
                    SetCampaignMsg.newBuilder().setCampaign(campaign.toDto())).build();
            new ClientMessageHandler(client).handleMessage("fixture", message.toByteArray());
            EventQueue.invokeAndWait(() -> {});
            check(client.getCampaign().getId().equals(campaign.getId()), "native campaign ID");
            check(client.getCampaign().getName().equals(campaign.getName()), "native campaign name");
            check(manager.getLibrary(java.net.URI.create("lib://PassiveFixture").toURL()).join().isPresent(),
                    "native initial library token resolution");
            check(manager.getLegacyEventTargets("onCampaignLoad").join().size() == 1,
                    "passive legacy event target tracked");
            check(client.getCampaign().getZone(libraryZone.getId()).getToken(libraryToken.getId())
                    .getProperty("callbackMarker") == null, "no library callback marker");
            receive(new ClientMessageHandler(client), Message.newBuilder().setRemoveZoneMsg(
                    RemoveZoneMsg.newBuilder().setZoneGuid(libraryZone.getId().toString())));
            EventQueue.invokeAndWait(() -> {});
            check(manager.getLegacyEventTargets("onCampaignLoad").join().isEmpty(),
                    "removed zone invalidates library tracking");
            var parameters = new com.google.gson.JsonObject();
            check(NativeAdapter.campaign(client).get("id").equals(campaign.getId().toString()), "IPC campaign ID");
            check(NativeAdapter.execute(client, "list_maps", parameters) instanceof java.util.List, "IPC maps");
            check(NativeAdapter.status(client).get("connected").equals(false), "IPC disconnected status");
            rejects(() -> NativeAdapter.execute(client, "unknown", parameters));
            if (args.length == 0) eventTests(client);
            else if (args[0].equals("activity")) activityTests(client);
            else if (args[0].equals("activity-properties")) {
                NativeActivityTests.run(client);
                check(outbound.get() == 0, "no outbound activity observation commands");
                System.out.println("PASS native activity property changes, projection, filters and bounds");
            }
            else if (args[0].equals("chat") || args[0].equals("chat-observer")) {
                NativeChatTests.run(client, args[0].equals("chat-observer"));
                check(outbound.get() == 0, "no outbound chat observation commands");
                System.out.println("PASS native chat audience, retention, cursors and routing");
            }
            else if (args[0].equals("selection")) { selectionTests(client); System.out.println("PASS native selection"); }
            else if (args[0].equals("macros")) { macroTests(client); System.out.println("PASS native macro enumeration"); }
            else if (args[0].equals("creature")) {
                creatureTests(client);
                check(outbound.get() == 0, "no outbound creature inspection commands");
                System.out.println("PASS native creature inspection");
            }
            else if (args[0].equals("spatial")) {
                NativeSpatialTests.run(client);
                check(outbound.get() == 0, "no outbound spatial inspection commands");
                System.out.println("PASS native spatial inspection");
            }
            else if (args[0].equals("distances")) {
                NativeDistancesTests.run(client);
                check(outbound.get() == 0, "no outbound distance or area inspection commands");
                System.out.println("PASS native distance and area inspection");
            }
            else if (args[0].equals("obstruction")) {
                NativeObstructionTests.run(client);
                check(outbound.get() == 0, "no outbound obstruction inspection commands");
                System.out.println("PASS native segment obstruction inspection");
            }
            else if (args[0].equals("vision")) {
                NativeVisionTests.run(client);
                check(outbound.get() == 0, "no outbound vision inspection commands");
                System.out.println("PASS native vision and historical fog inspection");
            }
            else if (args[0].equals("game-data")) {
                gameDataTests(client);
                check(outbound.get() == 0, "no outbound game data commands");
                System.out.println("PASS passive game data");
            }
            else terminalEventTest(client, args[0]);
            check(Window.getWindows().length == 0, "no windows");
        } finally {
            client.close();
        }
        check(client.getState() == MapToolClient.State.Closed, "closed state");
        check(!client.getConnection().isAlive(), "closed transport");
        System.out.println("PASS configuration, native initialization, campaign dispatch, no windows, shutdown");
    }

    private static void gameDataTests(MapToolClient client) throws Exception {
        var store = new net.rptools.maptool.model.gamedata.DataStoreManager().getDefaultDataStoreForRemoteUpdate();
        var flag = net.rptools.maptool.model.gamedata.proto.GameDataValueDto.newBuilder()
                .setName("needs-init").setBooleanValue(true).build();
        var data = net.rptools.maptool.model.gamedata.proto.GameDataDto.newBuilder()
                .setType("library").setNamespace("fixture").addValues(flag).build();
        var other = data.toBuilder().setNamespace("unrelated").build();
        var initial = net.rptools.maptool.model.gamedata.proto.DataStoreDto.newBuilder()
                .setDataStoreType("default").addData(data).addData(other).build();
        NativeGameData.receiveHandshake(ConnectionSuccessfulMsg.newBuilder().setGameDataDto(initial).build());
        EventQueue.invokeAndWait(() -> {});
        check(NativeGameData.status().equals("ready"), "initial game data ready");
        check(store.getProperty("library", "fixture", "needs-init").get().asBoolean(), "initial flag");
        var handler = new ClientMessageHandler(client);
        var extra = flag.toBuilder().setName("extra").build();
        receive(handler, Message.newBuilder().setUpdateDataMsg(UpdateDataMsg.newBuilder()
                .setType("library").setNamespace("fixture").setValue(flag.toBuilder().setBooleanValue(false))));
        receive(handler, Message.newBuilder().setUpdateDataNamespaceMsg(UpdateDataNamespaceMsg.newBuilder()
                .setData(data.toBuilder().clearValues().addValues(extra))));
        receive(handler, Message.newBuilder().setUpdateDataStoreMsg(UpdateDataStoreMsg.newBuilder()
                .setStore(initial.toBuilder().clearData().addData(other))));
        EventQueue.invokeAndWait(() -> {});
        check(!store.getProperty("library", "fixture", "needs-init").get().asBoolean(), "ordered merge");
        check(store.getProperty("library", "fixture", "extra").get().asBoolean(), "namespace update");
        check(store.hasProperty("library", "fixture", "extra").get(), "property exists before removal");
        receive(handler, Message.newBuilder().setRemoveDataMsg(RemoveDataMsg.newBuilder()
                .setType("library").setNamespace("fixture").setName("extra")));
        EventQueue.invokeAndWait(() -> {});
        // Native getProperty returns an undefined value for missing properties.
        // hasProperty checks actual presence, even for a stored undefined value.
        check(!store.hasProperty("library", "fixture", "extra").get(), "property removal");
        check(store.getProperty("library", "fixture", "extra").get().isUndefined(), "removed property lookup");
        check(!store.getProperty("library", "fixture", "needs-init").get().asBoolean(), "sibling property preserved");
        check(store.getProperty("library", "unrelated", "needs-init").get().asBoolean(), "unrelated namespace preserved");
        receive(handler, Message.newBuilder().setRemoveDataNamespaceMsg(RemoveDataNamespaceMsg.newBuilder()
                .setType("library").setNamespace("fixture")));
        EventQueue.invokeAndWait(() -> {});
        check(store.getProperties("library", "fixture").get().isEmpty(), "namespace removal");
        check(store.getProperty("library", "unrelated", "needs-init").get().asBoolean(), "unrelated data preserved");
        receive(handler, Message.newBuilder().setRemoveDataStoreMsg(RemoveDataStoreMsg.getDefaultInstance()));
        EventQueue.invokeAndWait(() -> {});
        check(store.getPropertyTypes().get().isEmpty(), "store removal");
        check(StageOne.failure.get() == null, "events remained responsive");
        NativeGameData.receiveHandshake(ConnectionSuccessfulMsg.getDefaultInstance());
        EventQueue.invokeAndWait(() -> {});
        check(NativeGameData.status().equals("missing"), "missing game data");
        NativeGameData.receiveHandshake(ConnectionSuccessfulMsg.newBuilder().setGameDataDto(initial.toBuilder()
                .addData(data.toBuilder().addValues(extra.toBuilder().setJsonValue("42")))).build());
        EventQueue.invokeAndWait(() -> {});
        check(NativeGameData.status().equals("malformed"), "malformed game data");
        check(store.getPropertyTypes().get().isEmpty(), "failed import cleared");
        NativeGameData.receiveHandshake(ConnectionSuccessfulMsg.newBuilder().setGameDataDto(initial).build());
        EventQueue.invokeAndWait(NativeGameData::clear);
        check(store.getPropertyTypes().get().isEmpty(), "local session reset");
    }

    private static void macroTests(MapToolClient client) throws Exception {
        EventQueue.invokeAndWait(() -> {
            client.getPlayer().setRole(net.rptools.maptool.model.player.Player.Role.GM);
            var campaign = new Campaign();
            var button = MacroButtonPropertiesDto.newBuilder().setMacroId("fixture-id")
                    .setIndex(4).setLabel("Duplicate").setGroup("Actions")
                    .setCommand("[abort(0)][ca.fixture.attack(macro.args)] [macro('helper@Lib:Fixture'): 0]")
                    .setAutoExecute(true).setToolTip("Fixture tooltip").build();
            campaign.setMacroButtonPropertiesArray(java.util.List.of(MacroButtonProperties.fromDto(button)));
            campaign.setGmMacroButtonPropertiesArray(java.util.List.of(MacroButtonProperties.fromDto(button)));
            var zone = new Zone();
            zone.setName("Fixture map");
            zone.setGrid(new SquareGrid());
            zone.setBackgroundPaint(new DrawableColorPaint(0));
            var token = new Token();
            token.setName("Selected");
            token.getMacroPropertiesMap(false).put(9, MacroButtonProperties.fromDto(button));
            token.getMacroPropertiesMap(false).put(10, MacroButtonProperties.fromDto(button));
            zone.putToken(token);
            var other = new Token();
            other.setName("Unselected");
            other.getMacroPropertiesMap(false).put(4, MacroButtonProperties.fromDto(button));
            zone.putToken(other);
            campaign.putZone(zone);
            var libraryZone = new Zone();
            libraryZone.setName("Library map");
            libraryZone.setGrid(new SquareGrid());
            libraryZone.setBackgroundPaint(new DrawableColorPaint(0));
            var library = new Token();
            library.setName("Lib:Fixture");
            library.getMacroPropertiesMap(false).put(4, MacroButtonProperties.fromDto(button));
            libraryZone.putToken(library);
            campaign.putZone(libraryZone);
            client.setCampaign(campaign);
            var params = new com.google.gson.JsonObject();
            params.addProperty("mapId", zone.getId().toString());
            NativeAdapter.execute(client, "set_current_map", params);
            var ids = new com.google.gson.JsonArray();
            ids.add(token.getId().toString());
            params.add("tokenIds", ids);
            NativeAdapter.execute(client, "select_tokens", params);
            var baseline = campaign.toDto();
            var selection = NativeAdapter.selection.state();
            var gson = new com.google.gson.Gson();
            var counts = Map.of("all", 6, "context", 5, "campaign", 1, "gm", 1, "token", 4, "library", 1);
            for (var scope : counts.entrySet()) {
                var query = new com.google.gson.JsonObject();
                query.addProperty("scope", scope.getKey());
                var result = gson.toJsonTree(NativeAdapter.execute(client, "list_macros", query)).getAsJsonObject();
                var macros = result.getAsJsonArray("macros");
                check(macros.size() == scope.getValue(), "scope " + scope.getKey());
                check(macros.asList().stream().noneMatch(m -> m.getAsJsonObject().has("command")), "metadata only");
                if (scope.getKey().equals("context")) {
                    check(macros.asList().stream().anyMatch(m -> m.getAsJsonObject().get("index").getAsInt() == 9
                            && m.getAsJsonObject().get("buttonIndex").getAsInt() == 4
                            && m.getAsJsonObject().get("selected").getAsBoolean()), "native lookup key and selection");
                }
            }
            rejects(() -> NativeAdapter.execute(client, "list_macros", new com.google.gson.JsonObject()));
            var invalid = new com.google.gson.JsonObject();
            invalid.addProperty("scope", "invalid");
            rejects(() -> NativeAdapter.execute(client, "list_macros", invalid));
            invalid.addProperty("scope", 1);
            rejects(() -> NativeAdapter.execute(client, "list_macros", invalid));
            check(baseline.equals(campaign.toDto()), "campaign preserved");
            check(selection.equals(NativeAdapter.selection.state()), "selection preserved");
            var inspect = new com.google.gson.JsonObject();
            inspect.addProperty("category", "token");
            inspect.addProperty("mapId", zone.getId().toString());
            inspect.addProperty("tokenId", token.getId().toString());
            inspect.addProperty("index", 9);
            inspect.addProperty("id", "fixture-id");
            var inspected = gson.toJsonTree(NativeAdapter.execute(client, "inspect_macro", inspect)).getAsJsonObject();
            var definition = inspected.getAsJsonObject("definition");
            check(definition.get("command").getAsString().equals(button.getCommand()), "complete command");
            check(definition.get("toolTip").getAsString().equals("Fixture tooltip"), "complete native fields");
            check(!definition.get("allowPlayerEdits").getAsBoolean(), "default flags included");
            check(inspected.getAsJsonObject("requirements").get("ownerSelected").getAsBoolean(), "selected owner");
            check(inspected.getAsJsonObject("sourceHints").getAsJsonArray("callNames").asList().stream()
                    .anyMatch(v -> v.getAsString().equals("ca.fixture.attack")), "qualified call candidate");
            String longName = "fixture" + ".part".repeat(10000);
            var longHints = gson.toJsonTree(NativeMacros.sourceHints(longName + "(0) [ca.fixture.attack(0)]"))
                    .getAsJsonObject().getAsJsonArray("callNames");
            check(longHints.size() == 2 && longHints.get(0).getAsString().equals("ca.fixture.attack")
                    && longHints.get(1).getAsString().equals(longName), "stack-safe qualified lexical candidates");
            inspect.addProperty("id", "stale-id");
            rejects(() -> NativeAdapter.execute(client, "inspect_macro", inspect));
            inspect.addProperty("id", "fixture-id");
            inspect.addProperty("index", 4);
            rejects(() -> NativeAdapter.execute(client, "inspect_macro", inspect));
            inspect.addProperty("category", "campaign");
            inspect.remove("mapId");
            inspect.remove("tokenId");
            check(gson.toJsonTree(NativeAdapter.execute(client, "inspect_macro", inspect)).getAsJsonObject()
                    .getAsJsonObject("definition").equals(definition), "panel definition");
            check(baseline.equals(campaign.toDto()) && selection.equals(NativeAdapter.selection.state()),
                    "inspection preserves campaign and selection");
            campaign.setMacroButtonPropertiesArray(java.util.List.of(MacroButtonProperties.fromDto(button),
                    MacroButtonProperties.fromDto(button)));
            rejects(() -> NativeAdapter.execute(client, "inspect_macro", inspect));
            var emptyId = button.toBuilder().setMacroId("").build();
            campaign.setMacroButtonPropertiesArray(java.util.List.of(MacroButtonProperties.fromDto(emptyId)));
            inspect.addProperty("id", "");
            check(gson.toJsonTree(NativeAdapter.execute(client, "inspect_macro", inspect)).getAsJsonObject()
                    .getAsJsonObject("definition").get("macroId").getAsString().isEmpty(), "empty native ID");
            client.setCampaign(new Campaign());
            var query = new com.google.gson.JsonObject();
            query.addProperty("scope", "all");
            check(gson.toJsonTree(NativeAdapter.execute(client, "list_macros", query)).getAsJsonObject()
                    .getAsJsonArray("macros").isEmpty(), "empty campaign");
        });
        // Exercise the native inbound macro event against the same queried model.
        var handler = new ClientMessageHandler(client);
        var updated = MacroButtonPropertiesDto.newBuilder().setIndex(15).setLabel("Updated").build();
        receive(handler, Message.newBuilder().setUpdateCampaignMacrosMsg(
                UpdateCampaignMacrosMsg.newBuilder().addMacros(updated)));
        EventQueue.invokeAndWait(() -> {
            var query = new com.google.gson.JsonObject();
            query.addProperty("scope", "campaign");
            var result = new com.google.gson.Gson().toJsonTree(NativeAdapter.execute(client, "list_macros", query))
                    .getAsJsonObject().getAsJsonArray("macros");
            check(result.size() == 1 && result.get(0).getAsJsonObject().get("label").getAsString().equals("Updated"),
                    "inbound macro update visible in enumeration");
        });
        var initial = net.rptools.maptool.model.library.proto.AddOnLibraryListDto.newBuilder()
                .addLibraries(net.rptools.maptool.model.library.proto.AddOnLibraryListDto.AddOnLibraryEntryDto.newBuilder()
                        .setDetails(net.rptools.maptool.model.library.proto.AddOnLibraryDto.newBuilder()
                                .setNamespace("fixture.lib").setVersion("1"))
                        .setMd5Hash("00000000000000000000000000000001")).build();
        NativeAddOns.receiveHandshake(initial);
        EventQueue.invokeAndWait(() -> check(addOnReferences(client).get(0).getAsJsonObject()
                .get("version").getAsString().equals("1"), "handshake add-on reference"));
        receive(handler, Message.newBuilder().setAddAddOnLibraryMsg(AddAddOnLibraryMsg.newBuilder()
                .addAddOns(TransferableAddOnLibraryDto.newBuilder().setNamespace("Fixture.Lib")
                        .setVersion("2").setAssetKey("00000000000000000000000000000002"))));
        EventQueue.invokeAndWait(() -> {
            var refs = addOnReferences(client);
            check(refs.size() == 1 && refs.get(0).getAsJsonObject().get("version").getAsString().equals("2"),
                    "case-insensitive advertised replacement");
        });
        receive(handler, Message.newBuilder().setRemoveAddOnLibraryMsg(RemoveAddOnLibraryMsg.newBuilder()
                .addNamespaces("fixture.lib")));
        EventQueue.invokeAndWait(() -> check(addOnReferences(client).isEmpty(), "advertised removal"));
        NativeAddOns.receiveHandshake(initial);
        receive(handler, Message.newBuilder().setRemoveAllAddOnLibrariesMsg(RemoveAllAddOnLibrariesMsg.newBuilder()));
        EventQueue.invokeAndWait(() -> check(addOnReferences(client).isEmpty(), "advertised clear"));
    }

    private static com.google.gson.JsonArray addOnReferences(MapToolClient client) {
        return new com.google.gson.Gson().toJsonTree(NativeAdapter.execute(client, "list_add_on_libraries",
                new com.google.gson.JsonObject())).getAsJsonObject().getAsJsonArray("libraries");
    }

    private static void creatureTests(MapToolClient client) throws Exception {
        var initial = net.rptools.maptool.model.library.proto.AddOnLibraryListDto.newBuilder()
                .addLibraries(net.rptools.maptool.model.library.proto.AddOnLibraryListDto.AddOnLibraryEntryDto.newBuilder()
                        .setDetails(net.rptools.maptool.model.library.proto.AddOnLibraryDto.newBuilder()
                                .setNamespace("fixture.addon").setVersion("1.2"))
                        .setMd5Hash("00000000000000000000000000000001")).build();
        NativeAddOns.receiveHandshake(initial);
        EventQueue.invokeAndWait(() -> {
            var campaign = new Campaign();
            var inherited = new TokenProperty("Inherited");
            inherited.setDefaultValue("default value");
            var campaignProperties = campaign.getCampaignProperties();
            campaignProperties.setDefaultTokenPropertyType("Fixture");
            campaignProperties.setTokenTypeMap(Map.of("Fixture", List.of(inherited)));
            campaign.replaceCampaignProperties(campaignProperties);
            var zone = new Zone();
            zone.setName("Fixture");
            zone.setGrid(new SquareGrid());
            zone.setBackgroundPaint(new DrawableColorPaint(0));
            var target = new Token();
            target.setName("Duplicate label");
            target.setType(Token.Type.PC);
            target.setPropertyType("Fixture");
            target.setX(100);
            target.setY(200);
            target.setVisible(false);
            target.setLayer(Zone.Layer.GM);
            target.setProperty("RawExpression", "[h: setProperty('marker', 'ran')]");
            target.setProperty("HP", "17");
            target.setProperty("Empty", null);
            target.setProperty("Unrequested", "secret property");
            var button = MacroButtonPropertiesDto.newBuilder().setMacroId("identity-1")
                    .setIndex(2).setGroup("Actions").setLabel("Attack")
                    .setCommand("[h: fixture.addon.attack(macro.args)] [h: setProperty('marker', 'ran')]")
                    .setToolTip("Hidden definition tooltip").setAutoExecute(true).setApplyToTokens(true).build();
            target.getMacroPropertiesMap(false).put(7, MacroButtonProperties.fromDto(button));
            target.getMacroPropertiesMap(false).put(8, MacroButtonProperties.fromDto(button.toBuilder().setMacroId("").build()));
            zone.putToken(target);
            var sibling = new Token();
            sibling.setName("Duplicate label");
            sibling.setType(Token.Type.NPC);
            sibling.setProperty("HP", "999");
            sibling.getMacroPropertiesMap(false).put(9, MacroButtonProperties.fromDto(button));
            zone.putToken(sibling);
            campaign.putZone(zone);
            client.setCampaign(campaign);
            client.getPlayer().setRole(net.rptools.maptool.model.player.Player.Role.GM);
            var mapQuery = new JsonObject();
            mapQuery.addProperty("mapId", zone.getId().toString());
            NativeAdapter.execute(client, "set_current_map", mapQuery);
            var selectionQuery = mapQuery.deepCopy();
            selectionQuery.add("tokenIds", JsonParser.parseString("[\"" + sibling.getId() + "\"]"));
            NativeAdapter.execute(client, "select_tokens", selectionQuery);
            var baselineSelection = NativeAdapter.selection.state();
            var baseline = campaign.toDto();
            var query = mapQuery.deepCopy();
            query.addProperty("tokenId", target.getId().toString());
            var gson = new Gson();
            var tokens = gson.toJsonTree(NativeAdapter.execute(client, "list_tokens", mapQuery)).getAsJsonArray();
            check(tokens.size() == 2 && !tokens.toString().contains("secret property"), "focused map tokens");
            var types = new java.util.HashMap<String, String>();
            for (var value : tokens) {
                var summary = value.getAsJsonObject();
                types.put(summary.get("id").getAsString(), summary.get("tokenType").getAsString());
            }
            check("PC".equals(types.get(target.getId().toString())) && "NPC".equals(types.get(sibling.getId().toString())),
                    "native token type in summaries independent of duplicate names and layers");
            var details = gson.toJsonTree(NativeAdapter.execute(client, "get_token_details", query)).getAsJsonObject();
            check(details.get("tokenType").getAsString().equals("PC"), "PC detail classification");
            var siblingQuery = mapQuery.deepCopy();
            siblingQuery.addProperty("tokenId", sibling.getId().toString());
            check(gson.toJsonTree(NativeAdapter.execute(client, "get_token_details", siblingQuery)).getAsJsonObject()
                    .get("tokenType").getAsString().equals("NPC"), "NPC detail classification");
            check(details.get("campaignId").getAsString().equals(campaign.getId().toString())
                    && details.get("mapId").getAsString().equals(zone.getId().toString())
                    && details.get("tokenId").getAsString().equals(target.getId().toString()), "exact token identity");
            check(details.get("x").getAsInt() == 100 && details.get("y").getAsInt() == 200
                    && !details.get("visible").getAsBoolean() && details.get("layer").getAsString().equals("GM"),
                    "token coordinates/layer/visibility");
            check(details.getAsJsonArray("propertyNames").equals(JsonParser.parseString(
                    "[\"Empty\",\"HP\",\"RawExpression\",\"Unrequested\"]")), "exact stored names only");
            check(details.getAsJsonObject("properties").isEmpty() && details.getAsJsonArray("missingProperties").isEmpty(),
                    "no values by default");
            query.add("properties", JsonParser.parseString(
                    "[\"RawExpression\",\"HP\",\"Empty\",\"hp\",\"Inherited\",\"Missing\"]"));
            details = gson.toJsonTree(NativeAdapter.execute(client, "get_token_details", query)).getAsJsonObject();
            var properties = details.getAsJsonObject("properties");
            check(properties.size() == 3 && properties.get("RawExpression").getAsString().equals(target.getProperty("RawExpression"))
                    && properties.get("HP").getAsString().equals("17") && properties.get("Empty").getAsString().isEmpty(),
                    "requested raw strings only");
            check(details.getAsJsonArray("missingProperties").equals(JsonParser.parseString(
                    "[\"hp\",\"Inherited\",\"Missing\"]")), "missing exact key and inherited default");
            check(target.getPropertyDefault("Inherited").equals("default value"), "fixture default");
            check(!details.toString().contains("secret property"), "unrequested property suppressed");
            var max = new JsonArray();
            for (int i = 0; i < 32; i++) max.add("Unknown" + i);
            query.add("properties", max);
            details = gson.toJsonTree(NativeAdapter.execute(client, "get_token_details", query)).getAsJsonObject();
            check(details.getAsJsonArray("missingProperties").size() == 32, "property limit accepted");
            max.add("Unknown32");
            rejects(() -> NativeAdapter.execute(client, "get_token_details", query));
            for (String invalid : List.of("[\"HP\",\"HP\"]", "[\" \"]", "[4]", "null", "{}")) {
                query.add("properties", JsonParser.parseString(invalid));
                rejects(() -> NativeAdapter.execute(client, "get_token_details", query));
            }
            query.remove("properties");
            var macros = gson.toJsonTree(NativeAdapter.execute(client, "list_token_macros", query))
                    .getAsJsonObject().getAsJsonArray("macros");
            check(macros.size() == 2, "target macros only");
            var identity = macros.get(0).getAsJsonObject();
            check(identity.get("index").getAsInt() == 7 && identity.get("buttonIndex").getAsInt() == 2
                    && identity.get("id").getAsString().equals("identity-1")
                    && identity.get("autoExecute").getAsBoolean() && identity.get("applyToTokens").getAsBoolean(),
                    "native lookup index, ID and button flags");
            check(macros.get(1).getAsJsonObject().get("id").getAsString().isEmpty(), "empty native ID in list");
            check(!macros.toString().contains("command") && !macros.toString().contains("Hidden definition tooltip")
                    && !identity.has("selected") && !identity.has("tokenOwners"), "focused summaries only");
            query.addProperty("index", 7);
            query.addProperty("id", "identity-1");
            var inspected = gson.toJsonTree(NativeAdapter.execute(client, "inspect_token_macro", query)).getAsJsonObject();
            check(inspected.getAsJsonObject("identity").equals(identity), "same macro identity");
            check(!inspected.has("definition") && !inspected.toString().contains(button.getCommand()), "source absent");
            var hints = inspected.getAsJsonObject("sourceHints");
            check(hints.get("analysis").getAsString().equals("lexical candidates")
                    && !hints.get("dependenciesResolved").getAsBoolean()
                    && hints.getAsJsonArray("callNames").asList().stream()
                        .anyMatch(v -> v.getAsString().equals("fixture.addon.attack")), "lexical hints only");
            check(inspected.getAsJsonArray("advertisedLibraries").equals(JsonParser.parseString(
                    "[{\"namespace\":\"fixture.addon\",\"version\":\"1.2\"}]")), "passive identities only");
            query.addProperty("includeSource", false);
            check(!gson.toJsonTree(NativeAdapter.execute(client, "inspect_token_macro", query))
                    .getAsJsonObject().has("definition"), "explicit false suppresses source");
            query.addProperty("includeSource", true);
            inspected = gson.toJsonTree(NativeAdapter.execute(client, "inspect_token_macro", query)).getAsJsonObject();
            check(inspected.getAsJsonObject("definition").get("command").getAsString().equals(button.getCommand())
                    && inspected.getAsJsonObject("definition").get("toolTip").getAsString().equals("Hidden definition tooltip"),
                    "complete definition available explicitly");
            query.addProperty("includeSource", "true");
            rejects(() -> NativeAdapter.execute(client, "inspect_token_macro", query));
            query.remove("includeSource");
            query.addProperty("id", "stale");
            rejects(() -> NativeAdapter.execute(client, "inspect_token_macro", query));
            query.addProperty("id", "identity-1");
            query.addProperty("index", 2);
            rejects(() -> NativeAdapter.execute(client, "inspect_token_macro", query));
            query.addProperty("index", 8);
            query.addProperty("id", "");
            check(gson.toJsonTree(NativeAdapter.execute(client, "inspect_token_macro", query))
                    .getAsJsonObject().getAsJsonObject("identity").get("id").getAsString().isEmpty(), "empty native ID valid");
            query.remove("id");
            rejects(() -> NativeAdapter.execute(client, "inspect_token_macro", query));
            query.addProperty("id", "");
            query.addProperty("tokenId", new GUID().toString());
            for (String operation : List.of("get_token_details", "list_token_macros", "inspect_token_macro"))
                rejects(() -> NativeAdapter.execute(client, operation, query));
            query.addProperty("tokenId", target.getId().toString());
            query.addProperty("mapId", new GUID().toString());
            for (String operation : List.of("list_tokens", "get_token_details", "list_token_macros", "inspect_token_macro"))
                rejects(() -> NativeAdapter.execute(client, operation, query));
            query.addProperty("mapId", zone.getId().toString());
            client.getPlayer().setRole(net.rptools.maptool.model.player.Player.Role.PLAYER);
            for (String operation : List.of("list_tokens", "get_token_details", "list_token_macros", "inspect_token_macro")) {
                try {
                    NativeAdapter.execute(client, operation, query);
                    throw new AssertionError("Non-GM creature query accepted");
                } catch (IllegalStateException expected) {}
            }
            client.getPlayer().setRole(net.rptools.maptool.model.player.Player.Role.GM);
            check(baseline.equals(campaign.toDto()) && baselineSelection.equals(NativeAdapter.selection.state())
                    && target.getProperty("marker") == null, "campaign, selection and execution preserved");
            // Inject malformed/missing native state only into the detached fixture. The normal
            // Token.getType() getter can normalize unsupported values to NPC, so prove both
            // projections report null and never change the original field.
            try {
                var field = Token.class.getDeclaredField("tokenType");
                field.setAccessible(true);
                Object original = field.get(target);
                var observerSerializer = NativeAdapter.class.getDeclaredField("observerGson");
                observerSerializer.setAccessible(true);
                Gson wire = (Gson) observerSerializer.get(null);
                try {
                    for (String unknown : new String[] {null, "", "unsupported-native-type"}) {
                        field.set(target, unknown);
                        var unknownListing = JsonParser.parseString(wire.toJson(NativeAdapter.execute(client, "list_tokens", mapQuery))).getAsJsonArray();
                        var unknownSummary = java.util.stream.StreamSupport.stream(unknownListing.spliterator(), false)
                                .map(JsonElement::getAsJsonObject)
                                .filter(value -> value.get("id").getAsString().equals(target.getId().toString())).findFirst().orElseThrow();
                        check(unknownSummary.get("tokenType").isJsonNull(), "unknown summary classification serializes explicitly");
                        var unknownDetails = JsonParser.parseString(wire.toJson(NativeAdapter.execute(client, "get_token_details", query))).getAsJsonObject();
                        check(unknownDetails.get("tokenType").isJsonNull(), "unknown detail classification serializes explicitly");
                        check(java.util.Objects.equals(field.get(target), unknown), "unknown native value not normalized by read");
                    }
                } finally {
                    field.set(target, original);
                }
            } catch (ReflectiveOperationException error) {
                throw new AssertionError(error);
            }
            check(baseline.equals(campaign.toDto()), "token type fixture restored without side effects");
            // The adapter's public IPC additionally enforces a live transport. Direct
            // execute() above allows deterministic validation on this disconnected fixture.
            try {
                var output = new java.io.StringWriter();
                var protocol = NativeAdapter.class.getDeclaredField("protocol");
                protocol.setAccessible(true);
                protocol.set(null, new java.io.PrintWriter(output));
                var respond = NativeAdapter.class.getDeclaredMethod("respond", MapToolClient.class, String.class);
                respond.setAccessible(true);
                for (String operation : List.of("list_tokens", "get_token_details", "list_token_macros", "inspect_token_macro")) {
                    respond.invoke(null, client, gson.toJson(Map.of("id", operation, "operation", operation, "parameters", query)));
                }
                check(output.toString().lines().map(line -> JsonParser.parseString(line).getAsJsonObject())
                        .filter(response -> !response.get("success").getAsBoolean()
                                && response.getAsJsonObject("error").get("code").getAsString().equals("state_unavailable"))
                        .count() == 4, "IPC rejects disconnected creature queries");
            } catch (ReflectiveOperationException error) {
                throw new AssertionError(error);
            }
        });
    }

    private static void selectionTests(MapToolClient client) throws Exception {
        var output = new java.io.StringWriter();
        var protocol = NativeAdapter.class.getDeclaredField("protocol");
        protocol.setAccessible(true);
        protocol.set(null, new java.io.PrintWriter(output));
        EventQueue.invokeAndWait(() -> {
            client.getPlayer().setRole(net.rptools.maptool.model.player.Player.Role.GM);
            var campaign = new Campaign();
            var zone = new Zone();
            zone.setGrid(new SquareGrid());
            zone.setHasFog(true);
            var first = new Token();
            var second = new Token();
            zone.putToken(first);
            zone.putToken(second);
            campaign.putZone(zone);
            var other = new Zone();
            campaign.putZone(other);
            client.setCampaign(campaign);
            var params = new com.google.gson.JsonObject();
            params.addProperty("mapId", zone.getId().toString());
            NativeAdapter.execute(client, "set_current_map", params);
            var ids = new com.google.gson.JsonArray();
            ids.add(first.getId().toString());
            ids.add(second.getId().toString());
            ids.add(first.getId().toString());
            params.add("tokenIds", ids);
            var result = (Map<?, ?>) NativeAdapter.execute(client, "select_tokens", params);
            check(((java.util.List<?>) result.get("tokenIds")).size() == 2, "native multi selection with fog and duplicates");
            check(output.toString().lines().map(com.google.gson.JsonParser::parseString)
                    .map(com.google.gson.JsonElement::getAsJsonObject)
                    .anyMatch(e -> e.get("event").getAsString().equals("selection_changed")
                            && e.getAsJsonObject("data").getAsJsonArray("tokenIds").size() == 2),
                    "native selection notification" );
            var otherParams = new com.google.gson.JsonObject();
            otherParams.addProperty("mapId", other.getId().toString());
            result = (Map<?, ?>) NativeAdapter.execute(client, "set_current_map", otherParams);
            check(result.get("mapId").equals(other.getId().toString()), "map context changed");
            check(((java.util.List<?>) result.get("tokenIds")).isEmpty(), "map-local selection");
            result = (Map<?, ?>) NativeAdapter.execute(client, "set_current_map", params);
            check(((java.util.List<?>) result.get("tokenIds")).size() == 2, "previous map selection restored");
            var independent = new net.rptools.maptool.client.ui.zone.SelectionModel(zone);
            check(independent.getSelectedTokenIds().isEmpty(), "independent model");
            zone.putToken(Token.fromDto(second.toDto()));
            result = (Map<?, ?>) NativeAdapter.execute(client, "get_selected_tokens", params);
            check(((java.util.List<?>) result.get("tokenIds")).size() == 2, "token replacement retains identity");
            zone.removeTokens(java.util.List.of(first.getId()));
            result = (Map<?, ?>) NativeAdapter.execute(client, "get_selected_tokens", params);
            check(((java.util.List<?>) result.get("tokenIds")).size() == 1, "deleted selection invalidated");
            ids.add(new GUID().toString());
            rejects(() -> NativeAdapter.execute(client, "select_tokens", params));
            result = (Map<?, ?>) NativeAdapter.execute(client, "clear_selection", params);
            check(((java.util.List<?>) result.get("tokenIds")).isEmpty(), "clear selection");
            ids = new com.google.gson.JsonArray();
            ids.add(second.getId().toString());
            params.add("tokenIds", ids);
            NativeAdapter.execute(client, "select_tokens", params);
            campaign.removeZone(zone.getId());
            result = (Map<?, ?>) NativeAdapter.execute(client, "get_current_map", params);
            check(result.get("mapId").equals(""), "removed current map");
            rejects(() -> NativeAdapter.execute(client, "set_current_map", params));
            client.setCampaign(new Campaign());
            result = (Map<?, ?>) NativeAdapter.execute(client, "get_selected_tokens", params);
            check(((java.util.List<?>) result.get("tokenIds")).isEmpty(), "campaign replaced");
        });
    }

    private static JsonObject activity(MapToolClient client, String mapId, String after, Integer limit) {
        var params = new JsonObject();
        params.addProperty("mapId", mapId);
        if (after != null) params.addProperty("after", after);
        if (limit != null) params.addProperty("limit", limit);
        return new Gson().toJsonTree(NativeAdapter.execute(client, "get_recent_activity", params)).getAsJsonObject();
    }

    private static String cursor(JsonObject page) {
        return page.get("nextCursor").getAsString();
    }

    private static void activityTests(MapToolClient client) throws Exception {
        var handler = new ClientMessageHandler(client);
        client.getPlayer().setRole(net.rptools.maptool.model.player.Player.Role.GM);
        var fixture = new Zone();
        fixture.setName("Activity fixture");
        fixture.setGrid(new SquareGrid());
        fixture.setBackgroundPaint(new DrawableColorPaint(0));
        var token = new Token();
        token.setName("Actor");
        token.setProperty("secret", "SENSITIVE_PROPERTY");
        String mapId = fixture.getId().toString(), tokenId = token.getId().toString();
        receive(handler, Message.newBuilder().setPutZoneMsg(PutZoneMsg.newBuilder().setZone(fixture.toDto())));
        var baseline = new String[1];
        EventQueue.invokeAndWait(() -> {
            var page = activity(client, mapId, null, null);
            check(page.getAsJsonArray("events").isEmpty() && !page.get("gap").getAsBoolean(), "initial empty history");
            check(page.get("campaignId").getAsString().equals(client.getCampaign().getId().toString())
                    && page.get("mapId").getAsString().equals(mapId), "activity context");
            var params = new JsonObject();
            params.addProperty("mapId", mapId);
            var encounter = (Map<?, ?>) NativeAdapter.execute(client, "get_encounter", params);
            baseline[0] = cursor(page);
            check(baseline[0].equals(encounter.get("activityCursor")), "same observation point for snapshot and history");
            for (String bad : List.of("", "invalid", " ".repeat(201)))
                rejects(() -> activity(client, mapId, bad, null));
            for (int bad : List.of(0, 51))
                rejects(() -> activity(client, mapId, null, bad));
            rejects(() -> activity(client, mapId, baseline[0].split(":")[0] + ":999", null));
            rejects(() -> activity(client, new GUID().toString(), null, null));
            check(activity(client, mapId, java.util.UUID.randomUUID() + ":0", null)
                    .get("gapReason").getAsString().equals("cursor_reset"), "prior session cursor reset");
        });
        var otherMap = new Zone();
        otherMap.setName("Other activity map");
        otherMap.setGrid(new SquareGrid());
        otherMap.setBackgroundPaint(new DrawableColorPaint(0));
        receive(handler, Message.newBuilder().setPutZoneMsg(PutZoneMsg.newBuilder().setZone(otherMap.toDto())));
        EventQueue.invokeAndWait(() -> check(activity(client, otherMap.getId().toString(), baseline[0], null)
                .get("gapReason").getAsString().equals("cursor_reset"), "wrong map cursor"));
        var put = Message.newBuilder().setPutTokenMsg(PutTokenMsg.newBuilder().setZoneGuid(mapId).setToken(token.toDto()));
        receive(handler, put);
        receive(handler, Message.newBuilder().setStartTokenMoveMsg(StartTokenMoveMsg.newBuilder()
                .setZoneGuid(mapId).setKeyTokenId(tokenId)));
        receive(handler, Message.newBuilder().setUpdateTokenMoveMsg(UpdateTokenMoveMsg.newBuilder()
                .setZoneGuid(mapId).setKeyTokenId(tokenId)));
        receive(handler, Message.newBuilder().setStopTokenMoveMsg(StopTokenMoveMsg.newBuilder()
                .setZoneGuid(mapId).setKeyTokenId(tokenId)));
        receive(handler, property(mapId, tokenId, TokenUpdateDto.setXY, integer(40), integer(50)));
        receive(handler, property(mapId, tokenId, TokenUpdateDto.setProperty, string("secret"), string("SENSITIVE_UPDATE")));
        receive(handler, Message.newBuilder().setUpdateInitiativeMsg(UpdateInitiativeMsg.newBuilder().setList(
                InitiativeListDto.newBuilder().setZoneId(mapId).setCurrent(0).setRound(1)
                        .addTokens(TokenInitiativeDto.newBuilder().setTokenId(tokenId).setState(com.google.protobuf.StringValue.of("SENSITIVE_INIT"))))));
        receive(handler, Message.newBuilder().setUpdateTokenInitiativeMsg(UpdateTokenInitiativeMsg.newBuilder()
                .setZoneGuid(mapId).setTokenGuid(tokenId).setIndex(0).setIsHolding(true)
                .setState(com.google.protobuf.StringValue.of("SENSITIVE_HOLD"))));
        var tip = new String[1];
        EventQueue.invokeAndWait(() -> {
            var collected = new java.util.ArrayList<JsonObject>();
            var after = baseline[0];
            while (true) {
                var page = activity(client, mapId, after, 2);
                check(!page.get("gap").getAsBoolean(), "forward page is contiguous");
                page.getAsJsonArray("events").forEach(event -> collected.add(event.getAsJsonObject()));
                after = cursor(page);
                if (!page.get("hasMore").getAsBoolean()) break;
                check(collected.size() < 6, "forward pagination advances");
            }
            tip[0] = after;
            check(collected.stream().map(e -> e.get("type").getAsString()).toList().equals(
                    List.of("token_added", "token_moved", "token_updated", "initiative_updated", "initiative_updated")),
                    "ordered committed movement, update and initiative observations; no preview");
            long sequence = 0;
            for (var entry : collected) {
                check(entry.get("sequence").getAsLong() == sequence + 1, "contiguous sequence");
                sequence = entry.get("sequence").getAsLong();
                check(entry.get("observedAt").getAsString().endsWith("Z"), "UTC timestamp");
                java.time.Instant.parse(entry.get("observedAt").getAsString());
                check(!entry.toString().contains("SENSITIVE_") && !entry.has("entries")
                        && !entry.has("tokens") && !entry.has("state"), "activity excludes secret fields and initiative order");
            }
            var move = collected.get(1);
            check(move.get("fromX").getAsInt() == 0 && move.get("fromY").getAsInt() == 0
                    && move.get("x").getAsInt() == 40 && move.get("y").getAsInt() == 50, "committed movement coordinates");
            var turn = collected.get(3);
            check(turn.get("turnChanged").getAsBoolean() && turn.get("current").getAsInt() == 0
                    && turn.get("round").getAsInt() == 1 && turn.get("previousCurrent").getAsInt() == -1
                    && turn.get("previousRound").getAsInt() == -1
                    && turn.get("tokenId").getAsString().equals(tokenId), "initiative before and after");
            check(!collected.get(4).get("turnChanged").getAsBoolean()
                    && collected.get(4).get("previousTokenId").getAsString().equals(tokenId), "same turn initiative update");
            check(activity(client, mapId, tip[0], null).getAsJsonArray("events").isEmpty(), "exclusive tip");
        });
        receive(handler, Message.newBuilder().setPutTokenMsg(PutTokenMsg.newBuilder().setZoneGuid(mapId)
                .setToken(token.toDto().toBuilder().setX(70).setY(80))));
        EventQueue.invokeAndWait(() -> {
            var replacement = activity(client, mapId, tip[0], null);
            var events = replacement.getAsJsonArray("events");
            check(events.size() == 1, "full token replacement creates one observation");
            var move = events.get(0).getAsJsonObject();
            check(move.get("type").getAsString().equals("token_moved")
                    && move.get("fromX").getAsInt() == 40 && move.get("fromY").getAsInt() == 50
                    && move.get("x").getAsInt() == 70 && move.get("y").getAsInt() == 80,
                    "full token replacement records movement");
            tip[0] = cursor(replacement);
        });
        receive(handler, Message.newBuilder().setRemoveTokenMsg(RemoveTokenMsg.newBuilder().setZoneGuid(mapId).setTokenGuid(tokenId)));
        EventQueue.invokeAndWait(() -> {
            var removed = activity(client, mapId, tip[0], null).getAsJsonArray("events");
            check(removed.size() == 1 && removed.get(0).getAsJsonObject().get("type").getAsString().equals("token_removed"),
                    "token removal recorded");
        });
        receive(handler, put);
        for (int i = 0; i < 2; i++)
            receive(handler, property(mapId, tokenId, TokenUpdateDto.setXY, integer(i + 1), integer(5)));
        EventQueue.invokeAndWait(() -> tip[0] = cursor(activity(client, mapId, null, null)));
        for (int i = 2; i < 130; i++)
            receive(handler, property(mapId, tokenId, TokenUpdateDto.setXY, integer(i + 1), integer(5)));
        EventQueue.invokeAndWait(() -> {
            var latest = activity(client, mapId, null, null);
            check(latest.getAsJsonArray("events").size() == 25
                    && latest.get("gapReason").getAsString().equals("initial_truncated"), "bounded initial window");
            var retained = activity(client, mapId, tip[0], 50);
            check(!retained.get("gap").getAsBoolean() && retained.get("hasMore").getAsBoolean()
                    && retained.getAsJsonArray("events").size() == 50,
                    "cursor immediately before oldest retained sequence has no gap");
            var expired = activity(client, mapId, baseline[0], 50);
            check(expired.get("gapReason").getAsString().equals("history_expired"), "expired cursor gap");
            check(retained.getAsJsonArray("events").equals(expired.getAsJsonArray("events"))
                    && cursor(retained).equals(cursor(expired)), "oldest retained event appears at both cursor boundaries");
            int count = expired.getAsJsonArray("events").size();
            while (expired.get("hasMore").getAsBoolean()) {
                expired = activity(client, mapId, cursor(expired), 50);
                count += expired.getAsJsonArray("events").size();
                check(count <= 128, "bounded retained history");
            }
            check(count == 128, "expired cursor retrieves entire retained history");
            tip[0] = cursor(expired);
        });
        receive(handler, property(mapId, new GUID().toString(), TokenUpdateDto.setXY, integer(1), integer(2)));
        EventQueue.invokeAndWait(() -> {
            check(NativeEvents.synchronizing(), "activity fixture reconciliation");
            try {
                activity(client, mapId, tip[0], null);
                throw new AssertionError("Activity during reconciliation must fail");
            } catch (IllegalStateException expected) {}
        });
        receive(handler, Message.newBuilder().setPutZoneMsg(PutZoneMsg.newBuilder().setZone(fixture.toDto())));
        EventQueue.invokeAndWait(() -> {
            check(activity(client, mapId, tip[0], null).get("gapReason").getAsString().equals("cursor_reset"),
                    "map replacement invalidates earlier cursors");
            tip[0] = cursor(activity(client, mapId, null, null));
        });
        var replacement = new Campaign();
        replacement.setName("Replacement activity campaign");
        replacement.putZone(fixture);
        receive(handler, Message.newBuilder().setSetCampaignMsg(SetCampaignMsg.newBuilder().setCampaign(replacement.toDto())));
        EventQueue.invokeAndWait(() -> {
            check(activity(client, mapId, tip[0], null).get("gapReason").getAsString().equals("cursor_reset"),
                    "campaign replacement invalidates same-map cursor");
            client.getPlayer().setRole(net.rptools.maptool.model.player.Player.Role.PLAYER);
            try {
                activity(client, mapId, null, null);
                throw new AssertionError("Player activity accepted");
            } catch (IllegalStateException expected) {}
        });
        System.out.println("PASS bounded native activity history, cursors, event privacy, and reconciliation");
    }
    private static void eventTests(MapToolClient client) throws Exception {
        var handler = new ClientMessageHandler(client);
        var output = new java.io.StringWriter();
        var protocol = NativeAdapter.class.getDeclaredField("protocol");
        protocol.setAccessible(true);
        protocol.set(null, new java.io.PrintWriter(output));
        var ready = NativeAdapter.class.getDeclaredField("ready");
        ready.setAccessible(true);
        ready.set(null, true);
        var fixture = new Zone();
        fixture.setGrid(new SquareGrid());
        fixture.setBackgroundPaint(new DrawableColorPaint(0));
        fixture.setName("Fixture map");
        String mapId = fixture.getId().toString();
        var token = new Token();
        token.setName("Original");
        token.setProperty("preserve", "unchanged");
        String tokenId = token.getId().toString();

        // Queue consecutive messages without an intervening query, as the receiver does.
        receive(handler, Message.newBuilder().setPutZoneMsg(PutZoneMsg.newBuilder().setZone(fixture.toDto())));
        var put = Message.newBuilder().setPutTokenMsg(PutTokenMsg.newBuilder().setZoneGuid(mapId).setToken(token.toDto()));
        receive(handler, put);
        receive(handler, put);
        receive(handler, property(mapId, tokenId, TokenUpdateDto.setXY, integer(40), integer(50)));
        receive(handler, property(mapId, tokenId, TokenUpdateDto.setXY, integer(40), integer(50)));
        receive(handler, property(mapId, tokenId, TokenUpdateDto.setProperty, string("HP"), string("17")));
        receive(handler, property(mapId, tokenId, TokenUpdateDto.setName, string("Renamed")));
        receive(handler, property(mapId, tokenId, TokenUpdateDto.setVisible, TokenPropertyValueDto.newBuilder().setBoolValue(false).build()));
        receive(handler, property(mapId, tokenId, TokenUpdateDto.setLayer, string("GM")));
        EventQueue.invokeAndWait(() -> {
            var zone = client.getCampaign().getZone(fixture.getId());
            check(zone.getAllTokens().size() == 1, "duplicate put does not duplicate token");
            var actual = zone.getToken(token.getId());
            check(actual.getX() == 40 && actual.getY() == 50, "ordered committed movement");
            check("17".equals(actual.getProperty("HP")) && "unchanged".equals(actual.getProperty("preserve")), "property preservation");
            check(actual.getName().equals("Renamed") && !actual.isVisible() && actual.getLayer() == Zone.Layer.GM, "rename, visibility, layer");
            var params = new com.google.gson.JsonObject();
            params.addProperty("mapId", mapId);
            params.addProperty("tokenId", tokenId);
            check(((Map<?, ?>) NativeAdapter.execute(client, "get_token", params)).get("x").equals(40), "query on EDT");
        });
        receive(handler, Message.newBuilder().setUpdateInitiativeMsg(UpdateInitiativeMsg.newBuilder().setList(
                InitiativeListDto.newBuilder().setZoneId(mapId).setCurrent(1).setRound(2)
                        .addTokens(TokenInitiativeDto.newBuilder().setTokenId(tokenId))
                        .addTokens(TokenInitiativeDto.newBuilder().setTokenId(tokenId)))));
        receive(handler, Message.newBuilder().setUpdateTokenInitiativeMsg(UpdateTokenInitiativeMsg.newBuilder()
                .setZoneGuid(mapId).setTokenGuid(tokenId).setIndex(0).setIsHolding(true)
                .setState(com.google.protobuf.StringValue.of("12"))));
        receive(handler, Message.newBuilder().setRenameZoneMsg(RenameZoneMsg.newBuilder().setZoneGuid(mapId).setName("Renamed map")));
        receive(handler, Message.newBuilder().setSetZoneVisibilityMsg(SetZoneVisibilityMsg.newBuilder().setZoneGuid(mapId).setIsVisible(false)));
        var player = PlayerDto.newBuilder().setName("fixture-player").setRole("PLAYER").setZoneGuid(mapId);
        receive(handler, Message.newBuilder().setPlayerConnectedMsg(PlayerConnectedMsg.newBuilder().setPlayer(player)));
        receive(handler, Message.newBuilder().setMessageMsg(MessageMsg.newBuilder().setMessage(TextMessageDto.newBuilder().setSource("fixture-player").setMessage("hello"))));
        EventQueue.invokeAndWait(() -> {
            var zone = client.getCampaign().getZone(fixture.getId());
            check(zone.getName().equals("Renamed map") && !zone.isVisible(), "map rename and visibility");
            check(zone.getInitiativeList().getRound() == 2 && zone.getInitiativeList().getTokenInitiative(0).isHolding(), "initiative delta");
            encounterTests(client, zone, tokenId);
            check(client.isPlayerConnected("fixture-player"), "roster addition");
        });
        receive(handler, Message.newBuilder().setPlayerDisconnectedMsg(PlayerDisconnectedMsg.newBuilder().setPlayer(player)));
        var remove = Message.newBuilder().setRemoveTokenMsg(RemoveTokenMsg.newBuilder().setZoneGuid(mapId).setTokenGuid(tokenId));
        receive(handler, remove);
        receive(handler, remove);
        EventQueue.invokeAndWait(() -> {
            check(client.getCampaign().getZone(fixture.getId()).getAllTokens().isEmpty(), "idempotent deletion");
            check(!client.isPlayerConnected("fixture-player"), "roster removal");
        });
        // A missing target triggers native GetZone and blocks state queries until a
        // same-map PutZone arrives. In this disconnected fixture we inject the response.
        receive(handler, property(mapId, tokenId, TokenUpdateDto.setXY, integer(1), integer(2)));
        EventQueue.invokeAndWait(() -> {
            check(NativeEvents.synchronizing(), "missing token schedules reconciliation");
            var params = new com.google.gson.JsonObject();
            params.addProperty("mapId", mapId);
            var result = (Map<?, ?>) NativeAdapter.execute(client, "get_observer_status", new com.google.gson.JsonObject());
            check(result.get("synchronizing").equals(true) && result.containsKey("campaign")
                    && result.get("campaign") == null && !result.containsKey("windows"), "observer status during reconciliation");
            try {
                var respond = NativeAdapter.class.getDeclaredMethod("respond", MapToolClient.class, String.class);
                respond.setAccessible(true);
                respond.invoke(null, client, "{\"id\":\"observer-fixture\",\"operation\":\"get_observer_status\",\"parameters\":{}}");
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError(failure);
            }
            check(output.toString().contains("\"campaign\":null"), "explicit null campaign on the wire");
            try {
                NativeAdapter.execute(client, "get_encounter", params);
                throw new AssertionError("Encounter during reconciliation must fail");
            } catch (IllegalStateException expected) {}
            try {
                NativeAdapter.execute(client, "list_maps", new com.google.gson.JsonObject());
                throw new AssertionError("Queries during reconciliation must fail");
            } catch (IllegalStateException expected) {}
            params.addProperty("tokenId", tokenId);
            for (String operation : List.of("list_tokens", "get_token_details", "list_token_macros", "inspect_token_macro")) {
                try {
                    NativeAdapter.execute(client, operation, params);
                    throw new AssertionError("Creature query during reconciliation must fail");
                } catch (IllegalStateException expected) {}
            }
        });
        fixture.putToken(token);
        receive(handler, Message.newBuilder().setPutZoneMsg(PutZoneMsg.newBuilder().setZone(fixture.toDto())));
        EventQueue.invokeAndWait(() -> {
            check(!NativeEvents.synchronizing(), "authoritative map completes reconciliation");
            check(client.getCampaign().getZone(fixture.getId()).getToken(token.getId()) != null, "map replacement");
        });
        receive(handler, Message.newBuilder().setRemoveZoneMsg(RemoveZoneMsg.newBuilder().setZoneGuid(mapId)));
        receive(handler, Message.newBuilder().setSetZoneGridSizeMsg(SetZoneGridSizeMsg.newBuilder().setZoneGuid(mapId).setSize(100)));
        EventQueue.invokeAndWait(() -> {
            check(client.getCampaign().getZone(fixture.getId()) == null, "map removed");
            check(StageOne.failure.get() == null, "late grid update for removed map is harmless");
        });
        var replacement = new Campaign();
        replacement.setName("Replacement");
        receive(handler, Message.newBuilder().setSetCampaignMsg(SetCampaignMsg.newBuilder().setCampaign(replacement.toDto())));
        EventQueue.invokeAndWait(() -> {
            check(client.getCampaign().getId().equals(replacement.getId()), "campaign replacement");
            check(client.getCampaign().getZones().isEmpty(), "map removal");
            check(StageOne.failure.get() == null, "normal events remain supported: " + StageOne.failure.get());
        });
        var events = output.toString();
        for (String event : java.util.List.of("map_added", "token_added", "token_updated", "token_moved",
                "initiative_updated", "player_connected", "chat", "player_disconnected", "token_removed",
                "map_updated", "map_removed", "map_sync_pending", "map_reconciled", "campaign_changed"))
            check(events.contains("\"event\":\"" + event + "\""), "IPC event " + event);
        receive(handler, Message.newBuilder().setExecLinkMsg(ExecLinkMsg.newBuilder().setLink("never execute").setTarget("someone else")));
        EventQueue.invokeAndWait(() -> check(StageOne.failure.get() == null, "peer macro targeting another player is ignored"));
        receive(handler, Message.newBuilder().setExecLinkMsg(ExecLinkMsg.newBuilder().setLink("never execute").setTarget("all")));
        EventQueue.invokeAndWait(() -> check(StageOne.failure.get() != null, "unsupported execution invalidates session"));
        StageOne.failure.set(null);
        handler.handleMessage("fixture", new byte[] {(byte) 0xff});
        EventQueue.invokeAndWait(() -> check(StageOne.failure.get().equals("Malformed native message"), "malformed event invalidates session"));
        System.out.println("PASS native event synchronization, ordering, replacement, and terminal guards");
    }

    private static void encounterTests(MapToolClient client, Zone zone, String tokenId) {
        var params = new com.google.gson.JsonObject();
        params.addProperty("mapId", zone.getId().toString());
        var result = (Map<?, ?>) NativeAdapter.execute(client, "get_encounter", params);
        var entries = (java.util.List<?>) result.get("entries");
        check(result.get("campaignId").equals(client.getCampaign().getId().toString())
                && result.get("mapId").equals(zone.getId().toString())
                && result.get("mapName").equals("Renamed map")
                && result.get("round").equals(2) && result.get("current").equals(1), "encounter context");
        check(entries.equals(java.util.List.of(
                Map.of("index", 0, "tokenId", tokenId, "name", "Renamed", "holding", true, "state", "12"),
                Map.of("index", 1, "tokenId", tokenId, "name", "Renamed", "holding", false, "state", ""))),
                "encounter occurrence ordering, duplicate IDs, and live name");
        var saved = zone.getInitiativeList();
        var dto = saved.toDto();
        try {
            for (var invalid : java.util.List.of(dto.toBuilder().setCurrent(-2).build(),
                    dto.toBuilder().setCurrent(entries.size()).build(),
                    dto.toBuilder().setTokens(0, TokenInitiativeDto.newBuilder().setTokenId(new GUID().toString())).build())) {
                var list = InitiativeList.fromDto(invalid);
                list.setZone(zone);
                zone.setInitiativeList(list);
                try {
                    NativeAdapter.execute(client, "get_encounter", params);
                    throw new AssertionError("Invalid initiative snapshot accepted");
                } catch (IllegalStateException expected) {}
            }
            var empty = InitiativeList.fromDto(dto.toBuilder().setCurrent(-1).setRound(-1).clearTokens().build());
            empty.setZone(zone);
            zone.setInitiativeList(empty);
            result = (Map<?, ?>) NativeAdapter.execute(client, "get_encounter", params);
            check(result.get("current").equals(-1) && result.get("round").equals(-1)
                    && ((java.util.List<?>) result.get("entries")).isEmpty(), "empty encounter without a turn");
        } finally {
            zone.setInitiativeList(saved);
        }
        params.addProperty("mapId", new GUID().toString());
        rejects(() -> NativeAdapter.execute(client, "get_encounter", params));
    }

    private static void terminalEventTest(MapToolClient client, String scenario) throws Exception {
        var handler = new ClientMessageHandler(client);
        if (scenario.equals("unknown")) {
            // A future oneof field is preserved as an unknown protobuf field and does
            // not select a known MessageTypeCase.
            handler.handleMessage("fixture", new byte[] {(byte) 0xa0, 0x06, 0x01});
            EventQueue.invokeAndWait(() -> check(StageOne.failure.get().contains("Unsupported native event"), "unknown event invalidates session"));
        } else if (scenario.equals("malformed")) {
            var zone = new Zone();
            zone.setGrid(new SquareGrid());
            zone.setBackgroundPaint(new DrawableColorPaint(0));
            zone.setName("Malformed fixture");
            String mapId = zone.getId().toString();
            var token = new Token();
            token.setName("Token");
            zone.putToken(token);
            receive(handler, Message.newBuilder().setPutZoneMsg(PutZoneMsg.newBuilder().setZone(zone.toDto())));
            receive(handler, property(mapId, token.getId().toString(), TokenUpdateDto.setXY, string("wrong type"), integer(50)));
            EventQueue.invokeAndWait(() -> {
                check(StageOne.failure.get() != null, "malformed property invalidates session");
                check(client.getCampaign().getZone(zone.getId()).getToken(token.getId()).getY() == 0, "malformed update did not partially mutate token");
            });
        } else throw new AssertionError("Unknown test scenario");
        System.out.println("PASS terminal native event: " + scenario);
    }

    private static void receive(ClientMessageHandler handler, Message.Builder message) {
        handler.handleMessage("fixture", message.build().toByteArray());
    }

    private static Message.Builder property(String map, String token, TokenUpdateDto update, TokenPropertyValueDto... values) {
        return Message.newBuilder().setUpdateTokenPropertyMsg(UpdateTokenPropertyMsg.newBuilder()
                .setZoneGuid(map).setTokenGuid(token).setProperty(update).addAllValues(java.util.List.of(values)));
    }

    private static TokenPropertyValueDto integer(int value) {
        return TokenPropertyValueDto.newBuilder().setIntValue(value).build();
    }

    private static TokenPropertyValueDto string(String value) {
        return TokenPropertyValueDto.newBuilder().setStringValue(value).build();
    }

    private static void check(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
    }

    private static void rejects(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected configuration rejection");
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
    }
}
