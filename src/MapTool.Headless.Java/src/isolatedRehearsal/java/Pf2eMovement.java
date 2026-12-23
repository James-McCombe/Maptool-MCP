// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.walker.astar.PathPreview;
import net.rptools.maptool.model.CellPoint;
import net.rptools.maptool.model.Grid;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.server.proto.TokenDto;

/** Detached movement decisions for the separately approved, offline two-round rehearsal. */
final class Pf2eMovement {
    private static final int UNITS = 5;
    private static final int ACTOR_COUNT = 5;
    private static final int TARGET_INDEX = 1;
    private static final long TURN_TIMEOUT_MS = 20_000;
    private static final long ROUTE_TIMEOUT_MS = 5_000;

    private Pf2eMovement() {}

    /** Produces the proposed DTO only. The caller owns callback execution and verification. */
    record Decision(TokenDto moved, int cost, int steps, String stopReason, int dx, int dy) {}

    static Decision plan(MapToolClient client, Zone zone, Token actor, int turn) {
        IsolatedNetworkGuard.requireMode("offline");
        require(EventQueue.isDispatchThread() && turn >= 0 && turn < 2 * ACTOR_COUNT);
        require(client.getCampaign().getZone(zone.getId()) == zone && zone.getToken(actor.getId()) == actor);
        var initiative = zone.getInitiativeList();
        int index = turn % ACTOR_COUNT;
        require(initiative.getSize() == ACTOR_COUNT && initiative.getCurrent() == index
                && initiative.getRound() == 2 + turn / ACTOR_COUNT && initiative.getToken(index) == actor);

        // The reviewed pursuit assumes five single-cell participants and no terrain costs.
        // Movement masks and walls are handled independently by the native walker.
        var grid = zone.getGrid();
        var catalog = detachedGrid(grid);
        var occupied = new HashSet<PathPreview.Cell>();
        var roster = new HashSet<Token>();
        var baseline = actor.toDto();
        var start = NativeMoveToken.validate(baseline, grid);
        PathPreview.Cell target = null;
        for (int entry = 0; entry < ACTOR_COUNT; entry++) {
            var token = initiative.getToken(entry);
            require(token != null && roster.add(token) && !initiative.getTokenInitiative(entry).isHolding());
            var cell = NativeMoveToken.validate(token.toDto(), grid);
            var footprint = token.getFootprint(catalog).getOccupiedCells(new CellPoint(cell.x(), cell.y()));
            require(footprint.size() == 1 && footprint.contains(new CellPoint(cell.x(), cell.y())));
            require(occupied.add(cell));
            if (entry == TARGET_INDEX) target = cell;
        }
        for (var token : zone.getAllTokens()) {
            var scalars = token.clone();
            require(scalars.getTerrainModifierOperation() == Token.TerrainModifierOperation.NONE);
            require(scalars.getLayer() != Zone.Layer.TOKEN || roster.contains(token));
        }
        require(occupied.remove(start) && target != null);
        int budget = index == 0 ? 40 : 25;
        var planner = new Planner(client, zone, actor, start, Set.copyOf(occupied));
        Route route;
        if (index == TARGET_INDEX) {
            var destination = turn < ACTOR_COUNT ? new PathPreview.Cell(start.x() + 5, start.y())
                    : new PathPreview.Cell(start.x(), start.y() - 5);
            route = planner.preview(destination);
            require(route != null && route.cost() == budget && route.cells().size() == 6
                    && planner.lastAffordable(route, budget, null) == 5);
        } else {
            route = planner.pursue(target, budget);
        }
        require(!occupied.contains(route.cells().getLast()) && baseline.equals(actor.toDto()));
        var end = route.cells().getLast();
        return new Decision(NativeMoveToken.moved(baseline, grid, route.cells()), route.cost(),
                route.cells().size() - 1, index == TARGET_INDEX ? "budget" : route.stop(),
                end.x() - start.x(), end.y() - start.y());
    }

    private static Grid detachedGrid(Grid grid) {
        try {
            return (Grid) grid.clone();
        } catch (CloneNotSupportedException error) {
            throw new IllegalStateException("Offline pursuit grid could not be detached");
        }
    }

    record Route(List<PathPreview.Cell> cells, int[] costs, String stop) {
        int cost() { return costs[costs.length - 1]; }
    }

    private static boolean adjacent(PathPreview.Cell a, PathPreview.Cell b) {
        return Math.max(Math.abs(a.x() - b.x()), Math.abs(a.y() - b.y())) == 1;
    }

    static int[] prefixCosts(List<PathPreview.Cell> cells) {
        require(!cells.isEmpty() && new HashSet<>(cells).size() == cells.size());
        int[] costs = new int[cells.size()];
        int diagonals = 0;
        for (int i = 1; i < cells.size(); i++) {
            var from = cells.get(i - 1);
            var to = cells.get(i);
            require(adjacent(from, to));
            boolean diagonal = from.x() != to.x() && from.y() != to.y();
            if (diagonal) diagonals++;
            costs[i] = costs[i - 1] + UNITS * (diagonal && diagonals % 2 == 0 ? 2 : 1);
        }
        return costs;
    }

    static Route affordablePrefix(Route route, int budget, PathPreview.Cell target, Set<PathPreview.Cell> occupied) {
        int last = lastAffordable(route, budget, target, occupied);
        if (last == 0) return null;
        String stop = adjacent(route.cells().get(last), target) ? "adjacent"
                : last + 1 < route.cells().size() && route.costs()[last + 1] <= budget ? "occupied" : "budget";
        return new Route(List.copyOf(route.cells().subList(0, last + 1)),
                java.util.Arrays.copyOf(route.costs(), last + 1), stop);
    }

