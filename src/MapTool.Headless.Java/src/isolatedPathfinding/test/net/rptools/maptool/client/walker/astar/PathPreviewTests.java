// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.client.walker.astar;

import com.thoughtworks.xstream.XStream;
import java.awt.Point;
import java.awt.geom.Area;
import java.awt.geom.Line2D;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.rptools.maptool.client.walker.WalkerMetric;
import net.rptools.maptool.model.CellPoint;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Token.TerrainModifierOperation;
import net.rptools.maptool.model.TokenFootprint;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.topology.Wall;

/** Independent synthetic expectations for a single, restricted GM route leg. */
public final class PathPreviewTests {
    private static final WalkerMetric METRIC = WalkerMetric.ONE_TWO_ONE;
    private static final PathPreview.Cell ORIGIN = new PathPreview.Cell(0, 0);
    private static final TokenFootprint MEDIUM = new TokenFootprint("Synthetic one cell");
    private static final TokenFootprint LARGE = new TokenFootprint("Synthetic two by two",
            new Point(1, 0), new Point(0, 1), new Point(1, 1));
    private static int successfulRoutes;
    private static int unavailableRoutes;

    private PathPreviewTests() {}

    public static void main(String[] args) throws Exception {
        check(java.awt.GraphicsEnvironment.isHeadless(), "JVM is headless");
        check(args.length == 0, "this test accepts no arguments");
        verifyWalkerClassSources();
        // The synthetic zones belong exclusively to this ordinary Java thread.
        distanceAndMetric();
        blockedTargets();
        mixedTopologySweep();
        detours();
        maskWithHoleAndDisjointPart();
        terrain();
        tokenMasksAndFootprints();
        System.out.printf("Route cases passed: %d successful, %d unavailable%n", successfulRoutes, unavailableRoutes);
        PathPreviewSafetyTests.run();
        PathPreviewAdaptiveTests.run();
        ReachabilityTests.run();
        verifyWalkerClassSources();
        System.out.println("PASS isolated native pathfinding");
    }

    private static void verifyWalkerClassSources() throws Exception {
        Path jar = Path.of(System.getProperty("maptool.pathPreview.expectedJar")).toRealPath();
        Path previewClasses = classSource(PathPreview.class);
        check(!previewClasses.equals(jar), "preview uses separate compiled classes");
        check(classSource(PreviewAbstractAStarWalker.class).equals(previewClasses)
                && classSource(PreviewAStarSquareEuclideanWalker.class).equals(previewClasses)
                && classSource(PreviewMasks.class).equals(previewClasses),
                "all preview source classes come from the same build");
        for (Class<?> type : List.of(AbstractAStarWalker.class, AStarSquareEuclideanWalker.class,
                AbstractAStarHexEuclideanWalker.class, AStarCellPoint.class)) {
            check(classSource(type).equals(jar), "native class comes from pinned JAR: " + type.getName());
        }
        ClassLoader loader = PathPreview.class.getClassLoader();
        for (String name : List.of("AbstractAStarWalker$1", "AbstractAStarWalker$TerrainModifier",
                "AStarSquareEuclideanWalker$1")) {
            Class<?> type = Class.forName(PathPreview.class.getPackageName() + "." + name, false, loader);
            check(classSource(type).equals(jar), "native nested class comes from pinned JAR: " + name);
        }
        check(AbstractAStarHexEuclideanWalker.class.getSuperclass() == AbstractAStarWalker.class,
                "native hex walker retains its native superclass");
        check(PreviewAStarSquareEuclideanWalker.class.getSuperclass() == PreviewAbstractAStarWalker.class,
                "preview square walker uses the preview superclass");
    }

    private static Path classSource(Class<?> type) throws Exception {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath();
    }

