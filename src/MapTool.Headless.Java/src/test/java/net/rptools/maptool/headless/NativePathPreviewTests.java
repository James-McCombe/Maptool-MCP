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

    @FunctionalInterface private interface Action { void run() throws Exception; }

    private static void stale(String id, Action change) throws Exception {
        resetMap();
        try (var pending = hold(id)) {
            change.run();
            pending.release();
            unavailable(await(id), "stale");
        }
    }

    private static final class Hold implements AutoCloseable {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicBoolean background = new AtomicBoolean();
        private final PathPreview.Result outcome;
        Hold(PathPreview.Result outcome) { this.outcome = outcome; }
        PathPreview.Result compute(NativePathSnapshot snapshot, long timeout) {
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

    private static Hold hold(String id) throws Exception {
        return hold(id, new PathPreview.Result(PathPreview.Status.SUCCESS,
                List.of(new PathPreview.Cell(0, 0), new PathPreview.Cell(1, 0), new PathPreview.Cell(2, 0)), OptionalDouble.of(5)));
    }

    private static Hold hold(String id, PathPreview.Result outcome) throws Exception {
        var pending = new Hold(outcome);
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

    private static void error(JsonObject response, String code) {
        check(!response.get("success").getAsBoolean(), "expected error " + response);
        equal(response.getAsJsonObject("error"), "code", code);
        check(!response.has("result"), "error excludes route");
    }
}
