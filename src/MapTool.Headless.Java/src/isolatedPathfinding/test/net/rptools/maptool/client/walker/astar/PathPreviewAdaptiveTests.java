// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.client.walker.astar;

import java.awt.Point;
import java.awt.geom.Area;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntConsumer;
import java.util.function.LongSupplier;
import net.rptools.maptool.client.walker.WalkerMetric;
import net.rptools.maptool.model.CellPoint;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Token.TerrainModifierOperation;
import net.rptools.maptool.model.TokenFootprint;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.topology.MaskTopology;
import net.rptools.maptool.model.topology.Wall;

/** Synthetic cases for window growth, focused topology and shared query budgets. */
final class PathPreviewAdaptiveTests {
    private static final PathPreview.Cell ORIGIN = new PathPreview.Cell(0, 0);
    private static final TokenFootprint MEDIUM = new TokenFootprint("Synthetic single cell");
    private static final WalkerMetric CARDINAL = WalkerMetric.NO_DIAGONALS;
    private static final WalkerMetric ALTERNATING = WalkerMetric.ONE_TWO_ONE;
    private static final int INITIAL = 25;
    private static final long TIMEOUT = 5000;
    private static final int WORK = 20000;

    private PathPreviewAdaptiveTests() {}

    static void run() {
        defaultAndLongRoutes();
        adaptAroundBarrier();
        adaptAfterExpensiveRoute();
        discountedCostsAndBudgets();
        denseGeometry();
        footprintAndBoundary();
        translatedFootprints();
        maskSelectionClosure();
        cumulativePreparedMaskPoints();
        malformedTokenMasks();
        nativeWindowComparison();
        System.out.println("PathPreviewAdaptiveTests passed (windows, detours, cumulative budgets and focused topology)");
    }

    private static void defaultAndLongRoutes() {
        check(PathPreview.DEFAULT_INITIAL_SEARCH_SQUARES == INITIAL, "default initial window is 25 squares");
        Zone zone = zone();
        var goal = new PathPreview.Cell(30, 0);
        var windows = new ArrayList<Integer>();
        var observed = observe(zone, goal, MEDIUM, CARDINAL, false, INITIAL, windows);
        success("exact thirty-square route", observed, goal, 150, CARDINAL, true);
        check(windows.equals(List.of(30)), "goal at 30 starts with exactly 30 squares, got " + windows);
        var ordinary = PathPreview.compute(zone, new CellPoint(0, 0), new CellPoint(30, 0), MEDIUM,
                null, Set.of(), CARDINAL, false, TIMEOUT, WORK);
        check(ordinary.equals(observed), "default entry point agrees with explicit 25-square entry point");

        var longGoal = new PathPreview.Cell(-26, -8);
        success("26 left and 8 up in clear synthetic geometry", compute(zone, longGoal, MEDIUM,
                ALTERNATING, false, INITIAL), longGoal, 150, ALTERNATING, true);
        for (int invalid : List.of(0, -1)) {
            failure("invalid initial search squares " + invalid,
                    compute(zone, goal, MEDIUM, CARDINAL, false, invalid), PathPreview.Status.INVALID_INPUT);
        }
    }

