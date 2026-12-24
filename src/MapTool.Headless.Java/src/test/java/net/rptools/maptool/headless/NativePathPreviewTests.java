// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.*;
import java.awt.EventQueue;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.geom.Area;
import java.awt.geom.Point2D;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.walker.WalkerMetric;
import net.rptools.maptool.client.walker.astar.PathPreview;
import net.rptools.maptool.client.walker.astar.PathReachability;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.model.topology.Wall;
import net.rptools.maptool.model.topology.WallTopology;
import net.rptools.maptool.server.Mapper;
import net.rptools.maptool.server.ServerCommand;
import net.rptools.maptool.server.ServerPolicy;
import net.rptools.maptool.server.proto.*;
import static net.rptools.maptool.headless.NativeSpatialTests.*;

/** Synthetic connected preview requests, native event ordering, and worker lifecycle. */
public final class NativePathPreviewTests {
    private static final Gson GSON = new Gson();
    private static final String PREVIEW = "preview_movement_path";
    private static final String REACHABLE = "get_reachable_cells";
    private static final String CANCEL = "cancel_movement_path";
    private static final StringWriter output = new StringWriter();
    private static final PrintWriter protocol = new PrintWriter(output, true);
    private static final AtomicBoolean alive = new AtomicBoolean(true);
    private static final AtomicBoolean rosterPresent = new AtomicBoolean(true);
    private static final AtomicInteger outbound = new AtomicInteger();
    private static final AtomicInteger refreshes = new AtomicInteger();
    private static MapToolClient client;
    private static Campaign campaign;
    private static Zone map;
    private static Token actor;

