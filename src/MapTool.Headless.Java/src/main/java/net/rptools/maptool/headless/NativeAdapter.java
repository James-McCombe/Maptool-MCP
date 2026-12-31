// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.*;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import net.rptools.clientserver.ConnectionFactory;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.*;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.player.LocalPlayer;

/** One native session with a line-delimited JSON control channel. */
public final class NativeAdapter {
    private static final Gson gson = new Gson();
    private static final Gson observerGson = new GsonBuilder().serializeNulls().create();
    private static PrintWriter protocol;
    private static volatile boolean ready;
    private static NativeMutationIpc mutation;
    static final NativeSelection selection = new NativeSelection();
    private static final BlockingQueue<String> requests = new LinkedBlockingQueue<>();

    public static void main(String[] args) {
        initializeProtocol();
        int exit = 1;
        try {
            exit = run(Configuration.load(args, System.getenv()));
        } catch (Exception | LinkageError error) {
            event("runtime_error", Map.of("reason", error.getClass().getSimpleName()));
        }
        System.exit(exit);
    }

    private static void initializeProtocol() {
        protocol = new PrintWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8), true);
        System.setOut(System.err);
    }

    // Isolated integration tests supply a restricted transport. The adapter lifecycle,
    // control stream, approval checks and production opt-in requirements are identical.
    static int launch(Configuration config, LocalPlayer player, Connection connection) throws Exception {
        initializeProtocol();
        return run(config, player, connection);
    }

    // Only a compiled isolated launcher can supply both the restricted client and its fixture.
    // There is deliberately no Configuration, environment or request switch for this profile.
    static int launch(Configuration config, Connection connection, NativeMutationIpc.Fixture fixture) throws Exception {
        if (config.mutationScope() != null || !"127.0.0.1".equals(config.host())
                || !Boolean.getBoolean("maptool.mcpObserver") || !(fixture instanceof MapToolClient client)
                || !config.username().equals(client.getPlayer().getName()))
            throw new IllegalArgumentException("Invalid isolated fixture");
        requireIsolatedLauncher();
        initializeProtocol();
        return runClient(config, connection, client, fixture);
    }

    private static synchronized void send(Object message) {
        protocol.println(gson.toJson(message));
    }

    private static synchronized void sendObserverStatus(Object message) {
        protocol.println(observerGson.toJson(message));
    }

    static void event(String name, Object data) {
        if (protocol != null) send(Map.of("event", name, "data", data, "version", 1));
    }

    static void heartbeat() {
        if (ready) event("heartbeat", Map.of("queued", true));
    }

    private static boolean chatAvailable(MapToolClient client) {
        return ready && StageOne.stopping.getCount() != 0 && StageOne.failure.get() == null
                && client.getConnection().isAlive() && client.getState() == MapToolClient.State.Connected
                && client.getPlayer().isGM();
    }

    static boolean pathPreviewAvailable(MapToolClient client) {
        return ready && StageOne.stopping.getCount() != 0 && StageOne.failure.get() == null
                && StageOne.campaignGeneration() > 0 && client.getCampaign() != null
                && client.getConnection().isAlive() && client.getState() == MapToolClient.State.Connected
                && client.getPlayer().isGM() && client.getPlayerList().stream().anyMatch(player ->
                        player.getName().equals(client.getPlayer().getName()) && player.isGM());
    }

    public static void chat(MapToolClient client, net.rptools.maptool.server.proto.TextMessageDto message) {
        if (chatAvailable(client))
            NativeChat.append(client.getCampaign(), client.getPlayer().getName(), message);
        else
            NativeChat.clear();
        if (ready && !Boolean.getBoolean("maptool.mcpObserver")) event("chat", Map.of("source", message.getSource(),
                "channel", message.getChannel(), "message", message.getMessage(),
                "target", message.hasTarget() ? message.getTarget().getValue() : ""));
    }

    public static void campaignUpdated(MapToolClient client) {
        if (ready) event("campaign_changed", campaign(client));
    }

    private static void readInput() {
        try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            for (String line; (line = input.readLine()) != null;) requests.put(line);
        } catch (IOException | InterruptedException ignored) {
            // Losing the parent ends this session.
        } finally {
            StageOne.stopping.countDown();
            StageOne.campaignReady.countDown();
        }
    }

    static int run(Configuration config) throws Exception {
        requireIsolatedLauncher();
        config.requireMutationMode();
        var player = new LocalPlayer(config.username(), System.getenv("MAPTOOL_GM_PASSWORD"));
        var connection = ConnectionFactory.getInstance().createConnection(player.getName(),
                new RemoteServerConfig.Socket(config.host(), config.port()));
        return run(config, player, connection);
    }

    private static void requireIsolatedLauncher() {
        if (!GraphicsEnvironment.isHeadless() || !Boolean.getBoolean("maptool.stageOne")
                || System.getProperty("MAPTOOL_DATADIR") == null)
            throw new IllegalArgumentException("Use isolated launcher");
    }

    private static int run(Configuration config, LocalPlayer player, Connection connection) throws Exception {
        requireIsolatedLauncher();
        config.requireMutationMode();
        if (!config.username().equals(player.getName()))
            throw new IllegalArgumentException("Invalid native player");
        return runClient(config, connection, new MapToolClient(player, connection), null);
    }

    private static int runClient(Configuration config, Connection connection, MapToolClient client,
                                 NativeMutationIpc.Fixture fixture) throws Exception {
        MapTool.initializeStageOne(client);
        var hook = new Thread(client::close, "adapter-shutdown");
        Runtime.getRuntime().addShutdownHook(hook);
        var reader = new Thread(NativeAdapter::readInput, "adapter-input");
        reader.setDaemon(true);
        reader.start();
        try {
            client.start();
            if (!StageOne.campaignReady.await(config.timeoutSeconds(), TimeUnit.SECONDS))
                StageOne.fail("Campaign initialization timeout");
            if (StageOne.stopping.getCount() != 0 && StageOne.failure.get() == null) {
                EventQueue.invokeAndWait(() -> {
                    if (!client.getPlayer().isGM() || !client.getConnection().isAlive()
                            || client.getState() != MapToolClient.State.Connected
                            || Window.getWindows().length != 0
                            || client.getPlayerList().stream().noneMatch(p ->
                                p.getName().equals(config.username()) && p.isGM())) {
                        StageOne.fail("Native GM readiness verification failed");
                        return;
                    }
                    NativeChat.clear();
                    ready = true;
                    mutation = fixture == null ? NativeMutationIpc.activate(client, config)
                            : NativeMutationIpc.activateFixture(client, fixture);
                    event("connection_established", status(client));
                    event("campaign_initialized", campaign(client));
                    event("ready", status(client));
                });
            }
            while (StageOne.stopping.getCount() != 0 && StageOne.failure.get() == null) {
                if (!connection.isAlive()) {
                    StageOne.fail("Unexpected server disconnect");
                    break;
                }
                String line = requests.poll(200, TimeUnit.MILLISECONDS);
                if (line != null) EventQueue.invokeAndWait(() -> respond(client, line));
            }
            if (StageOne.failure.get() != null) {
                if (!connection.isAlive()) event("connection_lost", Map.of("connected", false));
                event("runtime_error", Map.of("reason", StageOne.failure.get()));
                return 1;
            }
            return 0;
        } finally {
            ready = false;
            StageOne.stopping.countDown();
            EventQueue.invokeAndWait(() -> {
                if (mutation != null) mutation.close();
                NativePathPreview.close();
                NativeLibraryAssets.close();
                NativeGameData.clear();
                NativeActivity.clear();
                NativeChat.clear();
            });
            try {
                try {
                    NativePathPreview.awaitCleanup();
                    // Drain the preview's EDT completion before announcing disconnection.
                    EventQueue.invokeAndWait(() -> {});
                } finally {
                    NativeLibraryAssets.awaitVerificationCleanup();
                }
            } finally {
                client.close();
            }
            Runtime.getRuntime().removeShutdownHook(hook);
            event("disconnected", Map.of("transportAlive", client.getConnection().isAlive()));
        }
    }

    static void observeMutationScope() {
        if (mutation != null) mutation.observeScope();
    }

    static Map<String, Object> status(MapToolClient client) {
        return Map.of("connected", client.getConnection().isAlive() && StageOne.failure.get() == null,
                "role", client.getPlayer().isGM() ? "GM" : "PLAYER",
                "state", client.getState().name(), "windows", Window.getWindows().length,
                "synchronizing", NativeEvents.synchronizing(),
                "passiveRuntimeReady", StageOne.passiveRuntimeReady(),
                "executionReady", false,
                "gameDataStatus", NativeGameData.status());
    }

    static Map<String, Object> campaign(MapToolClient client) {
        var c = client.getCampaign();
        return Map.of("id", c.getId().toString(), "name", Objects.toString(c.getName(), ""),
                "mapCount", c.getZones().size(), "landingMapId", Objects.toString(c.getLandingMapId(), ""));
    }

    private static Map<String, Object> observerStatus(MapToolClient client) {
        var result = new LinkedHashMap<>(status(client));
        result.remove("windows");
        boolean available = Boolean.TRUE.equals(result.get("connected"))
                && !Boolean.TRUE.equals(result.get("synchronizing")) && client.getCampaign() != null;
        result.put("campaign", available ? campaign(client) : null);
        return result;
    }

    private static Map<String, Object> encounter(MapToolClient client, JsonObject parameters) {
        var campaign = client.getCampaign();
        var mapId = parameters.getAsJsonPrimitive("mapId");
        if (mapId == null || !mapId.isString()) throw new IllegalArgumentException("Map ID required");
        var zone = campaign.getZones().stream()
                .filter(z -> z.getId().toString().equals(mapId.getAsString())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown map"));
        var list = zone.getInitiativeList();
        int current = list.getCurrent();
        if (current < -1 || current >= list.getSize())
            throw new IllegalStateException("Invalid current initiative index");
        var entries = new ArrayList<Map<String, Object>>();
        for (int index = 0; index < list.getSize(); index++) {
            var entry = list.getTokenInitiative(index);
            var token = zone.getToken(entry.getId());
            if (token == null) throw new IllegalStateException("Unresolved initiative token");
            entries.add(Map.of("index", index, "tokenId", entry.getId().toString(),
                    "name", token.getName(), "holding", entry.isHolding(),
                    "state", Objects.toString(entry.getState(), "")));
        }
        return Map.of("campaignId", campaign.getId().toString(), "mapId", zone.getId().toString(),
                "mapName", zone.getName(), "round", list.getRound(), "current", current, "entries", entries,
                "activityCursor", NativeActivity.cursor(campaign, zone));
    }

    static String requireString(JsonObject parameters, String key) {
        var value = parameters.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("Invalid " + key);
        return value.getAsString();
    }

    private static Zone queryMap(Campaign campaign, JsonObject parameters) {
        String mapId = requireString(parameters, "mapId");
        var zone = campaign.getZone(GUID.valueOf(mapId));
        if (zone == null || !zone.getId().toString().equals(mapId))
            throw new IllegalArgumentException("Unknown map");
        return zone;
    }

    private static String tokenType(Token token) {
        // MapTool 1.18.9's getType() writes NPC back for an unsupported stored value.
        // Read the pinned native field without triggering that normalization or serializing
        // unrelated token data. An unavailable or unrecognized value stays unknown.
        try {
            var field = Token.class.getDeclaredField("tokenType");
            if (!field.trySetAccessible()) return null;
            var raw = field.get(token);
            if (Token.Type.PC.name().equals(raw)) return Token.Type.PC.name();
            if (Token.Type.NPC.name().equals(raw)) return Token.Type.NPC.name();
        } catch (ReflectiveOperationException | SecurityException ignored) {
            // The classification is optional metadata if the pinned field is inaccessible.
        }
        return null;
    }

    private static Map<String, Object> tokenSummary(Token token) {
        var result = new LinkedHashMap<String, Object>(Map.of("name", token.getName(),
                "x", token.getX(), "y", token.getY(), "visible", token.isVisible(),
                "layer", token.getLayer().name()));
        result.put("tokenType", tokenType(token));
        return result;
    }

    private static Map<String, Object> tokenDetails(Token token, JsonObject parameters) {
        var requested = new LinkedHashSet<String>();
        if (parameters.has("properties")) {
            var values = parameters.get("properties");
            if (!values.isJsonArray() || values.getAsJsonArray().size() > 32)
                throw new IllegalArgumentException("Invalid property names");
            for (var value : values.getAsJsonArray()) {
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                        || value.getAsString().isBlank() || !requested.add(value.getAsString()))
                    throw new IllegalArgumentException("Invalid or duplicate property name");
            }
        }
        // The native token map is case-insensitive. Use the stored spellings to support
        // exact name lookup, then use the same raw string conversion as Token.toDto().
        var names = new HashSet<>(token.getPropertyNamesRaw());
        var properties = new LinkedHashMap<String, String>();
        var missing = new ArrayList<String>();
        for (String name : requested) {
            if (names.contains(name)) properties.put(name, Objects.toString(token.getProperty(name), ""));
            else missing.add(name);
        }
        var result = tokenSummary(token);
        result.put("propertyNames", names.stream().sorted().toList());
        result.put("properties", properties);
        result.put("missingProperties", missing);
        return result;
    }

    static Object execute(MapToolClient client, String operation, JsonObject parameters) {
        if (StageOne.failure.get() != null) throw new IllegalStateException("Native session invalid");
        if (NativeEvents.synchronizing() && !Set.of("get_status", "get_observer_status", "get_runtime_info",
                "cancel_movement_path", "shutdown").contains(operation))
            throw new IllegalStateException("Map reconciliation pending");
        return switch (operation) {
            case "list_macros" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                yield NativeMacros.list(client.getCampaign(), selection.state(), parameters);
            }
            case "inspect_macro" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                yield NativeMacros.inspect(client.getCampaign(), selection.state(), parameters);
            }
            case "list_add_on_libraries" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                yield NativeAddOns.list();
            }
            case "get_add_on_archive" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                yield NativeLibraryAssets.request(parameters, client.getServerCommand()::getAsset);
            }
            case "inspect_add_on_script" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                yield NativeLibraryAssets.inspect(parameters);
            }
            case "cancel_add_on_archive" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                yield NativeLibraryAssets.cancel(parameters);
            }
            case "cancel_movement_path" -> NativePathPreview.cancel(parameters);
            case "get_current_map", "set_current_map", "get_selected_tokens", "select_tokens", "clear_selection" -> selection.execute(client, operation, parameters);
            case "get_status" -> status(client);
            case "get_observer_status" -> observerStatus(client);
            case "get_encounter" -> encounter(client, parameters);
            case "get_map_geometry" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                var campaign = client.getCampaign();
                yield NativeSpatial.mapGeometry(campaign, queryMap(campaign, parameters));
            }
            case "get_distance", "find_tokens_in_area" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                var campaign = client.getCampaign();
                var zone = queryMap(campaign, parameters);
                yield operation.equals("get_distance") ? NativeDistances.distance(client, campaign, zone, parameters)
                        : NativeDistances.findTokens(client, campaign, zone, parameters);
            }
            case "check_movement_segment" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                var campaign = client.getCampaign();
                var zone = queryMap(campaign, parameters);
                yield NativeTopology.checkSegment(client, campaign, zone, parameters);
            }
            case "get_vision_context" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                var campaign = client.getCampaign();
                var zone = queryMap(campaign, parameters);
                yield NativeVision.context(client, campaign, zone, parameters);
            }
            case "get_recent_activity" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                var campaign = client.getCampaign();
                var zone = queryMap(campaign, parameters);
                yield NativeActivity.recent(campaign, zone, parameters);
            }
            case "get_recent_chat" -> {
                if (!chatAvailable(client)) {
                    NativeChat.clear();
                    throw new IllegalStateException("GM chat history unavailable");
                }
                yield NativeChat.recent(client.getCampaign(), client.getPlayer().getName(), parameters);
            }
            case "get_campaign_info" -> campaign(client);
            case "get_runtime_info" -> Map.of("mapToolVersion", MapTool.getVersion().toString(),
                    "adapterVersion", 1, "javaVersion", System.getProperty("java.version"));
            case "list_maps" -> client.getCampaign().getZones().stream()
                    .map(z -> Map.of("id", z.getId().toString(), "name", z.getName(),
                            "tokenCount", z.getAllTokens().size(), "visible", z.isVisible(),
                            "playerAlias", Objects.toString(z.getPlayerAlias(), ""),
                            "hasFog", z.hasFog(), "vision", z.getVisionType().name(),
                            "gridSize", z.getGrid().getSize())).toList();
            case "list_tokens" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                var zone = queryMap(client.getCampaign(), parameters);
                yield zone.getAllTokens().stream().map(t -> {
                    var result = tokenSummary(t);
                    result.put("id", t.getId().toString());
                    return result;
                }).toList();
            }
            case "get_token_details", "list_token_macros", "inspect_token_macro", "get_token_footprint" -> {
                if (!client.getPlayer().isGM()) throw new IllegalStateException("GM session required");
                var campaign = client.getCampaign();
                var zone = queryMap(campaign, parameters);
                String tokenId = requireString(parameters, "tokenId");
                var token = zone.getToken(GUID.valueOf(tokenId));
                if (token == null || !token.getId().toString().equals(tokenId))
                    throw new IllegalArgumentException("Unknown token");
                if (operation.equals("get_token_footprint"))
                    yield NativeSpatial.tokenFootprint(campaign, zone, token);
                var result = new LinkedHashMap<String, Object>();
                result.put("campaignId", campaign.getId().toString());
                result.put("mapId", zone.getId().toString());
                result.put("tokenId", tokenId);
                switch (operation) {
                    case "get_token_details" -> result.putAll(tokenDetails(token, parameters));
                    case "list_token_macros" -> result.put("macros", NativeMacros.listToken(token));
                    case "inspect_token_macro" -> result.putAll(NativeMacros.inspectToken(token, parameters));
                }
                yield result;
            }
            case "get_token" -> {
                var zone = client.getCampaign().getZone(net.rptools.maptool.model.GUID.valueOf(parameters.get("mapId").getAsString()));
                var token = zone.getToken(net.rptools.maptool.model.GUID.valueOf(parameters.get("tokenId").getAsString()));
                yield Map.of("id", token.getId().toString(), "name", token.getName(), "x", token.getX(), "y", token.getY(),
                        "visible", token.isVisible(), "layer", token.getLayer().name(), "properties", token.toDto().getPropertiesMap());
            }
            case "get_initiative" -> {
                var zone = client.getCampaign().getZone(net.rptools.maptool.model.GUID.valueOf(parameters.get("mapId").getAsString()));
                var list = zone.getInitiativeList();
                yield Map.of("round", list.getRound(), "current", list.getCurrent(),
                        "entries", java.util.stream.IntStream.range(0, list.getSize()).mapToObj(i -> {
                            var entry = list.getTokenInitiative(i);
                            return Map.of("tokenId", entry.getId().toString(), "holding", entry.isHolding(),
                                    "state", Objects.toString(entry.getState(), ""));
                        }).toList());
            }
            case "shutdown" -> Map.of("accepted", true);
            default -> throw new IllegalArgumentException("Unknown operation");
        };
    }

    static void respond(MapToolClient client, String line) {
        String id = "";
        try {
            var request = JsonParser.parseString(line).getAsJsonObject();
            if (!request.get("id").getAsJsonPrimitive().isString()) throw new IllegalArgumentException();
            id = request.get("id").getAsString();
            if (NativePathPreview.hasRequest(id)) return;
            if (!request.get("operation").getAsJsonPrimitive().isString()) throw new IllegalArgumentException();
            String operation = request.get("operation").getAsString();
            if (id.isBlank()) throw new IllegalArgumentException();
            var parameters = request.getAsJsonObject("parameters");
            if (parameters == null) throw new IllegalArgumentException();
            if (NativeMutationIpc.handles(operation)) {
                if (mutation == null) throw new IllegalStateException("Mutation unavailable");
                final String responseId = id;
                mutation.respond(operation, parameters, result -> sendObserverStatus(
                        Map.of("id", responseId, "success", true, "result", result)));
                return;
            }
            if (operation.equals("preview_movement_path")) {
                NativePathPreview.start(client, id, parameters, NativeAdapter::sendObserverStatus);
                return;
            }
            if (operation.equals("get_reachable_cells")) {
                NativePathPreview.startReachability(client, id, parameters, NativeAdapter::sendObserverStatus);
                return;
            }
            if (Set.of("get_encounter", "get_recent_activity", "list_maps", "list_tokens", "get_token_details",
                    "list_token_macros", "inspect_token_macro", "get_map_geometry", "get_token_footprint",
                    "get_distance", "find_tokens_in_area", "check_movement_segment", "get_vision_context").contains(operation)
                    && !client.getConnection().isAlive())
                throw new IllegalStateException("Native transport unavailable");
            Object result = execute(client, operation, parameters);
            var response = Map.of("id", id, "success", true, "result", result);
            if (Set.of("get_observer_status", "get_map_geometry", "get_token_footprint",
                    "get_distance", "find_tokens_in_area", "check_movement_segment", "get_vision_context",
                    "list_tokens", "get_token_details").contains(operation))
                sendObserverStatus(response);
            else send(response);
            if (operation.equals("shutdown")) {
                NativeChat.clear();
                StageOne.stopping.countDown();
            }
        } catch (IllegalStateException error) {
            send(Map.of("id", id, "success", false,
                    "error", Map.of("code", "state_unavailable", "message", "Native campaign state unavailable")));
        } catch (RuntimeException error) {
            send(Map.of("id", id, "success", false,
                    "error", Map.of("code", "invalid_request", "message", "Invalid or unsupported request")));
        }
    }
}