    private static void distanceAndMetric() {
        Zone zone = zone();
        PathPreview.Cell shortGoal = new PathPreview.Cell(-1, -2);
        PathPreview.Cell longGoal = new PathPreview.Cell(-9, -2);
        // Screenshots supplied these costs at five units per cell, with 1-2-1 diagonals.
        route("short reference", zone, shortGoal, 10);
        route("long reference", zone, longGoal, 50);
        PathPreview.Result same = route("same cell", zone, ORIGIN, 0);
        check(same.cells().size() == 1, "a same-cell result contains exactly one point");

        var goal = new PathPreview.Cell(-2, -2);
        metricRoute("alternating diagonals", zone, ORIGIN, goal, METRIC, 15);
        metricRoute("single-cost diagonals", zone, ORIGIN, goal, WalkerMetric.ONE_ONE_ONE, 10);
        metricRoute("Manhattan", zone, ORIGIN, goal, WalkerMetric.MANHATTAN, 20);
        metricRoute("no diagonals", zone, ORIGIN, goal, WalkerMetric.NO_DIAGONALS, 20);

        zone.getGrid().setOffset(7, -9);
        zone.setHasFog(true); // A GM preview has an unrestricted view even on a fogged zone.
        metricRoute("negative cells with shifted grid and GM fog", zone,
                new PathPreview.Cell(-3, -4), new PathPreview.Cell(-4, -6), METRIC, 10);
    }

    private static void blockedTargets() {
        var goal = new PathPreview.Cell(0, -3);
        for (var type : Zone.TopologyType.values()) {
            Zone zone = zone();
            // The goal center (25,-125) is inside the mask, so no detour can reach it.
            mask(zone, type, 10, -140, 30, 30);
            for (boolean vblBlocks : List.of(false, true)) {
                String name = "blocked goal " + type.name() + ", VBL policy=" + vblBlocks;
                var result = preview(zone, ORIGIN, goal, MEDIUM, null, Set.of(), METRIC, vblBlocks);
                if (type == Zone.TopologyType.MBL || vblBlocks) {
                    exhausted(name, result);
                } else {
                    verifyRoute(name, result, ORIGIN, goal, 15, METRIC, true);
                }
            }
        }
    }

    private static void mixedTopologySweep() {
        Zone zone = zone();
        var north = new PathPreview.Cell(0, -1);
        var east = new PathPreview.Cell(1, 0);
        var south = new PathPreview.Cell(0, 1);
        mask(zone, Zone.TopologyType.MBL, 15, -35, 20, 20); // MBL only
        mask(zone, Zone.TopologyType.MBL, 65, 15, 20, 20); // MBL and coincident VBL
        mask(zone, Zone.TopologyType.WALL_VBL, 65, 15, 20, 20);
        mask(zone, Zone.TopologyType.HILL_VBL, 15, 65, 20, 20); // VBL only

        // Repeat on the same map after switching policy in each direction. The
        // unchanged open cells are a single step, including the four diagonals.
        for (boolean vblBlocks : List.of(false, true, false)) {
            Set<PathPreview.Cell> blocked = vblBlocks ? Set.of(north, east, south) : Set.of(north, east);
            for (int y = -1; y <= 1; y++) {
                for (int x = -1; x <= 1; x++) {
                    var goal = new PathPreview.Cell(x, y);
                    if (goal.equals(ORIGIN)) continue;
                    String name = "mixed topology " + goal + ", VBL policy=" + vblBlocks;
                    var result = preview(zone, ORIGIN, goal, MEDIUM, null, Set.of(), METRIC, vblBlocks);
                    if (blocked.contains(goal)) exhausted(name, result);
                    else verifyRoute(name, result, ORIGIN, goal, 5, METRIC, true);
                }
            }
        }
    }

    private static void detours() {
        var goal = new PathPreview.Cell(0, 4);
        var barrier = new Line2D.Double(-40, 100, 200, 100);
        route("clear detour control", zone(), goal, 20);

        Zone withWall = zone();
        withWall.getWalls().string(new Point2D.Double(-40, 100),
                builder -> builder.push(new Point2D.Double(200, 100), new Wall.Data()));
        var aroundWall = route("reference wall detour", withWall, goal, 30);
        verifyDetour(aroundWall, barrier);

        Zone withMask = zone();
        mask(withMask, Zone.TopologyType.MBL, -40, 99, 240, 2);
        var aroundMask = route("reference movement mask detour", withMask, goal, 30);
        verifyDetour(aroundMask, barrier);
        var rectangle = new Rectangle2D.Double(-40, 99, 240, 2);
        for (int i = 1; i < aroundMask.cells().size(); i++) {
            check(!rectangle.intersectsLine(ray(aroundMask.cells().get(i - 1), aroundMask.cells().get(i))),
                    "route step intersects movement mask");
        }

        Zone withDisabledWall = zone();
        var disabled = new Wall.Data(Wall.Direction.Both,
                Wall.MovementDirectionModifier.Disabled, Map.of());
        withDisabledWall.getWalls().string(new Point2D.Double(-40, 100),
                builder -> builder.push(new Point2D.Double(200, 100), disabled));
        route("wall with movement disabled", withDisabledWall, goal, 20);
    }

