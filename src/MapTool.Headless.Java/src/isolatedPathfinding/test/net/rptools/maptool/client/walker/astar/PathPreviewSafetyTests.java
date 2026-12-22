// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.client.walker.astar;

import java.awt.EventQueue;
import java.awt.Point;
import java.awt.geom.Area;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import net.rptools.maptool.client.walker.WalkerMetric;
import net.rptools.maptool.model.CellPoint;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Grid;
import net.rptools.maptool.model.GridlessGrid;
import net.rptools.maptool.model.HexGridHorizontal;
import net.rptools.maptool.model.HexGridVertical;
import net.rptools.maptool.model.IsometricGrid;
import net.rptools.maptool.model.Label;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.TokenFootprint;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.topology.Wall;

final class PathPreviewSafetyTests {
    private static final long TIMEOUT_MILLIS = 5000;
    private static final int WORK_LIMIT = 20000;

    static void run() throws Exception {
        var zone = zone(new SquareGrid());
        var label = new Label("Existing annotation", 42, 75);
        zone.putLabel(label);
        var terrain = PathPreviewTests.syntheticToken();
        terrain.setName("Unrelated terrain");
        terrain.setLayer(Zone.Layer.TOKEN);
        terrain.setX(500);
        terrain.setY(500);
        terrain.setWidth(50);
        terrain.setHeight(50);
        terrain.setSnapToGrid(true);
        terrain.setSnapToScale(true);
        terrain.setTerrainModifierOperation(Token.TerrainModifierOperation.ADD);
        terrain.setTerrainModifier(2);
        terrain.setFootprint(zone.getGrid(), zone.getGrid().getDefaultFootprint());
        zone.putToken(terrain);
        var footprint = new TokenFootprint("Synthetic single cell", new Point(0, 0));
        var baselineFootprint = footprint.toDto();
        var baseline = zone.toDto();

        // The native failure path can return endpoints (including a mutated goal) and zero cost.
        // Neither is an acceptable result for a bounded read-only preview.
        var start = new CellPoint(0, 0, 12, 13);
        var goal = new CellPoint(6, 0, 17, 19);
        start.setAStarCanceled(true);
        var ignored = EnumSet.of(Token.TerrainModifierOperation.ADD);
        var result = compute(zone, start, goal, footprint, ignored, TIMEOUT_MILLIS, WORK_LIMIT);
        check(result.status() == PathPreview.Status.SUCCESS, "initial route succeeds");
        check(!result.cells().isEmpty() && result.distance().isPresent(), "initial route data present");
        check(result.distance().getAsDouble() == 30.0, "single-leg cost excludes caller's previous distance");
        var expectedCells = List.copyOf(result.cells());

        failure(compute(zone, start, goal, footprint, ignored, TIMEOUT_MILLIS, 1),
                PathPreview.Status.WORK_LIMIT, "one expansion cannot reach a distant target");
        failure(compute(zone, start, goal, footprint, ignored, 0, WORK_LIMIT),
                PathPreview.Status.INVALID_INPUT, "zero timeout");
        failure(compute(zone, start, goal, footprint, ignored, TIMEOUT_MILLIS, 0),
                PathPreview.Status.INVALID_INPUT, "zero expansion budget");
        failure(compute(zone, start, goal, footprint, ignored, Long.MAX_VALUE, WORK_LIMIT),
                PathPreview.Status.INVALID_INPUT, "timeout overflow");
        failure(compute(zone, start, goal, footprint, ignored, TIMEOUT_MILLIS, Integer.MAX_VALUE),
                PathPreview.Status.INVALID_INPUT, "unbounded expansion budget");

        // Advance an injected monotonic clock beyond its deadline without sleeping.
        var clock = new AtomicLong();
        failure(PathPreview.compute(zone, start, goal, footprint, null, ignored,
                        WalkerMetric.MANHATTAN, false, 1, WORK_LIMIT,
                        () -> clock.getAndAdd(2_000_000L)),
                PathPreview.Status.TIMEOUT, "deadline expiry");

        // Interrupt specifically during an A* expansion, without a scheduling race or a check count.
        try {
            failure(PathPreview.compute(zone, start, goal, footprint, null, ignored,
                            WalkerMetric.MANHATTAN, false, TIMEOUT_MILLIS, WORK_LIMIT,
                            () -> {
                                if (StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                                        frame.getClassName().equals(PathPreview.Budget.class.getName())
                                                && frame.getMethodName().equals("expand")))) {
                                    Thread.currentThread().interrupt();
                                }
                                return 0L;
                            }),
                    PathPreview.Status.CANCELLED, "interruption during query");
            check(Thread.currentThread().isInterrupted(), "in-flight cancellation preserves interrupt flag");
        } finally {
            Thread.interrupted();
        }

        Thread.currentThread().interrupt();
        try {
            failure(compute(zone, start, goal, footprint, ignored, TIMEOUT_MILLIS, WORK_LIMIT),
                    PathPreview.Status.CANCELLED, "interrupted query");
            check(Thread.currentThread().isInterrupted(), "cancellation preserves interrupt flag");
            failure(compute(zone, start, start, footprint, ignored, TIMEOUT_MILLIS, WORK_LIMIT),
                    PathPreview.Status.CANCELLED, "interrupted same-cell query");
            check(Thread.currentThread().isInterrupted(), "same-cell cancellation preserves interrupt flag");
        } finally {
            Thread.interrupted();
        }

        failure(compute(zone, null, goal, footprint, ignored, TIMEOUT_MILLIS, WORK_LIMIT),
                PathPreview.Status.INVALID_INPUT, "missing start");
        failure(compute(zone, start, null, footprint, ignored, TIMEOUT_MILLIS, WORK_LIMIT),
                PathPreview.Status.INVALID_INPUT, "missing goal");
        failure(compute(zone, start, goal, null, ignored, TIMEOUT_MILLIS, WORK_LIMIT),
                PathPreview.Status.INVALID_INPUT, "missing footprint");
        failure(compute(zone, start, goal, footprint, null, TIMEOUT_MILLIS, WORK_LIMIT),
                PathPreview.Status.INVALID_INPUT, "missing terrain exclusions");
        failure(compute(null, start, goal, footprint, ignored, TIMEOUT_MILLIS, WORK_LIMIT),
                PathPreview.Status.INVALID_INPUT, "missing zone");
        failure(PathPreview.compute(zone, start, goal, footprint, null, ignored, null, false,
                        TIMEOUT_MILLIS, WORK_LIMIT),
                PathPreview.Status.INVALID_INPUT, "missing metric");
        failure(PathPreview.compute(zone, start, goal, footprint, new GUID(), ignored,
                        WalkerMetric.MANHATTAN, false, TIMEOUT_MILLIS, WORK_LIMIT),
                PathPreview.Status.INVALID_INPUT, "unknown moving token");
        failure(compute(zone, start, new CellPoint(Integer.MAX_VALUE, Integer.MIN_VALUE), footprint,
                        ignored, TIMEOUT_MILLIS, WORK_LIMIT),
                PathPreview.Status.INVALID_INPUT, "coordinate overflow");
        failure(compute(zone(new GridlessGrid()), start, goal, footprint, ignored, TIMEOUT_MILLIS, WORK_LIMIT),
                PathPreview.Status.INVALID_INPUT, "gridless map");
        failure(compute(zone(new IsometricGrid()), start, goal, footprint, ignored, TIMEOUT_MILLIS, WORK_LIMIT),
                PathPreview.Status.INVALID_INPUT, "unsupported isometric map");
        failure(compute(zone(new HexGridHorizontal()), start, goal, footprint, ignored, TIMEOUT_MILLIS, WORK_LIMIT),
                PathPreview.Status.INVALID_INPUT, "unsupported horizontal hex map");
        failure(compute(zone(new HexGridVertical()), start, goal, footprint, ignored, TIMEOUT_MILLIS, WORK_LIMIT),
                PathPreview.Status.INVALID_INPUT, "unsupported vertical hex map");
        var invalidOffset = new TokenFootprint("Invalid footprint offset", new Point(Integer.MAX_VALUE, 0));
        failure(compute(zone, start, goal, invalidOffset, ignored, TIMEOUT_MILLIS, WORK_LIMIT),
                PathPreview.Status.INVALID_INPUT, "footprint coordinate overflow");
        var manyCells = new Point[65];
        for (int i = 0; i < manyCells.length; i++) {
            manyCells[i] = new Point(i % 10, i / 10);
        }
        var oversized = new TokenFootprint("Oversized footprint", manyCells);
        failure(compute(zone, start, goal, oversized, ignored, TIMEOUT_MILLIS, WORK_LIMIT),
                PathPreview.Status.WORK_LIMIT, "footprint cell budget");
        var invalidScale = zone(new SquareGrid());
        invalidScale.setUnitsPerCell(0);
        failure(compute(invalidScale, start, goal, footprint, ignored, TIMEOUT_MILLIS, WORK_LIMIT),
                PathPreview.Status.INVALID_INPUT, "zero map units per cell");
        geometryBounds(start, goal, footprint, ignored);

        check(start.x == 0 && start.y == 0 && start.distanceTraveled == 12
                && start.distanceTraveledWithoutTerrain == 13 && start.isAStarCanceled(),
                "caller start preserved");
        check(goal.x == 6 && goal.y == 0 && goal.distanceTraveled == 17
                && goal.distanceTraveledWithoutTerrain == 19 && !goal.isAStarCanceled(),
                "caller goal preserved");
        check(ignored.equals(Set.of(Token.TerrainModifierOperation.ADD)), "terrain exclusions preserved");
        check(footprint.toDto().equals(baselineFootprint), "caller footprint preserved");

        // Mutating the original point must never modify an already returned route.
        goal.x = 8;
        check(result.cells().equals(expectedCells) && result.cells().getLast().x() == 6,
                "returned route is detached from input cells");
        try {
            result.cells().clear();
            throw new AssertionError("returned route list must be immutable");
        } catch (UnsupportedOperationException expected) {
            // Immutable result contract.
        }
        goal.x = 6;
        var repeated = compute(zone, start, goal, footprint, ignored, TIMEOUT_MILLIS, WORK_LIMIT);
        check(result.equals(repeated), "failures do not alter a later independent preview");

        // Drain any queued desktop debug-label work before checking serialized model state.
        if (!EventQueue.isDispatchThread()) {
            EventQueue.invokeAndWait(() -> {});
        }
        check(zone.toDto().equals(baseline), "zone and existing labels preserved after success and failures");
        System.out.println("PathPreviewSafetyTests passed (bounds, cancellation, invalid inputs and isolation)");
    }

    private static void geometryBounds(CellPoint start, CellPoint goal, TokenFootprint footprint,
            Set<Token.TerrainModifierOperation> ignored) {
        var thin = zone(new SquareGrid());
        var narrowMask = new Area(new Rectangle2D.Double(24.999999, 15, 0.000001, 20));
        check(!narrowMask.isEmpty(), "thin native mask retains its area before precision reduction");
        thin.updateMaskTopology(narrowMask, false, Zone.TopologyType.MBL);
        failure(compute(thin, start, goal, footprint, ignored, TIMEOUT_MILLIS, WORK_LIMIT),
                PathPreview.Status.GEOMETRY_ERROR, "precision reduction loses thin movement mask");
        var control = zone(new SquareGrid());
        control.updateMaskTopology(new Area(new Rectangle2D.Double(324.5, 15, 1, 20)),
                false, Zone.TopologyType.MBL);
        failure(compute(control, start, goal, footprint, ignored, TIMEOUT_MILLIS, WORK_LIMIT),
                PathPreview.Status.EXHAUSTED, "ordinary narrow movement mask blocks goal");

        var maskZone = zone(new SquareGrid());
        var mask = new Area();
        // Each separate rectangle contributes five path segments, including its closing segment.
        // Keep all rectangles near the start-goal corridor: the prepared-geometry limit
        // must still apply to relevant geometry after distant masks can be omitted.
        for (int i = 0; i < 102; i++) {
            mask.add(new Area(new Rectangle2D.Double(10 + i * 2, 60, 1, 2)));
        }
        maskZone.updateMaskTopology(mask, false, Zone.TopologyType.MBL);
        check(compute(maskZone, start, goal, footprint, ignored, TIMEOUT_MILLIS, WORK_LIMIT).status()
                == PathPreview.Status.SUCCESS, "510 mask segments stay within budget");
        maskZone.updateMaskTopology(new Area(new Rectangle2D.Double(10 + 102 * 2, 60, 1, 2)),
                false, Zone.TopologyType.MBL);
        failure(compute(maskZone, start, goal, footprint, ignored, TIMEOUT_MILLIS, WORK_LIMIT),
                PathPreview.Status.WORK_LIMIT, "515 mask segments exceed budget");

        var wallZone = zone(new SquareGrid());
        // A connected zigzag avoids collinear merging and bounds the number of unique vertices.
        wallZone.getWalls().string(new Point2D.Double(600, 500), builder -> {
            for (int i = 1; i <= 128; i++) {
                builder.push(new Point2D.Double(600 + i * 4, 500 + 2 * (i % 2)), new Wall.Data());
            }
        });
        check(compute(wallZone, start, goal, footprint, ignored, TIMEOUT_MILLIS, WORK_LIMIT).status()
                == PathPreview.Status.SUCCESS, "128 walls stay within budget");
        wallZone.getWalls().string(new Point2D.Double(600 + 128 * 4, 500),
                builder -> builder.push(new Point2D.Double(600 + 129 * 4, 502), new Wall.Data()));
        failure(compute(wallZone, start, goal, footprint, ignored, TIMEOUT_MILLIS, WORK_LIMIT),
                PathPreview.Status.WORK_LIMIT, "129 walls exceed budget");
    }

    private static Zone zone(Grid grid) {
        var zone = new Zone();
        zone.setName("Synthetic preview");
        zone.setBackgroundPaint(new DrawableColorPaint(0));
        zone.setGrid(grid);
        grid.setSize(50);
        grid.setOffset(0, 0);
        zone.setUnitsPerCell(5);
        return zone;
    }

    private static PathPreview.Result compute(Zone zone, CellPoint start, CellPoint goal,
            TokenFootprint footprint, Set<Token.TerrainModifierOperation> ignored,
            long timeoutMillis, int maxExpandedNodes) {
        return PathPreview.compute(zone, start, goal, footprint, null, ignored,
                WalkerMetric.MANHATTAN, false, timeoutMillis, maxExpandedNodes);
    }

    private static void failure(PathPreview.Result result, PathPreview.Status expected, String scenario) {
        check(result.status() == expected, scenario + ": expected " + expected + ", got " + result.status());
        check(result.cells().isEmpty(), scenario + ": no fallback cells");
        check(result.distance().isEmpty(), scenario + ": no fallback distance");
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
