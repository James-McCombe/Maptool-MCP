// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.client.walker.astar;

import java.awt.EventQueue;
import java.awt.Point;
import java.awt.geom.Area;
import java.awt.geom.Line2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.Point2D;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import net.rptools.maptool.client.walker.WalkerMetric;
import net.rptools.maptool.model.CellPoint;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.GridlessGrid;
import net.rptools.maptool.model.Label;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Token.TerrainModifierOperation;
import net.rptools.maptool.model.TokenFootprint;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.topology.Wall;

/** Independent synthetic expectations for a bounded outward native search. */
final class ReachabilityTests {
    private static final long TIMEOUT = 5000;
    private static final int WORK = 20000;
    private static final int LIMIT = 512;
    private static final WalkerMetric METRIC = WalkerMetric.ONE_TWO_ONE;
    private static final TokenFootprint MEDIUM = new TokenFootprint("Synthetic one cell");
    private static final TokenFootprint LARGE = new TokenFootprint("Synthetic two by two",
            new Point(1, 0), new Point(0, 1), new Point(1, 1));
    private static final PathPreview.Cell ORIGIN = new PathPreview.Cell(0, 0);

    private ReachabilityTests() {}

    static void run() throws Exception {
        openGrid();
        truncationAndDetails();
        terrainAndRounding();
        parityThroughFreeTerrain();
        topologyAndFootprints();
        denseReachabilityMasks();
        failureBoundariesAndPreservation();
        System.out.println("ReachabilityTests passed (complete regions, costs, parity, truncation, topology and failure boundaries)");
    }

    private static void openGrid() {
        // Independently enumerate the exact finite region for each native square metric.
        // The 40-unit case uses the consumer experiment's allowance and 5-unit scale.
        for (var metric : List.of(WalkerMetric.ONE_ONE_ONE, WalkerMetric.ONE_TWO_ONE,
                WalkerMetric.MANHATTAN, WalkerMetric.NO_DIAGONALS)) {
            var result = query(zone(), MEDIUM, null, Set.of(), metric, false, 40, LIMIT, true);
            complete(result, "open grid " + metric);
            var expected = new HashMap<PathPreview.Cell, Double>();
            for (int y = -8; y <= 8; y++) {
                for (int x = -8; x <= 8; x++) {
                    int diagonal = Math.min(Math.abs(x), Math.abs(y));
                    int straight = Math.max(Math.abs(x), Math.abs(y)) - diagonal;
                    int cost = straight + switch (metric) {
                        case ONE_ONE_ONE -> diagonal;
                        case ONE_TWO_ONE -> diagonal + diagonal / 2;
                        case MANHATTAN, NO_DIAGONALS -> 2 * diagonal;
                    };
                    if (cost <= 8) expected.put(new PathPreview.Cell(x, y), cost * 5.0);
                }
            }
            check(result.reachableCount() == expected.size(), "complete count " + metric);
            check(!result.resultsTruncated(), "open grid response fits requested limit");
            var actual = destinations(result);
            check(actual.keySet().equals(expected.keySet()), "exact reachable region " + metric);
            for (var expectedCell : expected.entrySet()) {
                var destination = actual.get(expectedCell.getKey());
                close(destination.distance(), expectedCell.getValue(), "open-grid cost " + expectedCell.getKey());
                verifyRoute(destination, ORIGIN, metric, true);
            }
            if (metric == METRIC) check(result.reachableCount() == 205, "40-unit alternating region includes 205 cells");
        }
        var zero = query(zone(), MEDIUM, null, Set.of(), METRIC, false, 0, LIMIT, true);
        complete(zero, "zero budget");
        check(destinations(zero).keySet().equals(Set.of(ORIGIN)), "zero budget on plain terrain includes origin only");
        verifyRoute(zero.destinations().getFirst(), ORIGIN, METRIC, true);
    }