    private static void adaptAroundBarrier() {
        var goal = new PathPreview.Cell(0, 2);
        Zone zone = zone();
        var barrier = new Rectangle2D.Double(-650, 49, 2150, 2);
        zone.updateMaskTopology(new Area(barrier), false, Zone.TopologyType.MBL);
        var windows = new ArrayList<Integer>();
        var result = observe(zone, goal, MEDIUM, CARDINAL, false, INITIAL, windows);
        // The first legal gap is at x=-14, so a cardinal route must travel 14+2+14 cells.
        success("detour outside first window", result, goal, 150, CARDINAL, true);
        check(windows.equals(List.of(25, 30)), "detour expands in five-square steps, got " + windows);
        check(result.cells().stream().anyMatch(cell -> cell.x() == -14), "detour reaches left gap");
        assertClear(result, barrier);

        var exhaustedBudget = compute(zone, goal, MEDIUM, CARDINAL, false, INITIAL, () -> 0L,
                unused -> {}, TIMEOUT, 1);
        failure("unfinished search is not exhausted", exhaustedBudget, PathPreview.Status.WORK_LIMIT);

        var timeoutClock = new AtomicLong();
        windows.clear();
        var timedOut = compute(zone, goal, MEDIUM, CARDINAL, false, INITIAL,
                timeoutClock::get, window -> {
                    windows.add(window);
                    timeoutClock.addAndGet(600_000L);
                }, 1, WORK);
        failure("deadline is cumulative across attempts", timedOut, PathPreview.Status.TIMEOUT);
        check(windows.equals(List.of(25, 30)), "timeout occurred during extended search");

        windows.clear();
        try {
            var cancelled = compute(zone, goal, MEDIUM, CARDINAL, false, INITIAL, () -> 0L,
                    window -> {
                        windows.add(window);
                        if (window == 30) Thread.currentThread().interrupt();
                    }, TIMEOUT, WORK);
            failure("cancellation during retry", cancelled, PathPreview.Status.CANCELLED);
            check(windows.equals(List.of(25, 30)), "cancellation occurred during extended search");
            check(Thread.currentThread().isInterrupted(), "retry cancellation preserves interruption");
        } finally {
            Thread.interrupted();
        }
    }

    private static void adaptAfterExpensiveRoute() {
        Zone zone = zone();
        var goal = new PathPreview.Cell(0, 2);
        var barrier = new Rectangle2D.Double(-500, 49, 1200, 2);
        zone.updateMaskTopology(new Area(barrier), false, Zone.TopologyType.MBL);
        terrain(zone, -11, 1, TerrainModifierOperation.ADD, 200);
        // The 24-step detour through (-11,1) costs 320. The route via (-12,1)
        // is unobstructed, costs only 130 and is outside the initial 25-step window.
        var windows = new ArrayList<Integer>();
        var result = observe(zone, goal, MEDIUM, CARDINAL, false, INITIAL, windows);
        success("cheap detour outside first successful window", result, goal, 130, CARDINAL, true);
        check(windows.equals(List.of(25, 30)), "expensive local success requires a retry, got " + windows);
        check(!result.cells().contains(new PathPreview.Cell(-11, 1)), "route avoids expensive terrain");
        assertClear(result, barrier);

        // The additional mask is disjoint from the original barrier and beyond all
        // 25-step routes. Widening must select it before searching the cheaper detour.
        var newlyRelevant = new Rectangle2D.Double(-580, 70, 10, 10);
        zone.updateMaskTopology(new Area(newlyRelevant), false, Zone.TopologyType.MBL);
        windows.clear();
        result = observe(zone, goal, MEDIUM, CARDINAL, false, INITIAL, windows);
        success("newly relevant mask blocks the cheaper detour", result, goal, 140, CARDINAL, true);
        check(windows.equals(List.of(25, 30)), "new mask is reached on the next window, got " + windows);
        check(result.cells().stream().anyMatch(cell -> cell.x() == -13), "next cheaper gap is used");
        assertClear(result, barrier);
        assertClear(result, newlyRelevant);
    }

    private static void discountedCostsAndBudgets() {
        var goal = new PathPreview.Cell(3, 0);
        for (var operation : List.of(TerrainModifierOperation.FREE, TerrainModifierOperation.MULTIPLY)) {
            Zone zone = zone();
            terrain(zone, 2, 0, operation, 0.2);
            var windows = new ArrayList<Integer>();
            var result = observe(zone, goal, MEDIUM, CARDINAL, false, 3, windows);
            double cost = operation == TerrainModifierOperation.FREE ? 10 : 11;
            success("discounted native terrain " + operation, result, goal, cost, CARDINAL, false);
            check(windows.size() > 1 && windows.getFirst() == 3,
                    "discounted movement needs a larger comparison window, got " + windows);
            for (int i = 1; i < windows.size(); i++) {
                check(windows.get(i) - windows.get(i - 1) == 5, "discounted search retries in five-square steps");
            }
        }

        // Each successful local search for this adjacent discounted goal requires only the
        // start and goal expansions. Three nodes suffice for either attempt separately,
        // but cannot complete two attempts of the same query.
        Zone zone = zone();
        var adjacent = new PathPreview.Cell(1, 0);
        terrain(zone, 1, 0, TerrainModifierOperation.MULTIPLY, 0.2);
        var windows = new ArrayList<Integer>();
        var result = compute(zone, adjacent, MEDIUM, CARDINAL, false, 1,
                () -> 0L, windows::add, TIMEOUT, 3);
        failure("expanded-node budget is cumulative", result, PathPreview.Status.WORK_LIMIT);
        check(windows.equals(List.of(1, 6)), "budget was spent during the retry, got " + windows);
    }