    private static void verifyDetour(PathPreview.Result result, Line2D barrier) {
        check(barrier.intersectsLine(ray(ORIGIN, result.cells().getLast())),
                "fixture barrier obstructs the straight route");
        check(result.cells().stream().anyMatch(cell -> cell.x() <= -2), "detour uses the left gap");
        for (int i = 1; i < result.cells().size(); i++) {
            check(!barrier.intersectsLine(ray(result.cells().get(i - 1), result.cells().get(i))),
                    "detour step crosses movement barrier");
        }
    }

    private static void maskWithHoleAndDisjointPart() {
        Zone zone = zone();
        Area mask = new Area(new Rectangle2D.Double(-45, -45, 190, 140));
        mask.subtract(new Area(new Rectangle2D.Double(-10, -10, 100, 70)));
        mask.add(new Area(new Rectangle2D.Double(-250, -250, 25, 25)));
        zone.updateMaskTopology(mask, false, Zone.TopologyType.MBL);

        // Both cells are inside the hole. The surrounding ring and separate
        // polygon must survive native conversion without closing the hole.
        route("multipart movement mask preserves hole", zone, new PathPreview.Cell(1, 0), 5);
        var goal = new PathPreview.Cell(3, 0);
        exhausted("movement mask ring prevents exit", preview(zone, ORIGIN, goal, MEDIUM,
                null, Set.of(), METRIC, false));
    }

    private static void terrain() {
        var goal = new PathPreview.Cell(1, 0);
        for (var operation : List.of(TerrainModifierOperation.ADD, TerrainModifierOperation.MULTIPLY,
                TerrainModifierOperation.FREE, TerrainModifierOperation.BLOCK)) {
            Zone zone = zone();
            // All possible routes enter this cell once, so the expected destination cost
            // does not depend on the pathfinder choosing a particular tied path.
            terrainToken(zone, goal, operation, 2);
            var result = preview(zone, ORIGIN, goal, MEDIUM, null, Set.of(), METRIC, false);
            switch (operation) {
                case ADD -> verifyRoute("terrain ADD", result, ORIGIN, goal, 7, METRIC, false);
                case MULTIPLY -> verifyRoute("terrain MULTIPLY", result, ORIGIN, goal, 10, METRIC, false);
                case FREE -> verifyRoute("terrain FREE", result, ORIGIN, goal, 0, METRIC, false);
                case BLOCK -> exhausted("terrain BLOCK", result);
                default -> throw new AssertionError(operation);
            }
            var ignored = preview(zone, ORIGIN, goal, MEDIUM, null, Set.of(operation), METRIC, false);
            verifyRoute("terrain exemption " + operation, ignored, ORIGIN, goal, 5, METRIC, true);
        }

        Zone stacked = zone();
        terrainToken(stacked, goal, TerrainModifierOperation.ADD, 2);
        terrainToken(stacked, goal, TerrainModifierOperation.ADD, 3);
        terrainToken(stacked, goal, TerrainModifierOperation.MULTIPLY, 2);
        terrainToken(stacked, goal, TerrainModifierOperation.MULTIPLY, 3);
        // Native A* sums the multipliers and sums the unit adders for the entered cell.
        var combined = preview(stacked, ORIGIN, goal, MEDIUM, null, Set.of(), METRIC, false);
        verifyRoute("stacked terrain", combined, ORIGIN, goal, 30, METRIC, false);
        var ignoreAdds = preview(stacked, ORIGIN, goal, MEDIUM, null,
                Set.of(TerrainModifierOperation.ADD), METRIC, false);
        verifyRoute("stacked terrain ignore ADD", ignoreAdds, ORIGIN, goal, 25, METRIC, false);
    }