    private static void truncationAndDetails() {
        var zone = zone();
        var full = query(zone, MEDIUM, null, Set.of(), METRIC, false, 40, LIMIT, true);
        var limited = query(zone, MEDIUM, null, Set.of(), METRIC, false, 40, 10, false);
        complete(limited, "response limit");
        check(limited.resultsTruncated() && limited.reachableCount() == full.reachableCount(),
                "response truncation is independent of search completeness");
        check(limited.destinations().size() == 10, "response limit respected");
        var all = destinations(full);
        for (var entry : limited.destinations()) {
            var expected = all.get(entry.cell());
            check(expected != null, "truncated response contains known destination");
            close(entry.distance(), expected.distance(), "truncated response preserves cost");
            check(entry.stepCount() == expected.stepCount() && entry.cells().isEmpty(), "summary excludes paths only");
        }
        check(limited.equals(query(zone, MEDIUM, null, Set.of(), METRIC, false, 40, 10, false)),
                "bounded results and tie-breaking are deterministic");
        expectImmutable(full.destinations());
        expectImmutable(full.destinations().getFirst().cells());

        // A large affordable region exceeds both aggregate route-detail and response limits.
        // Keep these flags independent: search is complete, returned results are capped,
        // and requested route details are omitted once the aggregate 4096-cell budget ends.
        var bounded = query(zone, MEDIUM, null, Set.of(), WalkerMetric.ONE_ONE_ONE,
                false, 90, LIMIT, true);
        complete(bounded, "large detailed allowance");
        check(bounded.reachableCount() > LIMIT && bounded.destinations().size() == LIMIT,
                "large allowance reaches beyond response limit");
        check(bounded.resultsTruncated(), "large allowance truncates results");
        int routeCells = bounded.destinations().stream().mapToInt(value -> value.cells().size()).sum();
        check(routeCells <= 4096, "aggregate route detail limit respected");
        check(bounded.destinations().stream().anyMatch(value -> value.cells().isEmpty()),
                "requested route detail omitted after aggregate limit");
        check(bounded.detailsTruncated(), "large allowance reports detail truncation");
        check(bounded.searchComplete(), "projection truncation does not make search incomplete");
    }

    private static void terrainAndRounding() {
        var target = new PathPreview.Cell(1, 0);
        for (var operation : List.of(TerrainModifierOperation.ADD, TerrainModifierOperation.MULTIPLY,
                TerrainModifierOperation.FREE, TerrainModifierOperation.BLOCK)) {
            var zone = zone();
            terrain(zone, target, operation, 2);
            var result = query(zone, MEDIUM, null, Set.of(), METRIC, false, 10, LIMIT, true);
            complete(result, "terrain " + operation);
            var cells = destinations(result);
            switch (operation) {
                case ADD -> close(cells.get(target).distance(), 7, "native ADD");
                case MULTIPLY -> close(cells.get(target).distance(), 10, "native MULTIPLY");
                case FREE -> close(cells.get(target).distance(), 0, "native FREE");
                case BLOCK -> check(!cells.containsKey(target), "native BLOCK excludes target");
                default -> throw new AssertionError(operation);
            }
            var exempt = query(zone, MEDIUM, null, Set.of(operation), METRIC, false, 5, LIMIT, true);
            complete(exempt, "terrain exemption " + operation);
            close(destinations(exempt).get(target).distance(), 5, "terrain exemption " + operation);
        }
        var stacked = zone();
        terrain(stacked, target, TerrainModifierOperation.ADD, 2);
        terrain(stacked, target, TerrainModifierOperation.ADD, 3);
        terrain(stacked, target, TerrainModifierOperation.MULTIPLY, 2);
        terrain(stacked, target, TerrainModifierOperation.MULTIPLY, 3);
        var stackedResult = query(stacked, MEDIUM, null, Set.of(), METRIC, false, 30, LIMIT, true);
        complete(stackedResult, "stacked terrain");
        close(destinations(stackedResult).get(target).distance(), 30, "stacked native cost");

        // The raw 7-unit route qualifies under either native rounding mode, not NONE.
        for (var rounding : Zone.AStarRoundingOptions.values()) {
            var zone = zone();
            zone.setAStarRounding(rounding);
            terrain(zone, target, TerrainModifierOperation.ADD, 2);
            var result = query(zone, MEDIUM, null, Set.of(), METRIC, false, 5, LIMIT, true);
            complete(result, "rounding " + rounding);
            if (rounding == Zone.AStarRoundingOptions.NONE) {
                check(!destinations(result).containsKey(target), "raw route exceeds budget");
            } else {
                close(destinations(result).get(target).distance(), 5, "rounded route qualifies");
            }
        }
        var free = zone();
        terrain(free, target, TerrainModifierOperation.FREE, 0);
        terrain(free, new PathPreview.Cell(2, 0), TerrainModifierOperation.FREE, 0);
        var zero = query(free, MEDIUM, null, Set.of(), METRIC, false, 0, LIMIT, true);
        complete(zero, "zero-cost chain");
        check(destinations(zero).keySet().equals(Set.of(ORIGIN, target, new PathPreview.Cell(2, 0))),
                "zero budget expands reachable free cells");
    }