    private static void denseGeometry() {
        Zone distantMapContours = zone();
        var distantArea = new Area();
        for (int i = 0; i < 103; i++) {
            distantArea.add(area(600 + i * 4, 500, 2, 2));
        }
        distantMapContours.updateMaskTopology(distantArea, false, Zone.TopologyType.MBL);
        var sixEast = new PathPreview.Cell(6, 0);
        success("515 distant map mask segments", compute(distantMapContours, sixEast, MEDIUM,
                CARDINAL, false, INITIAL), sixEast, 30, CARDINAL, true);

        Zone zone = zone();
        // Each object has two 5-segment masks. With both mask policies active
        // the fixture contributes 830 segments, far exceeding a global 512 cap.
        for (int i = 0; i < 82; i++) {
            var object = token(zone, 90 + i % 10 * 2, 70 + i / 10 * 2);
            object.setLayer(Zone.Layer.OBJECT);
            for (var type : List.of(Zone.TopologyType.MBL, Zone.TopologyType.WALL_VBL)) {
                object.setMaskTopology(type, area(15, 15, 20, 20));
            }
        }

        // The token's anchor is distant, but its local masks transform into two nearby cells.
        // Focusing by object origin would omit both movement blockers.
        var transformed = token(zone, 100, 100);
        transformed.setLayer(Zone.Layer.OBJECT);
        transformed.setMaskTopology(Zone.TopologyType.MBL, area(-4985, -5035, 20, 20));
        transformed.setMaskTopology(Zone.TopologyType.WALL_VBL, area(-4935, -4985, 20, 20));
        check(transformed.getTransformedMaskTopology(zone, Zone.TopologyType.MBL).contains(25, -25),
                "transformed MBL encloses north center");
        check(transformed.getTransformedMaskTopology(zone, Zone.TopologyType.WALL_VBL).contains(75, 25),
                "transformed VBL encloses east center");
        var barrier = new Rectangle2D.Double(-40, 99, 240, 2);
        zone.updateMaskTopology(new Area(barrier), false, Zone.TopologyType.MBL);
        zone.getWalls().string(new Point2D.Double(-40, 100),
                builder -> builder.push(new Point2D.Double(200, 100), new Wall.Data()));
        zone.getWalls().string(new Point2D.Double(5000, 3500),
                builder -> builder.push(new Point2D.Double(5200, 3500), new Wall.Data()));

        var east = new PathPreview.Cell(1, 0);
        var north = new PathPreview.Cell(0, -1);
        for (boolean vblBlocks : List.of(false, true, false)) {
            failure("dense transformed movement mask", compute(zone, north, MEDIUM,
                    ALTERNATING, vblBlocks, INITIAL), PathPreview.Status.EXHAUSTED);
            var eastRoute = compute(zone, east, MEDIUM, ALTERNATING, vblBlocks, INITIAL);
            if (vblBlocks) failure("dense transformed vision mask", eastRoute, PathPreview.Status.EXHAUSTED);
            else success("vision mask off", eastRoute, east, 5, ALTERNATING, true);
        }
        var south = new PathPreview.Cell(0, 4);
        var around = compute(zone, south, MEDIUM, ALTERNATING, true, INITIAL);
        success("dense mask and wall detour", around, south, 30, ALTERNATING, true);
        assertClear(around, barrier);
        var longGoal = new PathPreview.Cell(-26, -8);
        success("long route through dense world geometry", compute(zone, longGoal, MEDIUM,
                ALTERNATING, true, INITIAL), longGoal, 150, ALTERNATING, true);
    }