    static int lastAffordable(Route route, int budget, PathPreview.Cell target, Set<PathPreview.Cell> occupied) {
        int i = 0;
        while (i + 1 < route.cells().size() && route.costs()[i + 1] <= budget
                && !occupied.contains(route.cells().get(i + 1))
                && (target == null || !adjacent(route.cells().get(i), target))) i++;
        return i;
    }

    static boolean prefer(Route candidate, int goalCost, Route best, int bestGoalCost) {
        if (best == null) return true;
        boolean candidateAdjacent = candidate.stop().equals("adjacent");
        boolean bestAdjacent = best.stop().equals("adjacent");
        if (candidateAdjacent != bestAdjacent) return candidateAdjacent;
        if (candidate.cost() != best.cost())
            return candidateAdjacent ? candidate.cost() < best.cost() : candidate.cost() > best.cost();
        return goalCost < bestGoalCost;
    }

    private static final class Planner {
        private final MapToolClient client;
        private final Zone zone;
        private final Token actor;
        private final PathPreview.Cell start;
        private final Set<PathPreview.Cell> occupied;
        private final long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TURN_TIMEOUT_MS);

        private Planner(MapToolClient client, Zone zone, Token actor, PathPreview.Cell start,
                        Set<PathPreview.Cell> occupied) {
            this.client = client;
            this.zone = zone;
            this.actor = actor;
            this.start = start;
            this.occupied = occupied;
        }

        private Route preview(PathPreview.Cell goal) {
            var snapshot = NativePathSnapshot.capture(client, zone, actor, goal.x(), goal.y());
            require(snapshot.gridMetric().equals("ONE_TWO_ONE") && snapshot.unitsPerCell() == UNITS
                    && snapshot.rounding().equals("NONE") && !snapshot.vblBlocksMovement());
            require(snapshot.startX() == start.x() && snapshot.startY() == start.y());
            long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            require(remaining > 0);
            // This is a synchronous, detached geometry calculation. Its offline caller owns
            // the model thread and an external process deadline; it never waits on an EDT task.
            var result = snapshot.compute(Math.min(remaining, ROUTE_TIMEOUT_MS));
            require(System.nanoTime() < deadline);
            if (result.status() == PathPreview.Status.EXHAUSTED) return null;
            require(result.status() == PathPreview.Status.SUCCESS && result.distance().isPresent());
            var cells = result.cells();
            require(!cells.isEmpty() && cells.getFirst().equals(start) && cells.getLast().equals(goal));
            var route = new Route(cells, prefixCosts(cells), null);
            require(route.cost() == result.distance().getAsDouble());
            return route;
        }

        private int lastAffordable(Route route, int budget, PathPreview.Cell target) {
            return Pf2eMovement.lastAffordable(route, budget, target, occupied);
        }

        private Route pursue(PathPreview.Cell target, int budget) {
            require(!adjacent(start, target));
            Route best = null;
            int bestGoalCost = Integer.MAX_VALUE;
            // Enumerate in Y, X order, which breaks ties deterministically.
            for (int y = target.y() - 1; y <= target.y() + 1; y++) {
                for (int x = target.x() - 1; x <= target.x() + 1; x++) {
                    var goal = new PathPreview.Cell(x, y);
                    if (occupied.contains(goal) || goal.equals(target)) continue;
                    var route = preview(goal);
                    if (route == null) continue;
                    // A successful native preview provides a legal prefix without
                    // replacing it with a different A* route to the shorter endpoint.
                    var prefix = affordablePrefix(route, budget, target, occupied);
                    if (prefix == null) continue;
                    prefix = spendRemainder(route, prefix.cells().size() - 1, prefix, budget, target);
                    if (prefer(prefix, route.cost(), best, bestGoalCost)) {
                        best = prefix;
                        bestGoalCost = route.cost();
                    }
                }
            }
            require(best != null);
            return best;
        }

        private Route spendRemainder(Route candidate, int index, Route prefix, int budget, PathPreview.Cell target) {
            var from = prefix.cells().getLast();
            if (!prefix.stop().equals("budget") || prefix.cost() != budget - UNITS || adjacent(from, target)
                    || index + 1 >= candidate.cells().size() || candidate.costs()[index] != prefix.cost()
                    || candidate.costs()[index + 1] - candidate.costs()[index] != 2 * UNITS) return prefix;
            var next = candidate.cells().get(index + 1);
            if (next.x() == from.x() || next.y() == from.y()) return prefix;
            var goal = candidate.cells().getLast();
            var x = new PathPreview.Cell(next.x(), from.y());
            var y = new PathPreview.Cell(from.x(), next.y());
            // Try the straight component with the greater remaining gap first (X on ties).
            var alternatives = Math.abs(goal.x() - from.x()) >= Math.abs(goal.y() - from.y())
                    ? List.of(x, y) : List.of(y, x);
            for (var endpoint : alternatives) {
                if (occupied.contains(endpoint) || !advancesToward(from, endpoint, goal)) continue;
                var improved = preview(endpoint);
                if (improved != null && improved.cost() == budget
                        && lastAffordable(improved, budget, target) == improved.cells().size() - 1)
                    return new Route(improved.cells(), improved.costs(),
                            adjacent(improved.cells().getLast(), target) ? "adjacent" : "budget");
            }
            return prefix;
        }

        private static boolean advancesToward(PathPreview.Cell from, PathPreview.Cell endpoint, PathPreview.Cell goal) {
            return Math.abs(goal.x() - endpoint.x()) + Math.abs(goal.y() - endpoint.y())
                    < Math.abs(goal.x() - from.x()) + Math.abs(goal.y() - from.y());
        }
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("Offline pursuit movement precondition failed");
    }
}