    private static void parityThroughFreeTerrain() {
        var zone = zone();
        var east = new PathPreview.Cell(1, 0);
        var junction = new PathPreview.Cell(1, 1);
        var goal = new PathPreview.Cell(2, 2);
        terrain(zone, east, TerrainModifierOperation.MULTIPLY, 0.5);
        terrain(zone, junction, TerrainModifierOperation.FREE, 0);

        // Direct diagonal into the free junction has zero cost and odd parity. A more
        // expensive path to the same junction (east, then cardinal) costs 2.5 with even
        // parity, permitting the next diagonal for 5 instead of 10. A per-cell-only
        // cheapest-state table can incorrectly exclude the goal under a 7.5-unit budget.
        var result = query(zone, MEDIUM, null, Set.of(), METRIC, false, 7.5, LIMIT, true);
        complete(result, "distinct parity at free junction");
        var cells = destinations(result);
        close(cells.get(junction).distance(), 0, "minimum cost of junction");
        var reachable = cells.get(goal);
        check(reachable != null, "even parity state reaches goal within budget");
        close(reachable.distance(), 7.5, "even parity goal cost");
        check(reachable.stepCount() == 3 && reachable.cells().equals(List.of(ORIGIN, east, junction, goal)),
                "route preserves more expensive intermediate parity state");
        var below = query(zone, MEDIUM, null, Set.of(), METRIC, false, 7.49, LIMIT, false);
        complete(below, "below parity route cost");
        check(!destinations(below).containsKey(goal), "goal excluded just below exact cost");
    }

    private static void topologyAndFootprints() {
        var blocked = new PathPreview.Cell(1, 0);
        var visionOnly = new PathPreview.Cell(0, 1);
        var zone = zone();
        mask(zone, Zone.TopologyType.MBL, 65, 15, 20, 20);
        mask(zone, Zone.TopologyType.WALL_VBL, 15, 65, 20, 20);
        for (boolean visionBlocks : List.of(false, true)) {
            var result = query(zone, MEDIUM, null, Set.of(), METRIC, visionBlocks, 5, LIMIT, true);
            complete(result, "topology policy " + visionBlocks);
            var cells = destinations(result);
            check(!cells.containsKey(blocked), "MBL always blocks");
            check(cells.containsKey(visionOnly) != visionBlocks, "VBL follows native movement policy");
        }
        var barrier = new Line2D.Double(-40, 100, 200, 100);
        var wallZone = zone();
        wallZone.getWalls().string(new Point2D.Double(-40, 100),
                b -> b.push(new Point2D.Double(200, 100), new Wall.Data()));
        var goal = new PathPreview.Cell(0, 4);
        var result = query(wallZone, MEDIUM, null, Set.of(), METRIC, false, 30, LIMIT, true);
        complete(result, "wall detour");
        var detour = destinations(result).get(goal);
        close(detour.distance(), 30, "native wall detour cost");
        verifyRoute(detour, ORIGIN, METRIC, true);
        for (int i = 1; i < detour.cells().size(); i++) {
            var from = detour.cells().get(i - 1);
            var to = detour.cells().get(i);
            check(!barrier.intersectsLine(from.x() * 50 + 25, from.y() * 50 + 25,
                    to.x() * 50 + 25, to.y() * 50 + 25), "route does not cross wall");
        }
        var shortBudget = query(wallZone, MEDIUM, null, Set.of(), METRIC, false, 25, LIMIT, false);
        complete(shortBudget, "wall detour exceeds budget");
        check(!destinations(shortBudget).containsKey(goal), "direct distance is not reachable route cost");

        var footprintZone = zone();
        var footprintGoal = new PathPreview.Cell(2, 0);
        mask(footprintZone, Zone.TopologyType.MBL, 165, 65, 20, 20);
        var single = query(footprintZone, MEDIUM, null, Set.of(), METRIC, false, 10, LIMIT, false);
        var multi = query(footprintZone, LARGE, null, Set.of(), METRIC, false, 10, LIMIT, false);
        complete(single, "single footprint");
        complete(multi, "multi-cell footprint");
        check(destinations(single).containsKey(footprintGoal) && !destinations(multi).containsKey(footprintGoal),
                "far footprint corner is blocked even when anchor is clear");

        var actorZone = zone();
        var actor = token(actorZone, ORIGIN);
        actor.setMaskTopology(Zone.TopologyType.MBL, new Area(new Rectangle2D.Double(15, 15, 20, 20)));
        check(actor.getTransformedMaskTopology(actorZone, Zone.TopologyType.MBL).contains(25, 25),
                "actor fixture mask surrounds origin center");
        var withActorMask = query(actorZone, MEDIUM, null, Set.of(), METRIC, false, 5, LIMIT, false);
        var withoutActorMask = query(actorZone, MEDIUM, actor.getId(), Set.of(), METRIC, false, 5, LIMIT, false);
        complete(withActorMask, "actor mask included");
        complete(withoutActorMask, "actor mask excluded");
        check(destinations(withActorMask).size() == 1 && destinations(withoutActorMask).size() == 9,
                "moving actor's own masks are excluded only when identity is supplied");
    }