    private static void footprintAndBoundary() {
        Zone zone = zone();
        var goal = new PathPreview.Cell(1, 0);
        // This blocker only touches the large footprint at its far edge. It is well
        // outside the one-square anchor-only window and must be selected nonetheless.
        zone.updateMaskTopology(area(275, 25, 20, 50), false, Zone.TopologyType.MBL);
        success("anchor-only route clear", compute(zone, goal, MEDIUM, CARDINAL, false, 1),
                goal, 5, CARDINAL, true);
        var wide = new TokenFootprint("Synthetic wide rectangle",
                new Point(4, 0), new Point(0, 1), new Point(4, 1));
        failure("far footprint edge touching mask", compute(zone, goal, wide, CARDINAL, false, 1),
                PathPreview.Status.EXHAUSTED);

        Zone hollow = zone();
        Area ring = area(-45, -45, 190, 140);
        ring.subtract(area(-10, -10, 100, 70));
        hollow.updateMaskTopology(ring, false, Zone.TopologyType.MBL);
        success("focused hollow mask retains open hole", compute(hollow, goal, MEDIUM,
                CARDINAL, false, 1), goal, 5, CARDINAL, true);
        failure("focused hollow mask cannot be crossed", compute(hollow, new PathPreview.Cell(3, 0),
                MEDIUM, CARDINAL, false, 3), PathPreview.Status.EXHAUSTED);

        // Ordinary precision loss must still fail when the contour is selected by
        // contact, even if the collapsed area is along the edge of a small window.
        Zone thin = zone();
        thin.updateMaskTopology(new Area(new Rectangle2D.Double(74.999999, 15, 0.000001, 20)),
                false, Zone.TopologyType.MBL);
        failure("selected precision collapse", compute(thin, goal, MEDIUM, CARDINAL, false, 1),
                PathPreview.Status.GEOMETRY_ERROR);

        Zone farSweep = zone();
        var distantRayBarrier = new Rectangle2D.Double(49, 220, 2, 10);
        farSweep.updateMaskTopology(new Area(distantRayBarrier), false, Zone.TopologyType.MBL);
        var tall = new TokenFootprint("Synthetic tall footprint", new Point(0, 4));
        var detour = compute(farSweep, goal, tall, CARDINAL, false, 1);
        success("far occupied-cell ray blocked between clear endpoints", detour, goal, 15, CARDINAL, true);
        for (int i = 1; i < detour.cells().size(); i++) {
            var from = detour.cells().get(i - 1);
            var to = detour.cells().get(i);
            var farRay = new Line2D.Double(from.x() * 50 + 25, (from.y() + 4) * 50 + 25,
                    to.x() * 50 + 25, (to.y() + 4) * 50 + 25);
            check(!distantRayBarrier.intersectsLine(farRay), "detour clears far occupied-cell ray");
        }
    }

    private static void translatedFootprints() {
        Zone zone = zone();
        zone.updateMaskTopology(area(270, 20, 10, 10), false, Zone.TopologyType.MBL);
        var translated = new TokenFootprint("Synthetic varying footprint", new Point(1, 0));
        translated.addOffsetTranslator((center, occupied) -> {
            if ((center.x & 1) != 0) occupied.x += 3;
        });
        check(translated.getOccupiedCells(new CellPoint(0, 0)).contains(new CellPoint(1, 0)),
                "fixture has ordinary offset at the source");
        check(translated.getOccupiedCells(new CellPoint(1, 0)).contains(new CellPoint(5, 0)),
                "fixture projects footprint into mask at odd anchor");
        failure("unsupported translated footprint at goal", compute(zone, new PathPreview.Cell(1, 0),
                translated, CARDINAL, false, 1), PathPreview.Status.INVALID_INPUT);
        failure("unsupported translated footprint at intermediate anchor", compute(zone, new PathPreview.Cell(2, 0),
                translated, CARDINAL, false, 2), PathPreview.Status.INVALID_INPUT);

        Zone maskZone = zone();
        // Grid.getFootprints lazily loads a fresh list into this Grid instance.
        // Alter only a footprint instance loaded by the fixture's own grid.
        var footprints = maskZone.getGrid().getFootprints();
        var otherFootprints = new SquareGrid().getFootprints();
        check(footprints != otherFootprints, "fixture owns its footprint table");
        var maskFootprint = footprints.stream().filter(footprint -> footprint.getOccupiedCells(new CellPoint(0, 0))
                .contains(new CellPoint(1, 0))).findFirst().orElseThrow();
        check(otherFootprints.stream().noneMatch(footprint -> footprint == maskFootprint),
                "fixture owns its selected footprint instance");
        maskFootprint.addOffsetTranslator((center, occupied) -> {
            if ((center.x & 1) != 0) occupied.x += 3;
        });
        var maskOnly = token(maskZone, 1, 0);
        maskOnly.setFootprint(maskZone.getGrid(), maskFootprint);
        maskOnly.setMaskTopology(Zone.TopologyType.MBL, area(10, 10, 10, 10));
        check(maskOnly.getFootprint(maskZone.getGrid()) == maskFootprint
                && maskOnly.getOccupiedCells(maskZone.getGrid()).contains(new CellPoint(5, 0)),
                "mask-only token has translated footprint at actual anchor");
        check(maskOnly.getTerrainModifierOperation() == TerrainModifierOperation.NONE,
                "mask-only token contributes no terrain");
        failure("unsupported translated footprint on mask-only token", compute(maskZone, new PathPreview.Cell(0, 1),
                MEDIUM, CARDINAL, false, 1), PathPreview.Status.INVALID_INPUT);
    }

