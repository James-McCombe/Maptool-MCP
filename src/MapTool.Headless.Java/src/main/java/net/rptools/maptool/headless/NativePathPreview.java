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

    private record Query(String mapId, String tokenId, int goalX, int goalY, boolean includeDetails) {
        static Query parse(JsonObject parameters) {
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
            return new Query(NativeAdapter.requireString(parameters, "mapId"),
                    NativeAdapter.requireString(parameters, "tokenId"),
                    coordinate(to.getAsJsonObject().get("cellX")),
                    coordinate(to.getAsJsonObject().get("cellY")), includeDetails);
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
        if (!EventQueue.isDispatchThread() || closed || !NativeAdapter.pathPreviewAvailable(client)
                || NativeEvents.synchronizing())
            throw new IllegalStateException("Native path preview unavailable");
        if (id.isBlank()) throw new IllegalArgumentException("Invalid request ID");
        if (hasRequest(id)) return;
        Query query = Query.parse(parameters);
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
            snapshot = NativePathSnapshot.capture(client, zone, actor, query.goalX(), query.goalY());
        } catch (NativePathSnapshot.Unavailable unavailable) {
            if (!NativeAdapter.pathPreviewAvailable(client)) reply.accept(unavailable(id));
            else reply.accept(response(id, base(campaignId, query, unavailable.status())));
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
                                  BiFunction<NativePathSnapshot, Long, PathPreview.Result> compute) {
        PathPreview.Result result = null;
        try {
            result = compute.apply(snapshot, TIMEOUT_MS);
        } catch (RuntimeException | LinkageError ignored) {
            // Return a bounded status without exposing model or geometry diagnostics.
        } finally {
            var completed = result;
            EventQueue.invokeLater(() -> finish(id, completed));
        }
    }

    private static void finish(String id, PathPreview.Result result) {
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
        } else if (result == null) {
            projected = base(job.campaignId, job.query, "geometry_error");
        } else {
            projected = project(job, result);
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
        return new LinkedHashMap<>(Map.of("campaignId", campaignId,
                "mapId", query.mapId(), "tokenId", query.tokenId(),
                "to", cell(query.goalX(), query.goalY()), "status", status));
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

    private static Map<String, Object> response(String id, Map<String, Object> result) {
        return Map.of("id", id, "success", true, "result", result);
    }

    private static Map<String, Object> unavailable(String id) {
        return Map.of("id", id, "success", false,
                "error", Map.of("code", "state_unavailable", "message", "Native campaign state unavailable"));
    }
}