    private static void denseReachabilityMasks() {
        var distant = zone();
        addDisjointContours(distant, 3000, 2500);
        var preview = PathPreview.compute(distant, new CellPoint(0, 0), new CellPoint(8, 0), MEDIUM,
                null, Set.of(), WalkerMetric.ONE_TWO_ONE, false, TIMEOUT, WORK);
        check(preview.status() == PathPreview.Status.SUCCESS, "path preview succeeds with 515 distant mask segments");
        var reachability = query(distant, MEDIUM, null, Set.of(), METRIC, false, 40, LIMIT, true);
        complete(reachability, "reachability excludes distant dense contours");
        check(reachability.reachableCount() == 205, "distant dense contours preserve exact 40-unit region");
        close(destinations(reachability).get(new PathPreview.Cell(8, 0)).distance(), 40,
                "distant dense contours preserve ONE_TWO_ONE endpoint cost");
        check(reachability.failureStage() == null, "successful mask selection has no failure stage");

        var relevant = zone();
        addDisjointContours(relevant, -200, -200);
        var limited = query(relevant, MEDIUM, null, Set.of(), METRIC, false, 40, LIMIT, true);
        incomplete(limited, PathPreview.Status.WORK_LIMIT, "dense relevant contours exceed mask budget");
        check(limited.expandedNodes() == 0, "relevant contour budget fails before search expansion");
        check("mask_selection".equals(limited.failureStage()), "relevant contour failure identifies mask selection");
        check("selected_mask_segments".equals(limited.workLimit()), "relevant contour failure reports selected segment budget");

        var freeCorridor = zone();
        for (int x = 1; x <= 20; x++) {
            terrain(freeCorridor, new PathPreview.Cell(x, 0), TerrainModifierOperation.FREE, 0);
        }
        addDisjointContours(freeCorridor, 1000, 0);
        var corridor = query(freeCorridor, MEDIUM, null, Set.of(), METRIC, false, 40, LIMIT, true);
        incomplete(corridor, PathPreview.Status.WORK_LIMIT, "discounted corridor retains conservative contour selection");
        check(corridor.expandedNodes() == 0, "discounted corridor contour failure precedes expansion");
        check("mask_selection".equals(corridor.failureStage()), "discounted corridor failure identifies mask selection");
    }

    private static void addDisjointContours(Zone zone, int x, int y) {
        var area = new Area();
        for (int i = 0; i < 103; i++) {
            area.add(new Area(new Rectangle2D.Double(x + i * 4, y, 2, 2)));
        }
        zone.updateMaskTopology(area, false, Zone.TopologyType.MBL);
    }