    private static void maskSelectionClosure() {
        Zone zone = zone();
        var seed = area(60, 20, 20, 10);
        Area mapArea = new Area(seed);
        mapArea.add(area(1000, 1000, 10, 10));
        zone.updateMaskTopology(mapArea, false, Zone.TopologyType.MBL);
        var first = token(zone, 1, 0);
        first.setMaskTopology(Zone.TopologyType.MBL, area(30, 20, 20, 10));
        var second = token(zone, 2, 0);
        second.setMaskTopology(Zone.TopologyType.MBL, area(0, 20, 20, 10));
        var firstArea = first.getTransformedMaskTopology(zone, Zone.TopologyType.MBL);
        var secondArea = second.getTransformedMaskTopology(zone, Zone.TopologyType.MBL);
        check(firstArea.getBounds2D().equals(new Rectangle2D.Double(80, 20, 20, 10)), "first chain contact");
        check(secondArea.getBounds2D().equals(new Rectangle2D.Double(100, 20, 20, 10)), "second chain contact");
        Area expected = new Area(seed);
        expected.add(firstArea);
        expected.add(secondArea);
        var budget = new PathPreview.Budget(TIMEOUT, WORK, () -> 0L);
        var selected = PreviewMasks.validate(zone, null, false, budget).select(new CellPoint(0, 0),
                new CellPoint(1, 0), CARDINAL, 1, MEDIUM, budget).get(Zone.TopologyType.MBL);
        check(selected.equals(expected), "selection retains touching transitive masks and excludes distant contour");
    }

    private static void cumulativePreparedMaskPoints() {
        var allTriangles = new Area();
        for (int i = 0; i < 128; i++) {
            var path = new Path2D.Double();
            path.moveTo(4 * i, 0);
            path.lineTo(4 * i + 2, 0);
            path.lineTo(4 * i, 2);
            path.closePath();
            allTriangles.add(new Area(path));
        }
        var polygons = MaskTopology.createFromLegacy(Zone.TopologyType.MBL, allTriangles);
        int points = polygons.stream().mapToInt(mask -> mask.getPolygon().getNumPoints()).sum();
        check(polygons.size() == 128 && points == 512, "prepared point-budget fixture shape");
        var source = Map.of(Zone.TopologyType.MBL, allTriangles);
        var budget = new PathPreview.Budget(TIMEOUT, WORK, () -> 0L);
        for (int i = 0; i < 4; i++) {
            budget.checkPreparedMasks(polygons, source);
        }
        try {
            budget.checkPreparedMasks(polygons, source);
            throw new AssertionError("prepared masks above 2048 cumulative points must fail");
        } catch (PathPreview.Abort abort) {
            check(abort.status == PathPreview.Status.WORK_LIMIT, "prepared point ceiling reports WORK_LIMIT");
        }
    }