    public static void main(String[] args) {
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(65_000); }
            catch (InterruptedException ignored) { return; }
            Runtime.getRuntime().halt(2);
        });
        int exit = 1;
        try {
            setup();
            NativePathSnapshotTests.run(client);
            run();
            System.out.println("PASS native path preview worker, IPC and synthetic event lifecycle");
            exit = 0;
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
        } finally {
            System.exit(exit);
        }
    }

    private static void setup() throws Exception {
        var player = new LocalPlayer("native-path-preview-fixture", "fixture");
        var connection = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getId" -> player.getName();
                    case "isAlive" -> alive.get();
                    case "getError", "addMessageHandler", "removeMessageHandler", "addDisconnectHandler",
                            "removeDisconnectHandler", "addActivityListener", "removeActivityListener" -> null;
                    case "close" -> { alive.set(false); yield null; }
                    default -> { outbound.incrementAndGet(); throw new AssertionError("Unexpected transport request"); }
                });
        client = new MapToolClient(player, connection) {
            @Override public State getState() { return alive.get() ? State.Connected : State.Closed; }
            @Override public List<Player> getPlayerList() { return rosterPresent.get() ? List.of(player) : List.of(); }
            @Override public ServerCommand getServerCommand() {
                return (ServerCommand) Proxy.newProxyInstance(ServerCommand.class.getClassLoader(),
                        new Class<?>[]{ServerCommand.class}, (proxy, method, args) -> {
                            if (method.getName().equals("getZone")) {
                                check(map.getId().equals(args[0]), "reconciliation requests exact map");
                                refreshes.incrementAndGet();
                                return null;
                            }
                            outbound.incrementAndGet();
                            throw new AssertionError("Unexpected server command " + method.getName());
                        });
            }
        };
        MapTool.initializeStageOne(client);
        // Mark only the synthetic connection opened. No handshake, socket or native send is attempted.
        var opened = client.getConnection().getClass().getDeclaredField("opened");
        opened.setAccessible(true);
        opened.setBoolean(client.getConnection(), true);
    }

    private static void resetMap() throws Exception {
        EventQueue.invokeAndWait(() -> {
            campaign = new Campaign();
            map = zone(campaign, new SquareGrid());
            actor = token(map, "Medium", 7, -9);
            client.getPlayer().setRole(Player.Role.GM);
            client.setCampaign(campaign);
            client.setServerPolicy(policy(false));
            StageOne.campaignReceived();
            NativeAdapter.selection.reconcile(client);
        });
    }

    private static ServerPolicy policy(boolean vbl) {
        var policy = new ServerPolicy();
        policy.setMovementMetric(WalkerMetric.ONE_TWO_ONE);
        policy.setUsingAstarPathfinding(true);
        policy.setVblBlocksMove(vbl);
        return policy;
    }

    private static void run() throws Exception {
        resetMap();
        var protocolField = NativeAdapter.class.getDeclaredField("protocol");
        protocolField.setAccessible(true);
        protocolField.set(null, protocol);
        var readyField = NativeAdapter.class.getDeclaredField("ready");
        readyField.setAccessible(true);
        readyField.setBoolean(null, true);

        var baseline = campaign.toDto();
        var selection = NativeAdapter.selection.state();
        request("same", PREVIEW, query(0, 0, true));
        var result = result(await("same"), "success");
        equal(result, "distance", "0.0");
        equal(result, "stepCount", "0");
        equal(result, "detailsStatus", "available");
        check(result.getAsJsonArray("cells").size() == 1, "same cell path has one cell");
        request("open", PREVIEW, query(2, 0, true));
        result = result(await("open"), "success");
        check(result.get("distance").getAsDouble() == 5.0, "native two-cell distance");
        equal(result, "stepCount", "2");
        check(result.getAsJsonArray("cells").size() == 3, "ordered native route");
        check(!result.toString().contains("must not be exposed"), "no unrelated token properties");
        request("summary", PREVIEW, query(2, 0, false));
        result = result(await("summary"), "success");
        equal(result, "detailsStatus", "not_requested");
        check(!result.has("cells"), "compact route has no cell array");
        request("details-cap", PREVIEW, query(255, 0, true));
        result = result(await("details-cap"), "success");
        equal(result, "stepCount", "255");
        equal(result, "detailsStatus", "available");
        var cells = result.getAsJsonArray("cells");
        check(cells.size() == 256, "cell cap includes both endpoints");
        check(cells.get(0).equals(GSON.toJsonTree(Map.of("cellX", 0, "cellY", 0)))
                && cells.get(255).equals(GSON.toJsonTree(Map.of("cellX", 255, "cellY", 0))), "complete route includes start and goal");
        request("details-over", PREVIEW, query(256, 0, true));
        result = result(await("details-over"), "success");
        equal(result, "stepCount", "256");
        equal(result, "detailsStatus", "too_long");
        check(!result.has("cells") && result.get("distance").getAsDouble() == 640.0, "over-cap route preserves complete summary without partial cells");
        check(baseline.equals(campaign.toDto()) && selection.equals(NativeAdapter.selection.state()), "preview preserves campaign and selection");
        check(outbound.get() == 0 && refreshes.get() == 0 && Window.getWindows().length == 0, "preview has no side effects or windows");

        event(mask(false));
        request("blocked", PREVIEW, query(2, 0, true));
        unavailable(await("blocked"), "exhausted");
        resetMap();
        EventQueue.invokeAndWait(() -> actor.setSnapToGrid(false));
        request("unsnapped", PREVIEW, query(2, 0, true));
        unavailable(await("unsnapped"), "unsnapped");
        resetMap();
        EventQueue.invokeAndWait(() -> client.getPlayer().setRole(Player.Role.PLAYER));
        request("player", PREVIEW, query(2, 0, true));
        error(await("player"), "state_unavailable");
        EventQueue.invokeAndWait(() -> client.getPlayer().setRole(Player.Role.GM));
        rosterPresent.set(false);
        request("unverified-roster", PREVIEW, query(2, 0, true));
        error(await("unverified-roster"), "state_unavailable");
        rosterPresent.set(true);
        EventQueue.invokeAndWait(() -> {
            var disabled = policy(false);
            disabled.setUsingAstarPathfinding(false);
            client.setServerPolicy(disabled);
        });
        request("astar-disabled", PREVIEW, query(2, 0, true));
        unavailable(await("astar-disabled"), "astar_disabled");
        resetMap();
        EventQueue.invokeAndWait(() -> map.setGrid(new HexGridHorizontal()));
        request("unsupported-grid", PREVIEW, query(2, 0, true));
        unavailable(await("unsupported-grid"), "unsupported_grid");
        resetMap();
        var invalid = query(2, 0, true);
        invalid.getAsJsonObject("to").addProperty("cellX", 2.5);
        request("invalid", PREVIEW, invalid);
        error(await("invalid"), "invalid_request");

        // The injected calculation is held even after interruption, proving that a stale or
        // cancelled response cannot publish the computed successful route or release its slot early.
        try (var pending = hold("policy")) {
            request("busy", PREVIEW, query(2, 0, true));
            unavailable(await("busy"), "busy");
            request("reach-busy-preview", REACHABLE, reachQuery(5, 512, true));
            unavailableReachability(await("reach-busy-preview"), "busy");
            request("policy", PREVIEW, query(2, 0, true)); // duplicate active ID
            request("status", "get_status", new JsonObject());
            check(await("status").get("success").getAsBoolean(), "ordinary status remains responsive");
            request("maps", "list_maps", new JsonObject());
            check(await("maps").getAsJsonArray("result").size() == 1, "ordinary native map read remains responsive");
            event(Message.newBuilder().setSetServerPolicyMsg(SetServerPolicyMsg.newBuilder().setPolicy(policy(true).toDto())).build());
            check(client.getServerPolicy().getVblBlocksMove(), "native policy changed while worker held");
            request("busy-stale", PREVIEW, query(2, 0, true));
            unavailable(await("busy-stale"), "busy");
            check(replies("policy").isEmpty(), "duplicate or stale response before worker release");
            pending.release();
            unavailable(await("policy"), "stale");
        }

        stale("mask", () -> {
            event(mask(false));
            request("geometry-while-held", "get_map_geometry", GSON.toJsonTree(Map.of("mapId", map.getId().toString())).getAsJsonObject());
            check(await("geometry-while-held").get("success").getAsBoolean(), "native geometry read remains responsive after mask event");
        });
        stale("wall", () -> {
            var walls = new WallTopology();
            walls.string(new Point2D.Double(80, -30), builder -> builder.push(new Point2D.Double(80, 30), new Wall.Data()));
            event(Message.newBuilder().setSetWallTopologyMsg(SetWallTopologyMsg.newBuilder()
                    .setZoneGuid(map.getId().toString()).setTopology(walls.toDto())).build());
        });
        stale("terrain", () -> {
            var terrain = new Token();
            terrain.setName("Terrain fixture");
            terrain.setX(57);
            terrain.setY(-9);
            terrain.setTerrainModifierOperation(Token.TerrainModifierOperation.ADD);
            terrain.setTerrainModifier(2);
            event(Message.newBuilder().setPutTokenMsg(PutTokenMsg.newBuilder()
                    .setZoneGuid(map.getId().toString()).setToken(terrain.toDto())).build());
        });
        stale("grid", () -> event(Message.newBuilder().setSetZoneGridSizeMsg(SetZoneGridSizeMsg.newBuilder()
                .setZoneGuid(map.getId().toString()).setSize(60).setXOffset(7).setYOffset(-9)).build()));
        stale("replacement", () -> event(replacement()));
        stale("campaign", () -> event(Message.newBuilder().setSetCampaignMsg(SetCampaignMsg.newBuilder().setCampaign(campaign.toDto())).build()));
        stale("reconcile", () -> {
            event(Message.newBuilder().setUpdateTokenPropertyMsg(UpdateTokenPropertyMsg.newBuilder()
                    .setZoneGuid(map.getId().toString()).setTokenGuid(new GUID().toString())
                    .setProperty(TokenUpdateDto.setXY).addValues(TokenPropertyValueDto.newBuilder().setIntValue(1))
                    .addValues(TokenPropertyValueDto.newBuilder().setIntValue(2))).build());
            check(NativeEvents.synchronizing() && refreshes.get() == 1, "native reconciliation pending and one refresh sent");
            request("sync-read", "get_status", new JsonObject());
            check(await("sync-read").getAsJsonObject("result").get("synchronizing").getAsBoolean(), "sync status remains responsive");
            request("sync-preview", PREVIEW, query(2, 0, true));
            error(await("sync-preview"), "state_unavailable");
            event(replacement());
            check(!NativeEvents.synchronizing(), "reconciliation completed while old worker held");
        });
        resetMap();
        try (var pending = hold("cancel")) {
            request("cancel-other", CANCEL, cancel("nonexistent"));
            check(!await("cancel-other").getAsJsonObject("result").get("accepted").getAsBoolean(), "unknown cancellation rejected");
            request("cancel-request", CANCEL, cancel("cancel"));
            check(await("cancel-request").getAsJsonObject("result").get("accepted").getAsBoolean(), "active cancellation accepted");
            pending.release();
            unavailable(await("cancel"), "cancelled");
        }
        request("recovered", PREVIEW, query(2, 0, true));
        result(await("recovered"), "success");

        try (var pending = hold("lost-gm")) {
            EventQueue.invokeAndWait(() -> client.getPlayer().setRole(Player.Role.PLAYER));
            pending.release();
            error(await("lost-gm"), "state_unavailable");
            EventQueue.invokeAndWait(() -> client.getPlayer().setRole(Player.Role.GM));
        }
        try (var pending = hold("stale-negative", new PathPreview.Result(PathPreview.Status.EXHAUSTED, List.of(), OptionalDouble.empty()))) {
            event(mask(false));
            pending.release();
            unavailable(await("stale-negative"), "stale");
        }
        resetMap();
        EventQueue.invokeAndWait(() -> NativePathPreview.start(client, "worker-timeout", query(2, 0, true),
                message -> protocol.println(GSON.toJson(message)),
                (snapshot, timeout) -> new PathPreview.Result(PathPreview.Status.TIMEOUT, List.of(), OptionalDouble.empty())));
        unavailable(await("worker-timeout"), "timeout");
        EventQueue.invokeAndWait(() -> NativePathPreview.start(client, "worker-error", query(2, 0, true),
                message -> protocol.println(GSON.toJson(message)), (snapshot, timeout) -> {
                    throw new IllegalStateException("private synthetic worker diagnostic");
                }));
        unavailable(await("worker-error"), "geometry_error");
        request("post-error-maps", "list_maps", new JsonObject());
        check(await("post-error-maps").getAsJsonArray("result").size() == 1, "ordinary read after worker failure");
        request("post-error-route", PREVIEW, query(2, 0, true));
        result(await("post-error-route"), "success");

        try (var pending = hold("disconnect")) {
            alive.set(false);
            pending.release();
            error(await("disconnect"), "state_unavailable");
            request("disconnected", PREVIEW, query(2, 0, true));
            error(await("disconnected"), "state_unavailable");
            alive.set(true);
        }
        runReachability();
        try (var pending = hold("shutdown-preview")) {
            request("shutdown", "shutdown", new JsonObject());
            check(await("shutdown").get("success").getAsBoolean(), "shutdown acknowledged while worker held");
            EventQueue.invokeAndWait(NativePathPreview::close);
            pending.release();
            error(await("shutdown-preview"), "state_unavailable");
        }
        NativePathPreview.awaitCleanup();
        EventQueue.invokeAndWait(() -> {});
        for (String id : List.of("policy", "mask", "wall", "terrain", "grid", "replacement", "campaign", "reconcile", "cancel", "lost-gm", "stale-negative", "worker-timeout", "worker-error", "disconnect", "shutdown-preview"))
            check(replies(id).size() == 1, "exactly one terminal response for " + id);
        check(outbound.get() == 0 && refreshes.get() == 1, "no unexpected outbound native traffic");
        client.close();
    }

    private static void runReachability() throws Exception {
        resetMap();
        var baseline = campaign.toDto();
        var selection = NativeAdapter.selection.state();
        var origin = cell(0, 0);
        request("reach-zero", REACHABLE, reachQuery(0, 512, true));
        var zero = result(await("reach-zero"), "success");
        check(zero.get("searchComplete").getAsBoolean() && !zero.get("resultsTruncated").getAsBoolean()
                && !zero.get("detailsTruncated").getAsBoolean(), "zero budget has complete search and response");
        check(zero.get("reachableCount").getAsInt() == 1 && zero.getAsJsonArray("destinations").size() == 1,
                "zero budget includes origin alone");
        var zeroDestination = zero.getAsJsonArray("destinations").get(0).getAsJsonObject();
        check(zeroDestination.get("cell").equals(origin) && zeroDestination.get("distance").getAsDouble() == 0
                && zeroDestination.get("stepCount").getAsInt() == 0
                && zeroDestination.getAsJsonArray("cells").size() == 1
                && zeroDestination.getAsJsonArray("cells").get(0).equals(origin), "origin route details");

        request("reach-open", REACHABLE, reachQuery(5, 512, true));
        var open = result(await("reach-open"), "success");
        check(open.get("searchComplete").getAsBoolean() && !open.get("resultsTruncated").getAsBoolean()
                && !open.get("detailsTruncated").getAsBoolean(), "small open region complete");
        equal(open, "campaignId", campaign.getId().toString());
        equal(open, "mapId", map.getId().toString());
        equal(open, "tokenId", actor.getId().toString());
        equal(open, "gridMetric", "ONE_TWO_ONE");
        check(open.get("unitsPerCell").getAsDouble() == 2.5 && open.get("movementBudget").getAsDouble() == 5
                && open.get("start").equals(origin) && !open.get("vblBlocksMovement").getAsBoolean()
                && open.has("rounding"), "native snapshot scale, anchor and movement policy");
        var destinations = open.getAsJsonArray("destinations");
        check(open.get("reachableCount").getAsInt() == 21 && destinations.size() == 21,
                "2.5 units per cell, alternating diagonals and 5-unit allowance yield 21 cells");
        var unique = new java.util.HashSet<JsonElement>();
        for (var value : destinations) {
            var destination = value.getAsJsonObject();
            var endpoint = destination.getAsJsonObject("cell");
            int x = Math.abs(endpoint.get("cellX").getAsInt());
            int y = Math.abs(endpoint.get("cellY").getAsInt());
            int diagonals = Math.min(x, y);
            double expected = (Math.max(x, y) + diagonals / 2) * 2.5;
            check(unique.add(endpoint) && expected <= 5 && destination.get("distance").getAsDouble() == expected,
                    "unique affordable cells with native alternating-diagonal costs");
            var route = destination.getAsJsonArray("cells");
            check(route.size() == destination.get("stepCount").getAsInt() + 1
                    && route.get(0).equals(origin) && route.get(route.size() - 1).equals(endpoint), "ordered route and steps");
        }
        check(open.get("expandedNodes").getAsInt() >= destinations.size(), "native expansion accounting");
        check(!open.toString().contains("must not be exposed"), "no unrelated token properties in reachability response");

        var defaults = reachQuery(5, 512, false);
        defaults.remove("includeDetails");
        defaults.remove("limit");
        request("reach-defaults", REACHABLE, defaults);
        var defaultResult = result(await("reach-defaults"), "success");
        check(defaultResult.getAsJsonArray("destinations").size() == 21, "default response limit");
        for (var value : defaultResult.getAsJsonArray("destinations"))
            check(!value.getAsJsonObject().has("cells"), "default response omits route details");
        request("reach-limit", REACHABLE, reachQuery(5, 2, false));
        var limited = result(await("reach-limit"), "success");
        check(limited.get("searchComplete").getAsBoolean() && limited.get("resultsTruncated").getAsBoolean()
                && !limited.get("detailsTruncated").getAsBoolean() && limited.get("reachableCount").getAsInt() == 21
                && limited.getAsJsonArray("destinations").size() == 2, "response truncation distinct from complete search");
        for (var value : limited.getAsJsonArray("destinations"))
            check(!value.getAsJsonObject().has("cells"), "summary response omits paths");
        check(baseline.equals(campaign.toDto()) && selection.equals(NativeAdapter.selection.state()),
                "reachability preserves campaign and selection");
        check(outbound.get() == 0 && Window.getWindows().length == 0, "reachability has no side effects or windows");

        // Geometry added through a synthetic native event affects newly captured reachability.
        event(mask(false));
        request("reach-mask-result", REACHABLE, reachQuery(5, 512, true));
        var blocked = result(await("reach-mask-result"), "success");
        check(blocked.get("searchComplete").getAsBoolean() && blocked.get("reachableCount").getAsInt() < 21,
                "captured movement mask changes complete region");
        for (var value : blocked.getAsJsonArray("destinations"))
            check(!value.getAsJsonObject().get("cell").equals(cell(2, 0)), "blocked destination excluded");

        resetMap();
        EventQueue.invokeAndWait(() -> {
            map.setUnitsPerCell(5);
            map.setAStarRounding(Zone.AStarRoundingOptions.NONE);
            var anchor = map.getGrid().convert(new CellPoint(54, 11));
            actor.setX(anchor.x);
            actor.setY(anchor.y);
        });
        var distant = new Area();
        for (int i = 0; i < 103; i++) distant.add(new Area(new Rectangle(5000 + 4 * i, 3000, 2, 2)));
        event(Message.newBuilder().setUpdateMaskTopologyMsg(UpdateMaskTopologyMsg.newBuilder()
                .setZoneGuid(map.getId().toString()).setType(TopologyTypeDto.MBL)
                .setArea(Mapper.map(distant))).build());
        request("reach-dense-preview", PREVIEW, query(62, 11, false));
        check(result(await("reach-dense-preview"), "success").get("distance").getAsDouble() == 40,
                "point preview crosses eight cells at the experiment allowance");
        request("reach-dense-distant", REACHABLE, reachQuery(40, 512, false));
        var dense = result(await("reach-dense-distant"), "success");
        check(dense.get("searchComplete").getAsBoolean() && dense.get("reachableCount").getAsInt() == 205
                && dense.get("start").equals(cell(54, 11)), "snapshot with distant 515 segments preserves complete region");
        var nearby = new Area();
        var anchor = map.getGrid().convert(new CellPoint(54, 11));
        for (int i = 0; i < 103; i++) nearby.add(new Area(new Rectangle(anchor.x + 50 + 4 * (i % 11),
                anchor.y + 50 + 4 * (i / 11), 2, 2)));
        event(Message.newBuilder().setUpdateMaskTopologyMsg(UpdateMaskTopologyMsg.newBuilder()
                .setZoneGuid(map.getId().toString()).setType(TopologyTypeDto.MBL)
                .setArea(Mapper.map(nearby))).build());
        request("reach-dense-near", REACHABLE, reachQuery(40, 512, false));
        var preparationLimit = result(await("reach-dense-near"), "work_limit");
        equal(preparationLimit, "failureStage", "mask_selection");
        equal(preparationLimit, "workLimit", "selected_mask_segments");
        check(preparationLimit.get("expandedNodes").getAsInt() == 0
                && !preparationLimit.get("searchComplete").getAsBoolean(), "nearby contours retain preparation limit");

        resetMap();
        for (String input : List.of("-1", "1e9999", "\"5\"", "null")) {
            var invalid = reachQuery(5, 512, false);
            invalid.add("movementBudget", JsonParser.parseString(input));
            request("reach-invalid-budget-" + input, REACHABLE, invalid);
            error(await("reach-invalid-budget-" + input), "invalid_request");
        }
        for (String input : List.of("0", "513", "2.5", "\"2\"")) {
            var invalid = reachQuery(5, 512, false);
            invalid.add("limit", JsonParser.parseString(input));
            request("reach-invalid-limit-" + input, REACHABLE, invalid);
            error(await("reach-invalid-limit-" + input), "invalid_request");
        }
        var invalidDetails = reachQuery(5, 512, false);
        invalidDetails.addProperty("includeDetails", "true");
        request("reach-invalid-details", REACHABLE, invalidDetails);
        error(await("reach-invalid-details"), "invalid_request");
        var missingBudget = reachQuery(5, 512, false);
        missingBudget.remove("movementBudget");
        request("reach-missing-budget", REACHABLE, missingBudget);
        error(await("reach-missing-budget"), "invalid_request");
        var extraArgument = reachQuery(5, 512, false);
        extraArgument.addProperty("unknown", 1);
        request("reach-invalid-extra", REACHABLE, extraArgument);
        error(await("reach-invalid-extra"), "invalid_request");

        try (var pending = holdReachability("reach-policy")) {
            request("preview-busy-reach", PREVIEW, query(2, 0, true));
            unavailable(await("preview-busy-reach"), "busy");
            request("reach-busy-reach", REACHABLE, reachQuery(5, 512, true));
            unavailableReachability(await("reach-busy-reach"), "busy");
            event(Message.newBuilder().setSetServerPolicyMsg(SetServerPolicyMsg.newBuilder().setPolicy(policy(true).toDto())).build());
            request("reach-busy-stale", REACHABLE, reachQuery(5, 512, true));
            unavailableReachability(await("reach-busy-stale"), "busy");
            check(replies("reach-policy").isEmpty(), "stale reachability worker retains slot until exit");
            pending.release();
            unavailableReachability(await("reach-policy"), "stale");
        }
        staleReachability("reach-mask-stale", () -> event(mask(false)));
        staleReachability("reach-token-replaced", () -> event(Message.newBuilder()
                .setPutTokenMsg(PutTokenMsg.newBuilder().setZoneGuid(map.getId().toString()).setToken(actor.toDto())).build()));
        staleReachability("reach-map-replaced", () -> event(replacement()));

        resetMap();
        try (var pending = holdReachability("reach-cancel")) {
            request("reach-cancel-request", CANCEL, cancel("reach-cancel"));
            check(await("reach-cancel-request").getAsJsonObject("result").get("accepted").getAsBoolean(),
                    "shared native cancellation accepts reachability request");
            pending.release();
            unavailableReachability(await("reach-cancel"), "cancelled");
        }
        try (var pending = holdReachability("reach-disconnect")) {
            alive.set(false);
            pending.release();
            error(await("reach-disconnect"), "state_unavailable");
            request("reach-disconnected", REACHABLE, reachQuery(5, 512, false));
            error(await("reach-disconnected"), "state_unavailable");
            alive.set(true);
        }

        var originDestination = new PathReachability.Destination(new PathPreview.Cell(0, 0), 0, 0,
                List.of(new PathPreview.Cell(0, 0)));
        for (var status : List.of(PathPreview.Status.TIMEOUT, PathPreview.Status.WORK_LIMIT)) {
            String id = "reach-partial-" + status.name();
            EventQueue.invokeAndWait(() -> NativePathPreview.startReachability(client, id, reachQuery(5, 512, true),
                    message -> protocol.println(GSON.toJson(message)), (snapshot, timeout) ->
                            new PathReachability.Result(status, false, false, false, 1, List.of(originDestination), 1,
                                    "search", status == PathPreview.Status.WORK_LIMIT ? "expanded_nodes" : null)));
            var partial = result(await(id), status.name().toLowerCase(java.util.Locale.ROOT));
            check(!partial.get("searchComplete").getAsBoolean() && !partial.get("resultsTruncated").getAsBoolean()
                    && partial.get("reachableCount").getAsInt() == 1 && partial.getAsJsonArray("destinations").size() == 1,
                    "incomplete search preserves proven destinations: " + status);
            equal(partial, "failureStage", "search");
            if (status == PathPreview.Status.WORK_LIMIT) equal(partial, "workLimit", "expanded_nodes");
            else check(!partial.has("workLimit"), "timeout has no work-limit reason");
        }
        var longDestination = new PathReachability.Destination(new PathPreview.Cell(256, 0), 640, 256, List.of());
        EventQueue.invokeAndWait(() -> NativePathPreview.startReachability(client, "reach-details-truncated",
                reachQuery(640, 512, true), message -> protocol.println(GSON.toJson(message)), (snapshot, timeout) ->
                        new PathReachability.Result(PathPreview.Status.WORK_LIMIT, false, false, true, 2,
                                List.of(originDestination, longDestination), 257, "search", "expanded_nodes")));
        var detailLimited = result(await("reach-details-truncated"), "work_limit");
        check(detailLimited.get("detailsTruncated").getAsBoolean() && !detailLimited.get("resultsTruncated").getAsBoolean(),
                "route detail truncation independent of destination truncation");
        var longSummary = detailLimited.getAsJsonArray("destinations").get(1).getAsJsonObject();
        check(!longSummary.has("cells") && longSummary.get("distance").getAsDouble() == 640
                && longSummary.get("stepCount").getAsInt() == 256, "omitted route retains native summary");

        request("reach-recovered", REACHABLE, reachQuery(5, 512, false));
        check(result(await("reach-recovered"), "success").get("reachableCount").getAsInt() == 21,
                "worker slot reusable after reachability failures");
        for (String id : List.of("reach-policy", "reach-mask-stale", "reach-token-replaced", "reach-map-replaced",
                "reach-cancel", "reach-disconnect", "reach-partial-TIMEOUT", "reach-partial-WORK_LIMIT"))
            check(replies(id).size() == 1, "exactly one terminal reachability response: " + id);
        System.out.println("PASS native reachability snapshot, projection and shared worker lifecycle");
    }

    private static void staleReachability(String id, Action change) throws Exception {
        resetMap();
        try (var pending = holdReachability(id)) {
            change.run();
            pending.release();
            unavailableReachability(await(id), "stale");
        }
    }

    @FunctionalInterface private interface Action { void run() throws Exception; }

    private static void stale(String id, Action change) throws Exception {
        resetMap();
        try (var pending = hold(id)) {
            change.run();
            pending.release();
            unavailable(await(id), "stale");
        }
    }

    private static final class Hold<T> implements AutoCloseable {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicBoolean background = new AtomicBoolean();
        private final T outcome;
        Hold(T outcome) { this.outcome = outcome; }
        T compute(NativePathSnapshot snapshot, long timeout) {
            background.set(!EventQueue.isDispatchThread());
            entered.countDown();
            // Ignore the expected cancellation interrupt only in this test seam. The
            // late calculation must never be published as a current route outcome.
            while (release.getCount() != 0) {
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("Test worker did not release");
                } catch (InterruptedException ignored) { }
            }
            return outcome;
        }
        void release() { release.countDown(); }
        @Override public void close() { release(); }
    }

    private static Hold<PathPreview.Result> hold(String id) throws Exception {
        return hold(id, new PathPreview.Result(PathPreview.Status.SUCCESS,
                List.of(new PathPreview.Cell(0, 0), new PathPreview.Cell(1, 0), new PathPreview.Cell(2, 0)), OptionalDouble.of(5)));
    }

    private static Hold<PathPreview.Result> hold(String id, PathPreview.Result outcome) throws Exception {
        var pending = new Hold<>(outcome);
        try {
            EventQueue.invokeAndWait(() -> NativePathPreview.start(client, id, query(2, 0, true),
                    message -> protocol.println(GSON.toJson(message)), pending::compute));
            check(pending.entered.await(5, TimeUnit.SECONDS) && pending.background.get(), "worker entered off model thread for " + id);
            return pending;
        } catch (Throwable failure) {
            pending.close();
            throw failure;
        }
    }

    private static Hold<PathReachability.Result> holdReachability(String id) throws Exception {
        var origin = new PathPreview.Cell(0, 0);
        var outcome = new PathReachability.Result(PathPreview.Status.SUCCESS, true, false, false, 1,
                List.of(new PathReachability.Destination(origin, 0, 0, List.of(origin))), 1, null, null);
        var pending = new Hold<>(outcome);
        try {
            EventQueue.invokeAndWait(() -> NativePathPreview.startReachability(client, id, reachQuery(0, 512, true),
                    message -> protocol.println(GSON.toJson(message)), pending::compute));
            check(pending.entered.await(5, TimeUnit.SECONDS) && pending.background.get(), "reachability worker entered off model thread for " + id);
            return pending;
        } catch (Throwable failure) {
            pending.close();
            throw failure;
        }
    }

    private static Message mask(boolean erase) {
        return Message.newBuilder().setUpdateMaskTopologyMsg(UpdateMaskTopologyMsg.newBuilder()
                .setZoneGuid(map.getId().toString()).setType(TopologyTypeDto.MBL).setErase(erase)
                .setArea(Mapper.map(new Area(new Rectangle(107, -9, 50, 50))))).build();
    }

    private static Message replacement() {
        return Message.newBuilder().setPutZoneMsg(PutZoneMsg.newBuilder().setZone(map.toDto())).build();
    }

    private static void event(Message message) throws Exception {
        NativeEvents.enqueue(client, message);
        EventQueue.invokeAndWait(() -> {});
        check(StageOne.failure.get() == null, "native event processed " + message.getMessageTypeCase() + ": " + StageOne.failure.get());
    }

    private static JsonObject query(int x, int y, boolean details) {
        return GSON.toJsonTree(Map.of("mapId", map.getId().toString(), "tokenId", actor.getId().toString(),
                "to", Map.of("cellX", x, "cellY", y), "includeDetails", details)).getAsJsonObject();
    }

    private static JsonObject reachQuery(double budget, int limit, boolean details) {
        return GSON.toJsonTree(Map.of("mapId", map.getId().toString(), "tokenId", actor.getId().toString(),
                "movementBudget", budget, "limit", limit, "includeDetails", details)).getAsJsonObject();
    }

    private static JsonObject cell(int x, int y) {
        return GSON.toJsonTree(Map.of("cellX", x, "cellY", y)).getAsJsonObject();
    }

    private static JsonObject cancel(String id) { return GSON.toJsonTree(Map.of("requestId", id)).getAsJsonObject(); }

    private static void request(String id, String operation, JsonObject parameters) throws Exception {
        var line = GSON.toJson(Map.of("id", id, "operation", operation, "parameters", parameters));
        EventQueue.invokeAndWait(() -> NativeAdapter.respond(client, line));
    }

    private static List<JsonObject> replies(String id) {
        return output.toString().lines().map(line -> JsonParser.parseString(line).getAsJsonObject())
                .filter(message -> message.has("id") && id.equals(message.get("id").getAsString())).toList();
    }

    private static JsonObject await(String id) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            var replies = replies(id);
            if (!replies.isEmpty()) {
                check(replies.size() == 1, "duplicate response " + id);
                return replies.getFirst();
            }
            Thread.sleep(5);
        }
        throw new AssertionError("Missing response " + id);
    }

    private static JsonObject result(JsonObject response, String status) {
        check(response.get("success").getAsBoolean(), "expected result: " + response);
        var result = response.getAsJsonObject("result");
        equal(result, "status", status);
        return result;
    }

    private static void unavailable(JsonObject response, String status) {
        check(result(response, status).keySet().equals(Set.of("campaignId", "mapId", "tokenId", "to", "status")),
                "unavailable result excludes route and distance: " + response);
    }

    private static void unavailableReachability(JsonObject response, String status) {
        var result = result(response, status);
        check(!result.get("searchComplete").getAsBoolean() && !result.get("resultsTruncated").getAsBoolean()
                && !result.get("detailsTruncated").getAsBoolean() && result.get("reachableCount").getAsInt() == 0
                && result.getAsJsonArray("destinations").isEmpty(), "unavailable reachability excludes stale destinations");
    }

    private static void error(JsonObject response, String code) {
        check(!response.get("success").getAsBoolean(), "expected error " + response);
        equal(response.getAsJsonObject("error"), "code", code);
        check(!response.has("result"), "error excludes route");
    }
}
