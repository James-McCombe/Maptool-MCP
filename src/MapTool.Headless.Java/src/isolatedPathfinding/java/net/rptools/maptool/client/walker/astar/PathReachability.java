// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.client.walker.astar;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.LongSupplier;
import net.rptools.maptool.client.walker.WalkerMetric;
import net.rptools.maptool.model.CellPoint;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.TokenFootprint;
import net.rptools.maptool.model.Zone;

/**
 * Bounded outward search over the pinned native square walker movement edges.
 * Like PathPreview, this requires an exclusively owned detached zone and footprint.
 * Search costs use native nonnegative steps and the zone's native rounding.
 */
public final class PathReachability {
    private static final int MAX_DESTINATIONS = 512;
    private static final int MAX_ROUTE_CELLS = 256;
    private static final int MAX_TOTAL_ROUTE_CELLS = 4096;

    private PathReachability() {}

    public record Destination(PathPreview.Cell cell, double distance, int stepCount,
                              List<PathPreview.Cell> cells) {
        public Destination { cells = List.copyOf(cells); }
    }

    /** reachableCount is the number of proven destinations, a lower bound if incomplete. */
    public record Result(PathPreview.Status status, boolean searchComplete, boolean resultsTruncated,
                         boolean detailsTruncated,
                         int reachableCount, List<Destination> destinations, int expandedNodes,
                         String failureStage, String workLimit) {
        public Result { destinations = List.copyOf(destinations); }
    }

    private record State(AStarCellPoint node, int steps) {}

    private static final Comparator<State> ORDER = Comparator
            .comparingDouble((State state) -> state.node.g)
            .thenComparingInt(state -> state.node.position.x)
            .thenComparingInt(state -> state.node.position.y)
            .thenComparing(state -> state.node.isOddStepOfOneTwoOneMovement());

    public static Result compute(Zone zone, CellPoint start, TokenFootprint footprint,
                                 GUID movingTokenId, Set<Token.TerrainModifierOperation> terrainIgnored,
                                 WalkerMetric metric, boolean vblBlocksMove, double movementBudget,
                                 int resultLimit, boolean includeDetails, long timeoutMillis,
                                 int maxExpandedNodes) {
        return compute(zone, start, footprint, movingTokenId, terrainIgnored, metric, vblBlocksMove,
                movementBudget, resultLimit, includeDetails, timeoutMillis, maxExpandedNodes, System::nanoTime);
    }

    static Result compute(Zone zone, CellPoint start, TokenFootprint footprint,
                          GUID movingTokenId, Set<Token.TerrainModifierOperation> terrainIgnored,
                          WalkerMetric metric, boolean vblBlocksMove, double movementBudget,
                          int resultLimit, boolean includeDetails, long timeoutMillis,
                          int maxExpandedNodes, LongSupplier nanoTime) {
        if (Thread.currentThread().isInterrupted()) return empty(PathPreview.Status.CANCELLED, 0, "request_validation", null);
        if (timeoutMillis <= 0 || timeoutMillis > PathPreview.MAX_TIMEOUT_MILLIS
                || maxExpandedNodes <= 0 || maxExpandedNodes > PathPreview.MAX_EXPANDED_NODES
                || !Double.isFinite(movementBudget) || movementBudget < 0
                || resultLimit <= 0 || resultLimit > MAX_DESTINATIONS) {
            return empty(PathPreview.Status.INVALID_INPUT, 0, "request_validation", null);
        }
        var budget = new PathPreview.Budget(timeoutMillis, maxExpandedNodes, nanoTime);
        var destinations = new LinkedHashMap<PathPreview.Cell, State>();
        PathPreview.Status status = PathPreview.Status.SUCCESS;
        String stage = "request_validation";
        String workLimit = null;
        try {
            budget.check();
            PathPreview.require(start != null && terrainIgnored != null);
            var origin = new CellPoint(start.x, start.y);
            Set<Token.TerrainModifierOperation> ignored;
            try { ignored = Set.copyOf(terrainIgnored); }
            catch (NullPointerException error) { throw new PathPreview.Abort(PathPreview.Status.INVALID_INPUT); }
            var validated = PathPreview.validateRequest(zone, origin, origin, footprint, movingTokenId, metric, budget);
            stage = "mask_validation";
            var masks = PreviewMasks.validate(zone, movingTokenId, vblBlocksMove, budget);
            stage = "mask_selection";
            int steps = selectionSteps(zone, movementBudget, maxExpandedNodes, validated);
            // The existing two-end selector with coincident endpoints covers an outward
            // radius of half its step limit, including the native footprint and swept rays.
            var sourceMasks = masks.select(origin, origin, metric, 2 * steps, validated.movingFootprint(), budget);
            stage = "topology_preparation";
            try (var walker = new PreviewAStarSquareEuclideanWalker(zone, metric, budget, validated.terrainCells())) {
                walker.prepareReachability(validated.movingFootprint(), ignored, sourceMasks);
                stage = "search";
                search(zone, origin, movementBudget, walker, budget, destinations);
            }
        } catch (PathPreview.Abort error) {
            status = error.status;
            workLimit = error.resource;
        } catch (RuntimeException error) {
            status = Thread.currentThread().isInterrupted()
                    ? PathPreview.Status.CANCELLED : PathPreview.Status.GEOMETRY_ERROR;
        }
        if (status != PathPreview.Status.SUCCESS && status != PathPreview.Status.WORK_LIMIT
                && status != PathPreview.Status.TIMEOUT) return empty(status, budget.expandedNodes(), stage, workLimit);
        if (Thread.currentThread().isInterrupted()) return empty(PathPreview.Status.CANCELLED, budget.expandedNodes(), stage, null);

        // Only settled destinations are retained. Projection is bounded independently of search.
        var results = new ArrayList<Destination>();
        int routeCellsRemaining = MAX_TOTAL_ROUTE_CELLS;
        boolean detailsTruncated = false;
        for (var entry : destinations.entrySet()) {
            if (results.size() == resultLimit) break;
            var state = entry.getValue();
            List<PathPreview.Cell> route = List.of();
            if (includeDetails && state.steps < MAX_ROUTE_CELLS && state.steps + 1 <= routeCellsRemaining) {
                route = route(state.node);
                routeCellsRemaining -= route.size();
            }
            if (includeDetails && route.isEmpty()) detailsTruncated = true;
            results.add(new Destination(entry.getKey(), state.node.position.getDistanceTraveled(zone), state.steps, route));
        }
        return new Result(status, status == PathPreview.Status.SUCCESS, destinations.size() > results.size(),
                detailsTruncated,
                destinations.size(), results, budget.expandedNodes(),
                status == PathPreview.Status.SUCCESS ? null : stage, workLimit);
    }