    private static void malformedTokenMasks() {
        var goal = new PathPreview.Cell(1, 0);
        for (var type : List.of(Zone.TopologyType.MBL, Zone.TopologyType.WALL_VBL)) {
            Zone zone = zone();
            var distant = token(zone, 1000, 1000);
            // This narrow local ring is representable before translation; at the
            // token's world position, both x coordinates round to the same double.
            var original = area(10, 10, 20, 20);
            original.add(new Area(new Rectangle2D.Double(1, 1, 0.000000000001, 2)));
            distant.setMaskTopology(type, original);
            check(ringCount(original) == 2, "raw mask has two contours");
            var transformed = distant.getTransformedMaskTopology(zone, type);
            check(!transformed.isEmpty() && ringCount(transformed) == 1, "native transform loses one contour");
            failure("partially collapsed native transform " + type,
                    compute(zone, goal, MEDIUM, CARDINAL, false, 1), PathPreview.Status.GEOMETRY_ERROR);
        }

        Zone zone = zone();
        var distant = token(zone, 100, 100);
        var oversized = new Area();
        for (int i = 0; i < 103; i++) {
            oversized.add(area(i * 4, 0, 2, 2));
        }
        distant.setMaskTopology(Zone.TopologyType.MBL, oversized);
        failure("individual distant token mask exceeds transform work limit",
                compute(zone, goal, MEDIUM, CARDINAL, false, 1), PathPreview.Status.WORK_LIMIT);
    }

    private static int ringCount(Area area) {
        int count = 0;
        var coordinates = new double[6];
        for (var iterator = area.getPathIterator(null); !iterator.isDone(); iterator.next()) {
            if (iterator.currentSegment(coordinates) == PathIterator.SEG_MOVETO) count++;
        }
        return count;
    }

    private static void nativeWindowComparison() {
        Zone zone = zone();
        zone.updateMaskTopology(area(-40, 99, 240, 2), false, Zone.TopologyType.MBL);
        zone.updateMaskTopology(area(65, 15, 20, 20), false, Zone.TopologyType.MBL);
        // A token contour overlaps and extends the thin map barrier at its right end.
        var object = token(zone, 3, 1);
        object.setMaskTopology(Zone.TopologyType.MBL, area(30, 49, 70, 2));
        check(object.getTransformedMaskTopology(zone, Zone.TopologyType.MBL).contains(190, 100),
                "comparison fixture shares mask geometry at the overlap");
        var clear = new PathPreview.Cell(0, -2);
        var obstructed = new PathPreview.Cell(1, 0);
        var detour = new PathPreview.Cell(0, 4);
        var diagonal = new PathPreview.Cell(1, -1);
        int pairs = 0;
        for (var metric : List.of(ALTERNATING, WalkerMetric.ONE_ONE_ONE, WalkerMetric.MANHATTAN, CARDINAL)) {
            for (var goal : List.of(clear, obstructed, detour, diagonal)) {
                var adaptive = compute(zone, goal, MEDIUM, metric, false, 1);
                var broad = compute(zone, goal, MEDIUM, metric, false, 128);
                String name = metric + " native window comparison for " + goal;
                check(adaptive.status() == broad.status() && adaptive.distance().equals(broad.distance()),
                        name + " adaptive and broad outcomes disagree");
                if (goal.equals(obstructed)) {
                    failure(name, adaptive, PathPreview.Status.EXHAUSTED);
                    failure(name, broad, PathPreview.Status.EXHAUSTED);
                } else {
                    int cost = 10;
                    if (goal.equals(detour)) {
                        cost = switch (metric) {
                            case ONE_ONE_ONE -> 20;
                            case ONE_TWO_ONE -> 30;
                            case MANHATTAN, NO_DIAGONALS -> 40;
                        };
                    } else if (goal.equals(diagonal) && (metric == ALTERNATING || metric == WalkerMetric.ONE_ONE_ONE)) {
                        cost = 5;
                    }
                    success(name + " adaptive", adaptive, goal, cost, metric, true);
                    success(name + " broad", broad, goal, cost, metric, true);
                }
                pairs++;
            }
        }
        System.out.printf("Adaptive/broad native window comparison passed: %d route pairs%n", pairs);
    }

    private static Zone zone() {
        Zone zone = new Zone();
        zone.setGrid(new SquareGrid());
        zone.getGrid().setSize(50);
        zone.getGrid().setOffset(0, 0);
        zone.setUnitsPerCell(5);
        return zone;
    }