    private static void failureBoundariesAndPreservation() throws Exception {
        var zone = zone();
        zone.putLabel(new Label("Existing annotation", 42, 75));
        var terrainCell = new PathPreview.Cell(1, 0);
        terrain(zone, terrainCell, TerrainModifierOperation.ADD, 2);
        var start = new CellPoint(0, 0, 12, 13);
        start.setAStarCanceled(true);
        var ignored = Set.of(TerrainModifierOperation.ADD);
        var baseline = zone.toDto();
        var baselineFootprint = MEDIUM.toDto();
        var workLimited = PathReachability.compute(zone, start, MEDIUM, null, ignored, METRIC, false,
                40, LIMIT, true, TIMEOUT, 1);
        incomplete(workLimited, PathPreview.Status.WORK_LIMIT, "one expansion is incomplete");
        check(workLimited.expandedNodes() <= 1 && workLimited.reachableCount() < 205, "work bounded");
        for (var cell : workLimited.destinations()) verifyRoute(cell, ORIGIN, METRIC, true);

        var clock = new AtomicLong();
        incomplete(PathReachability.compute(zone, start, MEDIUM, null, ignored, METRIC, false,
                40, LIMIT, true, 1, WORK, () -> clock.getAndAdd(2_000_000L)),
                PathPreview.Status.TIMEOUT, "deadline expiry");
        try {
            Thread.currentThread().interrupt();
            failure(PathReachability.compute(zone, start, MEDIUM, null, ignored, METRIC, false,
                    40, LIMIT, true, TIMEOUT, WORK), PathPreview.Status.CANCELLED, "interruption");
            check(Thread.currentThread().isInterrupted(), "interrupt flag preserved");
        } finally {
            Thread.interrupted();
        }
        for (double invalid : new double[] {-1, Double.NaN, Double.POSITIVE_INFINITY}) {
            failure(query(zone, MEDIUM, null, ignored, METRIC, false, invalid, LIMIT, true),
                    PathPreview.Status.INVALID_INPUT, "invalid movement budget");
        }
        failure(query(zone, MEDIUM, null, ignored, METRIC, false, 5, 0, false),
                PathPreview.Status.INVALID_INPUT, "invalid response limit");
        failure(query(zone, MEDIUM, null, ignored, METRIC, false, 5, LIMIT + 1, false),
                PathPreview.Status.INVALID_INPUT, "oversized response limit");
        failure(PathReachability.compute(zone, start, MEDIUM, null, ignored, METRIC, false,
                40, LIMIT, true, 0, WORK), PathPreview.Status.INVALID_INPUT, "invalid timeout");
        failure(PathReachability.compute(zone, start, MEDIUM, null, ignored, METRIC, false,
                40, LIMIT, true, TIMEOUT, 0), PathPreview.Status.INVALID_INPUT, "invalid work budget");
        var gridless = zone();
        gridless.setGrid(new GridlessGrid());
        failure(query(gridless, MEDIUM, null, ignored, METRIC, false, 5, LIMIT, false),
                PathPreview.Status.INVALID_INPUT, "unsupported grid");
        var negativeTerrain = zone();
        terrain(negativeTerrain, terrainCell, TerrainModifierOperation.ADD, -1);
        failure(query(negativeTerrain, MEDIUM, null, Set.of(), METRIC, false, 5, LIMIT, false),
                PathPreview.Status.INVALID_INPUT, "negative additive cost unsupported");
        var thin = zone();
        thin.updateMaskTopology(new Area(new Rectangle2D.Double(24.999999, 15, 0.000001, 20)),
                false, Zone.TopologyType.MBL);
        failure(query(thin, MEDIUM, null, Set.of(), METRIC, false, 5, LIMIT, false),
                PathPreview.Status.GEOMETRY_ERROR, "native precision reduction must not omit a barrier");

        var recovered = PathReachability.compute(zone, start, MEDIUM, null, ignored, METRIC, false,
                40, LIMIT, true, TIMEOUT, WORK);
        complete(recovered, "later independent search succeeds after failures");
        check(recovered.reachableCount() == 205, "caller leg costs and flags ignored");
        check(start.x == 0 && start.y == 0 && start.distanceTraveled == 12
                && start.distanceTraveledWithoutTerrain == 13 && start.isAStarCanceled(), "caller start preserved");
        check(MEDIUM.toDto().equals(baselineFootprint), "caller footprint preserved");
        check(ignored.equals(Set.of(TerrainModifierOperation.ADD)), "caller exemptions preserved");
        EventQueue.invokeAndWait(() -> {});
        check(zone.toDto().equals(baseline), "zone and labels preserved after success and failures");
    }

    private static Zone zone() {
        var zone = new Zone();
        zone.setName("Synthetic reachability");
        zone.setBackgroundPaint(new DrawableColorPaint(0));
        zone.setGrid(new SquareGrid());
        zone.getGrid().setSize(50);
        zone.getGrid().setOffset(0, 0);
        zone.setUnitsPerCell(5);
        zone.setAStarRounding(Zone.AStarRoundingOptions.NONE);
        return zone;
    }