    private static int selectionSteps(Zone zone, double allowance, int maxExpandedNodes,
                                      PathPreview.ValidatedRequest validated) {
        // Every step entering a cell without terrain costs at least one raw native cell unit.
        // A settled path cannot repeat a (cell, diagonal parity) state, so even FREE or
        // discounted terrain can contribute at most two extra steps per terrain cell.
        // Counting overlapping and ignored terrain conservatively cannot shrink the envelope.
        int terrainCells = validated.terrainCells().values().stream().mapToInt(Set::size).sum();
        // Native rounding can reduce a reported distance by less than one cell unit.
        // Round outward and include an extra neighbor ring for every evaluated edge.
        // No affordable candidate evaluated within the expansion cap can have more steps
        // than the number of expanded states (the origin itself consumes an expansion).
        return (int) Math.min(maxExpandedNodes,
                Math.ceil(allowance / zone.getUnitsPerCell()) + 2L * terrainCells + 2);
    }

    private static void search(Zone zone, CellPoint origin, double allowance,
                               PreviewAbstractAStarWalker walker, PathPreview.Budget budget,
                               Map<PathPreview.Cell, State> destinations) {
        var queue = new PriorityQueue<>(ORDER);
        var best = new HashMap<AStarCellPoint, State>();
        var settled = new HashSet<AStarCellPoint>();
        var initial = new State(new AStarCellPoint(origin, false), 0);
        queue.add(initial);
        best.put(initial.node, initial);
        while (!queue.isEmpty()) {
            budget.check();
            var current = queue.remove();
            if (best.get(current.node) != current || settled.contains(current.node)) continue;
            budget.expand();
            settled.add(current.node);
            destinations.putIfAbsent(cell(current.node.position), current);
            // Native neighbor evaluation also marks statically blocked states in settled.
            // Unlike the goal search, this never applies a goal-dependent heuristic or window.
            for (var neighbor : walker.reachableNeighbors(current.node, settled)) {
                budget.check();
                double distance = neighbor.position.getDistanceTraveled(zone);
                PathPreview.require(Double.isFinite(neighbor.g) && neighbor.g >= current.node.g
                        && Double.isFinite(distance) && distance >= 0);
                if (distance > allowance) continue;
                // An affordable frontier beyond the supported coordinate envelope is unresolved.
                PathPreview.limit(PathPreview.within(neighbor.position.x, PathPreview.MAX_CELL_COORDINATE)
                        && PathPreview.within(neighbor.position.y, PathPreview.MAX_CELL_COORDINATE), "cell_coordinate");
                var old = best.get(neighbor);
                if (old != null && neighbor.g >= old.node.g) continue;
                var next = new State(neighbor, current.steps + 1);
                best.put(neighbor, next);
                queue.add(next);
            }
        }
        budget.check();
    }

    private static PathPreview.Cell cell(CellPoint position) {
        return new PathPreview.Cell(position.x, position.y);
    }

    private static List<PathPreview.Cell> route(AStarCellPoint node) {
        var cells = new ArrayList<PathPreview.Cell>();
        for (var point = node; point != null; point = point.parent) cells.add(cell(point.position));
        Collections.reverse(cells);
        return cells;
    }

    private static Result empty(PathPreview.Status status, int expanded, String stage, String workLimit) {
        return new Result(status, false, false, false, 0, List.of(), expanded, stage, workLimit);
    }
}