    private static Area area(int x, int y, int width, int height) {
        return new Area(new Rectangle2D.Double(x, y, width, height));
    }

    private static Token token(Zone zone, int x, int y) {
        Token token = PathPreviewTests.syntheticToken();
        token.setX(x * 50);
        token.setY(y * 50);
        token.setFootprint(zone.getGrid(), zone.getGrid().getDefaultFootprint());
        zone.putToken(token);
        return token;
    }

    private static void terrain(Zone zone, int x, int y, TerrainModifierOperation operation, double value) {
        Token token = token(zone, x, y);
        token.setTerrainModifierOperation(operation);
        token.setTerrainModifier(value);
    }

    private static PathPreview.Result compute(Zone zone, PathPreview.Cell goal, TokenFootprint footprint,
            WalkerMetric metric, boolean vblBlocks, int initialSquares) {
        return PathPreview.compute(zone, new CellPoint(0, 0), new CellPoint(goal.x(), goal.y()),
                footprint, null, Set.of(), metric, vblBlocks, TIMEOUT, WORK, initialSquares);
    }

    private static PathPreview.Result observe(Zone zone, PathPreview.Cell goal, TokenFootprint footprint,
            WalkerMetric metric, boolean vblBlocks, int initialSquares, List<Integer> windows) {
        return compute(zone, goal, footprint, metric, vblBlocks, initialSquares, () -> 0L, windows::add, TIMEOUT, WORK);
    }

    private static PathPreview.Result compute(Zone zone, PathPreview.Cell goal, TokenFootprint footprint,
            WalkerMetric metric, boolean vblBlocks, int initialSquares, LongSupplier clock,
            IntConsumer attemptStarted, long timeout, int work) {
        return PathPreview.compute(zone, new CellPoint(0, 0), new CellPoint(goal.x(), goal.y()),
                footprint, null, Set.of(), metric, vblBlocks, timeout, work, initialSquares, clock, attemptStarted);
    }

    private static void success(String name, PathPreview.Result result, PathPreview.Cell goal,
            double cost, WalkerMetric metric, boolean verifyBaseCost) {
        check(result.status() == PathPreview.Status.SUCCESS, name + " expected success, got " + result);
        check(result.distance().isPresent() && Math.abs(result.distance().getAsDouble() - cost) < 1e-9,
                name + " expected cost " + cost + ", got " + result.distance());
        check(!result.cells().isEmpty() && result.cells().getFirst().equals(ORIGIN)
                && result.cells().getLast().equals(goal), name + " route endpoints");
        int straights = 0;
        int diagonals = 0;
        for (int i = 1; i < result.cells().size(); i++) {
            var previous = result.cells().get(i - 1);
            var current = result.cells().get(i);
            int dx = Math.abs(current.x() - previous.x());
            int dy = Math.abs(current.y() - previous.y());
            check(dx <= 1 && dy <= 1 && dx + dy > 0, name + " continuous route");
            if (dx + dy == 2) diagonals++;
            else straights++;
        }
        if (metric == CARDINAL) check(diagonals == 0, name + " cardinal-only route");
        if (verifyBaseCost) {
            int diagonalCost = switch (metric) {
                case ONE_ONE_ONE -> diagonals;
                case ONE_TWO_ONE -> diagonals + diagonals / 2;
                case MANHATTAN -> diagonals * 2;
                case NO_DIAGONALS -> 0;
            };
            check((straights + diagonalCost) * 5 == cost, name + " independent base cost");
        }
    }

    private static void assertClear(PathPreview.Result result, Rectangle2D barrier) {
        for (int i = 1; i < result.cells().size(); i++) {
            var from = result.cells().get(i - 1);
            var to = result.cells().get(i);
            var step = new Line2D.Double(from.x() * 50 + 25, from.y() * 50 + 25,
                    to.x() * 50 + 25, to.y() * 50 + 25);
            check(!barrier.intersectsLine(step), "detour step crosses the barrier");
        }
    }

    private static void failure(String name, PathPreview.Result result, PathPreview.Status status) {
        check(result.status() == status, name + " expected " + status + ", got " + result.status());
        check(result.cells().isEmpty() && result.distance().isEmpty(), name + " has no fallback route or distance");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
