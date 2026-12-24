// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.walker.astar.PathPreview;
import net.rptools.maptool.client.walker.astar.PathReachability;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;

/** One detached route calculation at a time. All session and publication state belongs to the EDT. */
final class NativePathPreview {
    private static final long TIMEOUT_MS = 5_000;
    private static final int MAX_CELL_COORDINATE = 2_048;
    private static final int MAX_DETAIL_CELLS = 256;
    private static Job active;
    private static volatile Thread worker;
    private static boolean closed;

    private sealed interface Query permits RouteQuery, ReachabilityQuery {
        String mapId();
        String tokenId();
        boolean includeDetails();
    }

    private record RouteQuery(String mapId, String tokenId, int goalX, int goalY, boolean includeDetails) implements Query {
        static RouteQuery parse(JsonObject parameters) {
            if (!parameters.keySet().equals(Set.of("mapId", "tokenId", "to"))
                    && !parameters.keySet().equals(Set.of("mapId", "tokenId", "to", "includeDetails")))
                throw new IllegalArgumentException("Invalid path preview parameters");
            var to = parameters.get("to");
            if (!to.isJsonObject() || !to.getAsJsonObject().keySet().equals(Set.of("cellX", "cellY")))
                throw new IllegalArgumentException("Invalid cell endpoint");
            boolean includeDetails = false;
            if (parameters.has("includeDetails")) {
                var value = parameters.get("includeDetails");
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean())
                    throw new IllegalArgumentException("Invalid includeDetails");
                includeDetails = value.getAsBoolean();
            }
            return new RouteQuery(NativeAdapter.requireString(parameters, "mapId"),
                    NativeAdapter.requireString(parameters, "tokenId"),
                    coordinate(to.getAsJsonObject().get("cellX")),
                    coordinate(to.getAsJsonObject().get("cellY")), includeDetails);
        }
    }

    private record ReachabilityQuery(String mapId, String tokenId, double movementBudget, int limit,
                                     boolean includeDetails) implements Query {
        static ReachabilityQuery parse(JsonObject parameters) {
            if (!parameters.keySet().containsAll(Set.of("mapId", "tokenId", "movementBudget"))
                    || !Set.of("mapId", "tokenId", "movementBudget", "limit", "includeDetails").containsAll(parameters.keySet()))
                throw new IllegalArgumentException("Invalid reachability parameters");
            var value = parameters.get("movementBudget");
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
                throw new IllegalArgumentException("Invalid movement budget");
            double budget = value.getAsDouble();
            if (!Double.isFinite(budget) || budget < 0)
                throw new IllegalArgumentException("Invalid movement budget");
            int limit = parameters.has("limit") ? coordinate(parameters.get("limit")) : 512;
            if (limit < 1 || limit > 512) throw new IllegalArgumentException("Invalid result limit");
            boolean details = false;
            if (parameters.has("includeDetails")) {
                var detail = parameters.get("includeDetails");
                if (!detail.isJsonPrimitive() || !detail.getAsJsonPrimitive().isBoolean())
                    throw new IllegalArgumentException("Invalid includeDetails");
                details = detail.getAsBoolean();
            }
            return new ReachabilityQuery(NativeAdapter.requireString(parameters, "mapId"),
                    NativeAdapter.requireString(parameters, "tokenId"), budget, limit, details);
        }
    }

    private static final class Job {
        final String id;
        final MapToolClient client;
        final Campaign campaign;
        final String campaignId;
        final Zone zone;
        final Token actor;
        final long generation;
        final Query query;
        final NativePathSnapshot snapshot;
        final Consumer<Map<String, Object>> reply;
        boolean stale;
        boolean cancelled;

        Job(String id, MapToolClient client, Campaign campaign, Zone zone, Token actor,
            Query query, NativePathSnapshot snapshot, Consumer<Map<String, Object>> reply) {
            this.id = id;
            this.client = client;
            this.campaign = campaign;
            campaignId = campaign.getId().toString();
            this.zone = zone;
            this.actor = actor;
            generation = StageOne.campaignGeneration();
            this.query = query;
            this.snapshot = snapshot;
            this.reply = reply;
        }
    }

    private NativePathPreview() {}

    static boolean hasRequest(String id) {
        return active != null && active.id.equals(id);
    }

    static void start(MapToolClient client, String id, JsonObject parameters,
                      Consumer<Map<String, Object>> reply) {
        start(client, id, parameters, reply, NativePathSnapshot::compute);
    }

    // The computation argument permits offline lifecycle tests to hold or complete a worker deterministically.
    static void start(MapToolClient client, String id, JsonObject parameters,
                      Consumer<Map<String, Object>> reply,
                      BiFunction<NativePathSnapshot, Long, PathPreview.Result> compute) {
        if (!canStart(client, id)) return;
        start(client, id, RouteQuery.parse(parameters), reply, compute);
    }

    static void startReachability(MapToolClient client, String id, JsonObject parameters,
                                  Consumer<Map<String, Object>> reply) {
        if (!canStart(client, id)) return;
        var query = ReachabilityQuery.parse(parameters);
        start(client, id, query, reply, (snapshot, timeout) -> snapshot.reachable(
                query.movementBudget(), query.limit(), query.includeDetails(), timeout));
    }

    static void startReachability(MapToolClient client, String id, JsonObject parameters,
                                  Consumer<Map<String, Object>> reply,
                                  BiFunction<NativePathSnapshot, Long, PathReachability.Result> compute) {
        if (!canStart(client, id)) return;
        start(client, id, ReachabilityQuery.parse(parameters), reply, compute);
    }

    private static boolean canStart(MapToolClient client, String id) {
        if (!EventQueue.isDispatchThread() || closed || !NativeAdapter.pathPreviewAvailable(client)
                || NativeEvents.synchronizing())
            throw new IllegalStateException("Native path preview unavailable");
        if (id.isBlank()) throw new IllegalArgumentException("Invalid request ID");
        return !hasRequest(id);
    }

    private static void start(MapToolClient client, String id, Query query,
                              Consumer<Map<String, Object>> reply,
                              BiFunction<NativePathSnapshot, Long, ?> compute) {
        var campaign = client.getCampaign();
        var zone = campaign.getZone(GUID.valueOf(query.mapId()));
        if (zone == null || !zone.getId().toString().equals(query.mapId()))
            throw new IllegalArgumentException("Unknown map");
        var actor = zone.getToken(GUID.valueOf(query.tokenId()));
        if (actor == null || !actor.getId().toString().equals(query.tokenId()))
            throw new IllegalArgumentException("Unknown token");
        String campaignId = campaign.getId().toString();
        if (active != null) {
            reply.accept(response(id, base(campaignId, query, "busy")));
            return;
        }
        NativePathSnapshot snapshot;
        try {
            snapshot = query instanceof RouteQuery route
                    ? NativePathSnapshot.capture(client, zone, actor, route.goalX(), route.goalY())
                    : NativePathSnapshot.captureReachability(client, zone, actor);
        } catch (NativePathSnapshot.Unavailable unavailable) {
            if (!NativeAdapter.pathPreviewAvailable(client)) reply.accept(unavailable(id));
            else {
                var result = base(campaignId, query, unavailable.status());
                if (query instanceof ReachabilityQuery) {
                    result.put("failureStage", "snapshot_capture");
                    if (unavailable.resource() != null) result.put("workLimit", unavailable.resource());
                }
                reply.accept(response(id, result));
            }
            return;
        }
        if (!NativeAdapter.pathPreviewAvailable(client)) {
            reply.accept(unavailable(id));
            return;
        }
        active = new Job(id, client, campaign, zone, actor, query, snapshot, reply);
        try {
            worker = Thread.ofVirtual().start(() -> calculate(id, snapshot, compute));
        } catch (RuntimeException | LinkageError error) {
            active = null;
            reply.accept(unavailable(id));
        }
    }

    /** The worker receives only the detached snapshot and posts its result to the model thread. */
    private static void calculate(String id, NativePathSnapshot snapshot,
                                  BiFunction<NativePathSnapshot, Long, ?> compute) {
        Object result = null;
        try {
            result = compute.apply(snapshot, TIMEOUT_MS);
        } catch (RuntimeException | LinkageError ignored) {
            // Return a bounded status without exposing model or geometry diagnostics.
        } finally {
            var completed = result;
            EventQueue.invokeLater(() -> finish(id, completed));
        }
    }

    private static void finish(String id, Object result) {
        Job job = active;
        if (job == null || !job.id.equals(id)) return;
        // A cancellation or a completed calculation can post while its worker is exiting.
        // Retain the slot until the worker has terminated, without joining on the EDT.
        if (worker.isAlive()) {
            EventQueue.invokeLater(() -> finish(id, result));
            return;
        }
        active = null;
        if (!NativeAdapter.pathPreviewAvailable(job.client)) {
            job.reply.accept(unavailable(id));
            return;
        }
        Map<String, Object> projected;
        if (job.stale || NativeEvents.synchronizing() || job.generation != StageOne.campaignGeneration()
                || job.client.getCampaign() != job.campaign
                || job.campaign.getZone(job.zone.getId()) != job.zone
                || job.zone.getToken(job.actor.getId()) != job.actor) {
            projected = base(job.campaignId, job.query, "stale");
        } else if (job.cancelled || closed) {
            projected = base(job.campaignId, job.query, "cancelled");
        } else if (job.query instanceof RouteQuery && result instanceof PathPreview.Result route) {
            projected = project(job, route);
        } else if (job.query instanceof ReachabilityQuery && result instanceof PathReachability.Result reachability) {
            projected = projectReachability(job, reachability);
        } else {
            projected = base(job.campaignId, job.query, "geometry_error");
        }
        job.reply.accept(response(id, projected));
    }

    // Invalidate before applying a potentially relevant event. Even a negative result computed
    // from the prior model is unavailable once the observed inputs have changed.
    static void movementInputsChanged() {
        if (active != null) {
            active.stale = true;
            worker.interrupt();
        }
    }

    static Map<String, Object> cancel(JsonObject parameters) {
        if (!parameters.keySet().equals(Set.of("requestId")))
            throw new IllegalArgumentException("Invalid cancellation parameters");
        String id = NativeAdapter.requireString(parameters, "requestId");
        if (id.isBlank()) throw new IllegalArgumentException("Invalid request ID");
        boolean accepted = hasRequest(id);
        if (accepted) {
            active.cancelled = true;
            worker.interrupt();
        }
        return Map.of("accepted", accepted);
    }

    static void close() {
        closed = true;
        if (active != null) {
            active.cancelled = true;
            worker.interrupt();
        }
    }

    static void awaitCleanup() throws InterruptedException {
        var running = worker;
        if (running != null && !running.join(Duration.ofSeconds(5)))
            throw new IllegalStateException("Path preview cleanup timed out");
    }

    private static int coordinate(JsonElement value) {
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
            throw new IllegalArgumentException("Invalid cell coordinate");
        try {
            int number = value.getAsBigDecimal().intValueExact();
            if (number < -MAX_CELL_COORDINATE || number > MAX_CELL_COORDINATE)
                throw new IllegalArgumentException("Invalid cell coordinate");
            return number;
        } catch (ArithmeticException error) {
            throw new IllegalArgumentException("Invalid cell coordinate", error);
        }
    }

    private static Map<String, Object> cell(int x, int y) {
        return Map.of("cellX", x, "cellY", y);
    }

    private static Map<String, Object> base(String campaignId, Query query, String status) {
        var result = new LinkedHashMap<String, Object>(Map.of("campaignId", campaignId,
                "mapId", query.mapId(), "tokenId", query.tokenId(), "status", status));
        if (query instanceof RouteQuery route) {
            result.put("to", cell(route.goalX(), route.goalY()));
        } else if (query instanceof ReachabilityQuery reachability) {
            result.put("movementBudget", reachability.movementBudget());
            result.put("searchComplete", false);
            result.put("resultsTruncated", false);
            result.put("detailsTruncated", false);
            result.put("reachableCount", 0);
            result.put("expandedNodes", 0);
            result.put("destinations", java.util.List.of());
            if (!status.equals("success")) result.put("failureStage", status.equals("stale") ? "publication" : "worker");
        }
        return result;
    }

    private static Map<String, Object> project(Job job, PathPreview.Result result) {
        var projected = base(job.campaignId, job.query, result.status().name().toLowerCase(Locale.ROOT));
        if (result.status() != PathPreview.Status.SUCCESS) return projected;
        var snapshot = job.snapshot;
        var cells = result.cells();
        if (cells.isEmpty() || result.distance().isEmpty() || !Double.isFinite(result.distance().getAsDouble())
                || result.distance().getAsDouble() < 0
                || !Objects.equals(cells.getFirst(), new PathPreview.Cell(snapshot.startX(), snapshot.startY()))
                || !Objects.equals(cells.getLast(), new PathPreview.Cell(snapshot.goalX(), snapshot.goalY())))
            return base(job.campaignId, job.query, "geometry_error");
        projected.put("start", cell(snapshot.startX(), snapshot.startY()));
        projected.put("gridMetric", snapshot.gridMetric());
        projected.put("unitsPerCell", snapshot.unitsPerCell());
        projected.put("vblBlocksMovement", snapshot.vblBlocksMovement());
        projected.put("rounding", snapshot.rounding());
        projected.put("distance", result.distance().getAsDouble());
        projected.put("stepCount", cells.size() - 1);
        if (!job.query.includeDetails()) {
            projected.put("detailsStatus", "not_requested");
        } else if (cells.size() > MAX_DETAIL_CELLS) {
            projected.put("detailsStatus", "too_long");
        } else {
            projected.put("detailsStatus", "available");
            projected.put("cells", cells.stream().map(value -> cell(value.x(), value.y())).toList());
        }
        return projected;
    }

    private static Map<String, Object> projectReachability(Job job, PathReachability.Result result) {
        var projected = base(job.campaignId, job.query, result.status().name().toLowerCase(Locale.ROOT));
        projected.put("expandedNodes", result.expandedNodes());
        if (result.failureStage() != null) projected.put("failureStage", result.failureStage());
        if (result.workLimit() != null) projected.put("workLimit", result.workLimit());
        if (result.status() != PathPreview.Status.SUCCESS && result.status() != PathPreview.Status.WORK_LIMIT
                && result.status() != PathPreview.Status.TIMEOUT) return projected;
        var snapshot = job.snapshot;
        projected.put("start", cell(snapshot.startX(), snapshot.startY()));
        projected.put("gridMetric", snapshot.gridMetric());
        projected.put("unitsPerCell", snapshot.unitsPerCell());
        projected.put("vblBlocksMovement", snapshot.vblBlocksMovement());
        projected.put("rounding", snapshot.rounding());
        projected.put("searchComplete", result.searchComplete());
        projected.put("resultsTruncated", result.resultsTruncated());
        projected.put("detailsTruncated", result.detailsTruncated());
        projected.put("reachableCount", result.reachableCount());
        projected.put("destinations", result.destinations().stream().map(destination -> {
            var entry = new LinkedHashMap<String, Object>();
            entry.put("cell", cell(destination.cell().x(), destination.cell().y()));
            entry.put("distance", destination.distance());
            entry.put("stepCount", destination.stepCount());
            if (!destination.cells().isEmpty())
                entry.put("cells", destination.cells().stream().map(value -> cell(value.x(), value.y())).toList());
            return entry;
        }).toList());
        return projected;
    }

    private static Map<String, Object> response(String id, Map<String, Object> result) {
        return Map.of("id", id, "success", true, "result", result);
    }

    private static Map<String, Object> unavailable(String id) {
        return Map.of("id", id, "success", false,
                "error", Map.of("code", "state_unavailable", "message", "Native campaign state unavailable"));
    }
}