    private static void tokenMasksAndFootprints() {
        Zone zone = zone();
        Token actor = token(zone, ORIGIN);
        actor.setMaskTopology(Zone.TopologyType.MBL, new Area(new Rectangle2D.Double(15, 15, 20, 20)));
        var goal = new PathPreview.Cell(2, 0);
        // Set the token geometry explicitly and verify the actual transformed mask
        // encloses the source center, so a result cannot pass by an irrelevant mask.
        check(actor.getTransformedMaskTopology(zone, Zone.TopologyType.MBL).contains(25, 25),
                "actor's transformed mask surrounds source center");
        var footprint = actor.getFootprint(zone.getGrid());
        exhausted("actor mask without exclusion", preview(zone, ORIGIN, goal, footprint, null,
                Set.of(), METRIC, false));
        var excluded = preview(zone, ORIGIN, goal, footprint, actor.getId(), Set.of(), METRIC, false);
        verifyRoute("moving actor's own mask excluded", excluded, ORIGIN, goal, 10, METRIC, true);

        Token other = token(zone, goal);
        other.setMaskTopology(Zone.TopologyType.MBL, new Area(new Rectangle2D.Double(15, 15, 20, 20)));
        check(other.getTransformedMaskTopology(zone, Zone.TopologyType.MBL).contains(125, 25),
                "another token's mask surrounds destination center");
        exhausted("other token's mask still blocks", preview(zone, ORIGIN, goal, footprint, actor.getId(),
                Set.of(), METRIC, false));

        Zone multiCell = zone();
        // Only the far corner of a 2x2 destination intersects MBL. The anchor
        // cell and one-cell preview remain clear.
        mask(multiCell, Zone.TopologyType.MBL, 165, 65, 20, 20);
        route("one-cell anchor clear", multiCell, goal, 10);
        exhausted("two-by-two footprint destination blocked", preview(multiCell, ORIGIN, goal, LARGE,
                null, Set.of(), METRIC, false));
        var clearLargeGoal = new PathPreview.Cell(2, -1);
        var large = preview(multiCell, ORIGIN, clearLargeGoal, LARGE, null, Set.of(), METRIC, false);
        verifyRoute("two-by-two footprint clear route", large, ORIGIN, clearLargeGoal, 10, METRIC, true);
    }

    private static Zone zone() {
        Zone zone = new Zone();
        zone.setGrid(new SquareGrid());
        zone.getGrid().setSize(50);
        zone.getGrid().setOffset(0, 0);
        zone.setUnitsPerCell(5);
        return zone;
    }

    private static void mask(Zone zone, Zone.TopologyType type, int x, int y, int width, int height) {
        zone.updateMaskTopology(new Area(new Rectangle2D.Double(x, y, width, height)), false, type);
    }

    /** Uses the native persistence class without the desktop-dependent Token constructor. */
    static Token syntheticToken() {
        var xstream = new XStream();
        xstream.allowTypes(new Class<?>[] {Token.class});
        // An immutable test fixture with no campaign data. XStream restores the token's
        // fields and its stock readResolve initializes the remaining legacy defaults.
        Token token = (Token) xstream.fromXML("""
                <net.rptools.maptool.model.Token>
                  <imageAssetMap/>
                  <state/>
                  <propertyType>Basic</propertyType>
                  <name>Synthetic token</name>
                  <tokenShape>SQUARE</tokenShape>
                  <tokenType>NPC</tokenType>
                  <layer>TOKEN</layer>
                  <sizeScale>1.0</sizeScale>
                  <scaleX>1.0</scaleX>
                  <scaleY>1.0</scaleY>
                  <width>50</width>
                  <height>50</height>
                  <snapToScale>true</snapToScale>
                  <snapToGrid>true</snapToGrid>
                  <isVisible>true</isVisible>
                </net.rptools.maptool.model.Token>
                """);
        token.setId(new GUID());
        return token;
    }