    private static Token token(Zone zone, PathPreview.Cell cell) {
        var token = PathPreviewTests.syntheticToken();
        token.setX(cell.x() * 50);
        token.setY(cell.y() * 50);
        token.setFootprint(zone.getGrid(), zone.getGrid().getDefaultFootprint());
        zone.putToken(token);
        return token;
    }

    private static void terrain(Zone zone, PathPreview.Cell cell, TerrainModifierOperation operation, double cost) {
        var token = token(zone, cell);
        token.setTerrainModifierOperation(operation);
        token.setTerrainModifier(cost);
    }

    private static void mask(Zone zone, Zone.TopologyType type, int x, int y, int width, int height) {
        zone.updateMaskTopology(new Area(new Rectangle2D.Double(x, y, width, height)), false, type);
    }

    private static PathReachability.Result query(Zone zone, TokenFootprint footprint, GUID actor,
            Set<TerrainModifierOperation> ignored, WalkerMetric metric, boolean vblBlocks,
            double budget, int limit, boolean details) {
        return PathReachability.compute(zone, new CellPoint(0, 0), footprint, actor, ignored,
                metric, vblBlocks, budget, limit, details, TIMEOUT, WORK);
    }

    private static Map<PathPreview.Cell, PathReachability.Destination> destinations(PathReachability.Result result) {
        var cells = new HashMap<PathPreview.Cell, PathReachability.Destination>();
        for (var destination : result.destinations()) {
            check(cells.put(destination.cell(), destination) == null, "unique destination coordinate");
        }
        return cells;
    }

    private static void verifyRoute(PathReachability.Destination destination, PathPreview.Cell start,
            WalkerMetric metric, boolean verifyBaseCost) {
        var route = destination.cells();
        check(!route.isEmpty() && route.getFirst().equals(start) && route.getLast().equals(destination.cell()),
                "route includes origin and destination");
        check(route.size() == destination.stepCount() + 1, "step count agrees with route details");
        int straights = 0;
        int diagonals = 0;
        for (int i = 1; i < route.size(); i++) {
            var from = route.get(i - 1);
            var to = route.get(i);
            int dx = Math.abs(from.x() - to.x());
            int dy = Math.abs(from.y() - to.y());
            check(dx <= 1 && dy <= 1 && dx + dy > 0, "adjacent route steps");
            if (dx == 1 && dy == 1) diagonals++;
            else straights++;
        }
        if (verifyBaseCost) {
            int cost = straights + switch (metric) {
                case ONE_ONE_ONE -> diagonals;
                case ONE_TWO_ONE -> diagonals + diagonals / 2;
                case MANHATTAN -> diagonals * 2;
                case NO_DIAGONALS -> {
                    check(diagonals == 0, "forbidden diagonal absent");
                    yield 0;
                }
            };
            close(destination.distance(), cost * 5.0, "independent route cost");
        }
    }

    private static void complete(PathReachability.Result result, String name) {
        check(result.status() == PathPreview.Status.SUCCESS && result.searchComplete(), name + ": " + result.status());
        check(result.reachableCount() >= result.destinations().size(), name + ": count covers returned cells");
    }

    private static void incomplete(PathReachability.Result result, PathPreview.Status status, String name) {
        check(result.status() == status && !result.searchComplete(), name + ": " + result.status());
        check(result.reachableCount() >= result.destinations().size(), name + ": only proven destinations returned");
        check(new HashSet<>(result.destinations().stream().map(PathReachability.Destination::cell).toList()).size()
                == result.destinations().size(), name + ": unique destinations on incomplete search");
    }

    private static void failure(PathReachability.Result result, PathPreview.Status status, String name) {
        incomplete(result, status, name);
        check(result.destinations().isEmpty() && result.reachableCount() == 0, name + ": no usable partial results");
    }

    private static void expectImmutable(List<?> values) {
        try {
            values.clear();
            throw new AssertionError("result list must be immutable");
        } catch (UnsupportedOperationException expected) {
            // Immutable result contract.
        }
    }

    private static void close(double actual, double expected, String message) {
        check(Math.abs(actual - expected) < 1e-9, message + ": expected " + expected + ", got " + actual);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