    private static Token token(Zone zone, PathPreview.Cell cell) {
        Token token = syntheticToken();
        token.setX(cell.x() * 50);
        token.setY(cell.y() * 50);
        var footprint = zone.getGrid().getFootprints().stream()
                .filter(item -> item.getName().equals("Medium")).findFirst().orElseThrow();
        token.setFootprint(zone.getGrid(), footprint);
        zone.putToken(token);
        return token;
    }

    private static void terrainToken(Zone zone, PathPreview.Cell cell,
            TerrainModifierOperation operation, double value) {
        Token token = token(zone, cell);
        token.setTerrainModifierOperation(operation);
        token.setTerrainModifier(value);
    }

    private static PathPreview.Result preview(Zone zone, PathPreview.Cell start, PathPreview.Cell goal,
            TokenFootprint footprint, GUID actor, Set<TerrainModifierOperation> ignored,
            WalkerMetric metric, boolean vblBlocks) {
        return PathPreview.compute(zone, new CellPoint(start.x(), start.y()), new CellPoint(goal.x(), goal.y()),
                footprint, actor, ignored, metric, vblBlocks, 5000L, 20000);
    }

    private static PathPreview.Result route(String name, Zone zone, PathPreview.Cell goal, double cost) {
        return metricRoute(name, zone, ORIGIN, goal, METRIC, cost);
    }

    private static PathPreview.Result metricRoute(String name, Zone zone, PathPreview.Cell start,
            PathPreview.Cell goal, WalkerMetric metric, double cost) {
        var result = preview(zone, start, goal, MEDIUM, null, Set.of(), metric, false);
        verifyRoute(name, result, start, goal, cost, metric, true);
        return result;
    }

    private static void verifyRoute(String name, PathPreview.Result result, PathPreview.Cell start,
            PathPreview.Cell goal, double expected, WalkerMetric metric, boolean verifyBaseCost) {
        check(result.status() == PathPreview.Status.SUCCESS, name + " should succeed, got " + result);
        check(result.distance().isPresent(), name + " has missing cost");
        close(result.distance().getAsDouble(), expected, name + " native distance");
        check(!result.cells().isEmpty(), name + " missing route");
        check(result.cells().getFirst().equals(start), name + " wrong first cell");
        check(result.cells().getLast().equals(goal), name + " wrong last cell");
        int diagonals = 0;
        int straights = 0;
        for (int i = 1; i < result.cells().size(); i++) {
            var from = result.cells().get(i - 1);
            var to = result.cells().get(i);
            int dx = Math.abs(from.x() - to.x());
            int dy = Math.abs(from.y() - to.y());
            check(dx <= 1 && dy <= 1 && dx + dy > 0, name + " contains a discontinuous route");
            if (dx == 1 && dy == 1) diagonals++;
            else straights++;
        }
        if (verifyBaseCost) {
            int diagonalCost = switch (metric) {
                case ONE_ONE_ONE -> diagonals;
                case ONE_TWO_ONE -> diagonals + diagonals / 2;
                case MANHATTAN -> diagonals * 2;
                case NO_DIAGONALS -> {
                    check(diagonals == 0, name + " contains a forbidden diagonal");
                    yield 0;
                }
            };
            close((straights + diagonalCost) * 5, expected, name + " independent route cost");
        }
        successfulRoutes++;
    }

    private static void exhausted(String name, PathPreview.Result result) {
        check(result.status() == PathPreview.Status.EXHAUSTED, name + " should exhaust, got " + result);
        check(result.distance().isEmpty(), name + " exposes a cost for an unavailable route");
        check(result.cells().isEmpty(), name + " exposes the native fallback endpoints as a route");
        unavailableRoutes++;
    }

    private static Line2D ray(PathPreview.Cell from, PathPreview.Cell to) {
        return new Line2D.Double(from.x() * 50 + 25, from.y() * 50 + 25,
                to.x() * 50 + 25, to.y() * 50 + 25);
    }

    private static void close(double actual, double expected, String message) {
        check(Math.abs(actual - expected) < 1e-9, message + " expected " + expected + ", got " + actual);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
