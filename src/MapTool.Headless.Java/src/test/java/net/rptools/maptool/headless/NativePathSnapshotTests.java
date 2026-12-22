// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.common.eventbus.Subscribe;
import java.awt.EventQueue;
import java.awt.Point;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Rectangle2D;
import java.lang.reflect.Field;
import java.util.*;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.walker.WalkerMetric;
import net.rptools.maptool.client.walker.astar.PathPreview;
import net.rptools.maptool.events.MapToolEventBus;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.model.topology.Wall;
import net.rptools.maptool.model.topology.WallTopology;
import net.rptools.maptool.server.ServerPolicy;
import net.rptools.maptool.server.proto.*;
import net.rptools.maptool.server.proto.drawing.DoublePointDto;
import static net.rptools.maptool.headless.NativeSpatialTests.token;
import static net.rptools.maptool.headless.NativeSpatialTests.zone;

/** Synthetic movement model snapshots. No campaign file, server, or desktop is used. */
final class NativePathSnapshotTests {
    private record Route(NativePathSnapshot snapshot, PathPreview.Status status, double cost) { }

    static void run(MapToolClient client) throws Exception {
        var routes = new ArrayList<Route>();
        EventQueue.invokeAndWait(() -> {
            var originalCampaign = client.getCampaign();
            var originalPolicy = NativeDistances.serverPolicy(client);
            var originalRole = client.getPlayer().getRole();
            try {
                var campaign = new GuardedCampaign();
                client.setCampaign(campaign);
                client.getPlayer().setRole(Player.Role.GM);
                setPolicy(client, WalkerMetric.ONE_TWO_ONE, true, false);
                captureRoutes(client, campaign, routes);
                exactGeometry(client, campaign, routes);
                legacyState(client, campaign, routes);
                boundedFailures(client, campaign);
                nearCaptureLimit(client, campaign);
            } finally {
                client.setCampaign(originalCampaign);
                if (originalPolicy != null) client.setServerPolicy(originalPolicy);
                client.getPlayer().setRole(originalRole);
            }
        });
        // Calculation is deliberately outside the EDT and after source changes. The result
        // should still describe each exclusively owned captured model.
        int caseNumber = 0;
        for (var route : routes) {
            caseNumber++;
            var result = route.snapshot().compute(5000);
            check(result.status() == route.status(), "snapshot route " + caseNumber
                    + " status: " + result.status());
            if (route.status() == PathPreview.Status.SUCCESS) {
                check(Math.abs(result.distance().orElseThrow() - route.cost()) < 1e-8,
                        "snapshot route cost: expected " + route.cost() + ", got " + result.distance());
                check(result.cells().getFirst().equals(new PathPreview.Cell(route.snapshot().startX(),
                        route.snapshot().startY())), "captured route starts at actor");
                check(result.cells().getLast().equals(new PathPreview.Cell(route.snapshot().goalX(),
                        route.snapshot().goalY())), "captured route reaches requested cell");
            } else {
                check(result.distance().isEmpty() && result.cells().isEmpty(), "unavailable route contains no path");
            }
        }
        System.out.println("Native path snapshot tests passed (" + routes.size() + " detached searches)");
    }

    private static void captureRoutes(MapToolClient client, Campaign campaign, List<Route> routes) {
        var square = zone(campaign, new SquareGrid());
        square.setUnitsPerCell(5);
        var actor = token(square, "Medium", 7, -9);
        // Own topology covers the start and target but must be ignored by the walker.
        actor.setMaskTopology(Zone.TopologyType.MBL, rectangle(-40, -40, 150, 150));
        var terrain = token(square, "Medium", 57, -9);
        terrain.setTerrainModifierOperation(Token.TerrainModifierOperation.ADD);
        terrain.setTerrainModifier(2);
        var baseline = campaign.toDto();
        var counter = new EventCounter();
        var bus = new MapToolEventBus().getMainEventBus();
        bus.register(counter);
        NativePathSnapshot weighted;
        try {
            // The native Token constructor copies all campaign properties. A movement
            // snapshot must be possible without accessing that unrelated collection.
            var guarded = (GuardedCampaign) campaign;
            guarded.rejectPropertyReads = true;
            try {
                weighted = NativePathSnapshot.capture(client, square, actor, 1, 0);
            } finally {
                guarded.rejectPropertyReads = false;
            }
        } finally {
            bus.unregister(counter);
        }
        check(counter.events.isEmpty(), "capture posts no live model events: " + counter.events);
        check(campaign.toDto().equals(baseline), "capture preserves campaign DTO");
        check(weighted.gridMetric().equals("ONE_TWO_ONE") && weighted.unitsPerCell() == 5
                && weighted.startX() == 0 && weighted.startY() == 0
                && !weighted.vblBlocksMovement(), "native metric and grid context");
        // Native ADD is in zone distance units, so a five-unit step plus two is seven.
        routes.add(new Route(weighted, PathPreview.Status.SUCCESS, 7));

        actor.setTerrainModifiersIgnored(Set.of(Token.TerrainModifierOperation.ADD));
        routes.add(new Route(NativePathSnapshot.capture(client, square, actor, 1, 0), PathPreview.Status.SUCCESS, 5));
        square.updateMaskTopology(rectangle(77, 11, 10, 10), false, Zone.TopologyType.WALL_VBL);
        routes.add(new Route(NativePathSnapshot.capture(client, square, actor, 1, 0), PathPreview.Status.SUCCESS, 5));
        setPolicy(client, WalkerMetric.ONE_TWO_ONE, true, true);
        var blocked = NativePathSnapshot.capture(client, square, actor, 1, 0);
        check(blocked.vblBlocksMovement(), "native VBL policy");
        routes.add(new Route(blocked, PathPreview.Status.EXHAUSTED, 0));

        // Mutate every important source input after capture. Detached results must be unchanged.
        square.getMaskTopology(Zone.TopologyType.WALL_VBL).reset();
        square.getGrid().setOffset(0, 0);
        square.setUnitsPerCell(100);
        terrain.setTerrainModifier(200);
        actor.setTerrainModifiersIgnored(Set.of(Token.TerrainModifierOperation.BLOCK));
        actor.setX(1000);
        setPolicy(client, WalkerMetric.MANHATTAN, true, false);
    }

    private static void exactGeometry(MapToolClient client, Campaign campaign, List<Route> routes) {
        var square = zone(campaign, new SquareGrid());
        square.setUnitsPerCell(5);
        var actor = token(square, "Medium", 7, -9);
        var unrelated = token(square, "Medium", 507, 491);
        unrelated.setZOrder(1);
        var obstacle = token(square, "Medium", 507, 491);
        obstacle.setZOrder(3);
        obstacle.setLayer(Zone.Layer.OBJECT);
        obstacle.setSnapToGrid(false);
        obstacle.setSnapToScale(false);
        obstacle.setScaleX(1.25);
        obstacle.setScaleY(0.75);
        obstacle.setWidth(47);
        obstacle.setHeight(37);
        obstacle.setAnchor(2, -3);
        obstacle.setShape(Token.TokenShape.TOP_DOWN);
        obstacle.setFacing(35);
        obstacle.setFlippedX(true);
        var tokenArea = rectangle(0.123456789, 0.234567891, 20.5, 10.75);
        tokenArea.subtract(rectangle(2.2, 2.3, 3.4, 3.5));
        obstacle.setMaskTopology(Zone.TopologyType.MBL, tokenArea);
        var terrain = token(square, "Large", 707, 691);
        terrain.setTerrainModifierOperation(Token.TerrainModifierOperation.MULTIPLY);
        terrain.setTerrainModifier(2);
        terrain.setZOrder(2);
        square.sortZOrder();
        var precise = rectangle(300.1234567890123, 310.2345678901234, 20.7654321098765, 20.8765432109876);
        precise.subtract(rectangle(305.123456789, 315.234567891, 10.987654321, 10.123456789));
        square.updateMaskTopology(precise, false, Zone.TopologyType.MBL);
        square.replaceWalls(walls(1));
        square.setAStarRounding(Zone.AStarRoundingOptions.CELL_UNIT);
        setPolicy(client, WalkerMetric.MANHATTAN, true, false);
        // Capture the exact native path representation, before a DTO roundtrip could round it.
        var sourceMask = path(square.getMaskTopology(Zone.TopologyType.MBL));
        var sourceTokenMask = path(obstacle.getTransformedMaskTopology(square, Zone.TopologyType.MBL));
        var sourceWalls = square.getWalls().toDto();
        var snapshot = NativePathSnapshot.capture(client, square, actor, 2, 0);
        var detached = detachedZone(snapshot);
        var detachedObstacle = detached.getToken(obstacle.getId());
        check(sourceMask.equals(path(detached.getMaskTopology(Zone.TopologyType.MBL))), "exact map mask contour copy");
        check(sourceTokenMask.equals(path(detachedObstacle.getTransformedMaskTopology(detached, Zone.TopologyType.MBL))),
                "native token mask transform preserved");
        check(sourceWalls.equals(detached.getWalls().toDto()), "wall coordinates and data preserved");
        check(detached.getAllTokens().stream().map(t -> t.getId().toString()).toList()
                .equals(square.getAllTokens().stream().filter(t -> t != unrelated).map(t -> t.getId().toString()).toList()),
                "movement inputs preserve source token ordering");
        check(snapshot.rounding().equals("CELL_UNIT"), "native rounding captured");
        check(detached.getGrid() != square.getGrid() && detachedObstacle != obstacle, "independent native objects");
        check(detachedObstacle.getFootprint(detached.getGrid()) != obstacle.getFootprint(square.getGrid()),
                "independent native footprint");
        square.getMaskTopology(Zone.TopologyType.MBL).reset();
        tokenArea.reset();
        obstacle.setX(-1000);
        square.replaceWalls(new WallTopology());
        check(sourceMask.equals(path(detached.getMaskTopology(Zone.TopologyType.MBL))), "map mask detached from edits");
        check(sourceTokenMask.equals(path(detachedObstacle.getTransformedMaskTopology(detached, Zone.TopologyType.MBL))),
                "token mask detached from edits");
        check(sourceWalls.equals(detached.getWalls().toDto()), "wall graph detached from edits");
        // The selected fine-coordinate contours cannot survive native prepared-mask precision
        // exactly. Preserving them in the snapshot must preserve the proof's rejection, too.
        routes.add(new Route(snapshot, PathPreview.Status.GEOMETRY_ERROR, 0));
    }

    private static void legacyState(MapToolClient client, Campaign campaign, List<Route> routes) {
        var square = zone(campaign, new SquareGrid());
        square.setUnitsPerCell(5);
        var actor = token(square, null, 7, -9);
        var terrain = token(square, null, 57, -9);
        terrain.setTerrainModifier(2);
        var obstacle = token(square, null, 507, 491);
        obstacle.setWidth(50);
        obstacle.setHeight(50);
        obstacle.setMaskTopology(Zone.TopologyType.MBL, rectangle(0, 0, 10, 10));
        obstacle.setFacing(10);
        set(obstacle, Token.class, "tokenShape", "LegacyShape");
        set(terrain, Token.class, "terrainModifierOperation", null);
        set(actor, Token.class, "terrainModifiersIgnored", new HashSet<>());
        set(square, Zone.class, "aStarRounding", null);
        check(get(square.getGrid(), Grid.class, "footprintList") == null, "lazy source footprint catalog fixture");
        setPolicy(client, WalkerMetric.ONE_ONE_ONE, true, false);
        var snapshot = NativePathSnapshot.capture(client, square, actor, 1, 0);
        check(snapshot.rounding().equals("NONE"), "legacy rounding normalized on the detached model");
        check(get(square, Zone.class, "aStarRounding") == null
                && get(terrain, Token.class, "terrainModifierOperation") == null
                && ((Set<?>) get(actor, Token.class, "terrainModifiersIgnored")).isEmpty()
                && get(obstacle, Token.class, "tokenShape").equals("LegacyShape")
                && get(square.getGrid(), Grid.class, "footprintList") == null,
                "capture preserves legacy source values and lazy catalog");
        check(detachedZone(snapshot).getToken(obstacle.getId()).getShape() == Token.TokenShape.SQUARE,
                "legacy token shape normalized on copy");
        routes.add(new Route(snapshot, PathPreview.Status.SUCCESS, 10));
    }

    private static void boundedFailures(MapToolClient client, Campaign campaign) {
        var square = zone(campaign, new SquareGrid());
        var actor = token(square, "Medium", 7, -9);
        setPolicy(client, null, true, false);
        rejected(client, square, actor, 1, 0, "missing_policy");
        setPolicy(client, WalkerMetric.ONE_ONE_ONE, false, false);
        rejected(client, square, actor, 1, 0, "astar_disabled");
        setPolicy(client, WalkerMetric.ONE_ONE_ONE, true, false);
        rejected(client, square, actor, 2049, 0, "invalid_input");
        actor.setX(8);
        rejected(client, square, actor, 1, 0, "unsnapped");
        actor.setX(7);
        actor.setSnapToScale(false);
        rejected(client, square, actor, 1, 0, "unsnapped");
        actor.setSnapToScale(true);
        actor.setLayer(Zone.Layer.GM);
        rejected(client, square, actor, 1, 0, "unsupported_token");
        actor.setLayer(Zone.Layer.TOKEN);
        square.setUnitsPerCell(0);
        rejected(client, square, actor, 1, 0, "invalid_scale");
        square.setUnitsPerCell(5);
        var hex = zone(campaign, new HexGridHorizontal());
        rejected(client, hex, token(hex, "Medium", 7, -9), 1, 0, "unsupported_grid");

        var malformed = token(square, "Medium", 107, 91);
        malformed.setMaskTopology(Zone.TopologyType.MBL, new Area(new Ellipse2D.Double(0, 0, 10, 10)));
        rejected(client, square, actor, 1, 0, "unsupported_geometry");
        var many = new Path2D.Double();
        for (int i = 0; i < 128; i++) many.append(new Rectangle2D.Double(i * 2, 0, 1, 1), false);
        malformed.setMaskTopology(Zone.TopologyType.MBL, new Area(many));
        rejected(client, square, actor, 1, 0, "work_limit");
        malformed.setMaskTopology(Zone.TopologyType.MBL, null);
        square.replaceWalls(walls(129));
        rejected(client, square, actor, 1, 0, "work_limit");
        square.replaceWalls(new WallTopology());
        var wide = zone(campaign, new SquareGrid());
        var wideActor = NativeSpatialTests.syntheticWideFootprint(wide, 66);
        rejected(client, wide, wideActor, 1, 0, "work_limit");

        var translated = new TokenFootprint("Translated synthetic", new Point(1, 0));
        translated.addOffsetTranslator((anchor, offset) -> offset.x++);
        var catalog = new ArrayList<>(square.getGrid().getFootprints());
        catalog.add(translated);
        set(square.getGrid(), Grid.class, "footprintList", catalog);
        actor.setFootprint(square.getGrid(), translated);
        rejected(client, square, actor, 1, 0, "unsupported_geometry");
        actor.setFootprint(square.getGrid(), catalog.stream().filter(f -> f.getName().equals("Medium")).findFirst().orElseThrow());
        while (square.getTokenCount() <= 128) token(square, null, 7, -9);
        rejected(client, square, actor, 1, 0, "work_limit");
    }

    private static void nearCaptureLimit(MapToolClient client, Campaign campaign) {
        var square = zone(campaign, new SquareGrid());
        var actor = token(square, "Medium", 7, -9);
        // 3,275 disjoint rectangular contours, five segments each. A fresh native
        // Area is supplied before capture, so capture must only copy its existing representation.
        var path = new Path2D.Double();
        for (int i = 0; i < 3275; i++) {
            path.append(new Rectangle2D.Double(1000 + i * 2, 5000, 0.75, 1), false);
        }
        square.updateMaskTopology(new Area(path), false, Zone.TopologyType.MBL);
        long start = System.nanoTime();
        var snapshot = NativePathSnapshot.capture(client, square, actor, 1, 0);
        long elapsed = (System.nanoTime() - start) / 1_000_000;
        check(path(square.getMaskTopology(Zone.TopologyType.MBL)).equals(
                path(detachedZone(snapshot).getMaskTopology(Zone.TopologyType.MBL))), "near-limit map mask exact copy");
        System.out.println("Near-limit native path capture (16,375 mask segments): " + elapsed + " ms");
    }

    private static final class GuardedCampaign extends Campaign {
        boolean rejectPropertyReads;

        @Override public CampaignProperties getCampaignProperties() {
            check(!rejectPropertyReads, "movement snapshot accessed unrelated campaign properties");
            return super.getCampaignProperties();
        }
    }

    private static WallTopology walls(int count) {
        var dto = WallTopologyDto.newBuilder();
        for (int i = 0; i < count; i++) {
            String from = new GUID().toString(), to = new GUID().toString();
            dto.addVertices(VertexDto.newBuilder().setId(from)
                    .setPosition(DoublePointDto.newBuilder().setX(800.125 + i).setY(800.25)));
            dto.addVertices(VertexDto.newBuilder().setId(to)
                    .setPosition(DoublePointDto.newBuilder().setX(800.125 + i).setY(850.75)));
            dto.addWalls(WallDto.newBuilder().setFrom(from).setTo(to).setData(new Wall.Data().toDto()));
        }
        return WallTopology.fromDto(dto.build());
    }

    private static void setPolicy(MapToolClient client, WalkerMetric metric, boolean astar, boolean vbl) {
        var policy = new ServerPolicy();
        policy.setMovementMetric(metric);
        policy.setUsingAstarPathfinding(astar);
        policy.setVblBlocksMove(vbl);
        client.setServerPolicy(policy);
    }

    private static void rejected(MapToolClient client, Zone zone, Token actor, int x, int y, String status) {
        try {
            NativePathSnapshot.capture(client, zone, actor, x, y);
            throw new AssertionError("expected unavailable " + status);
        } catch (NativePathSnapshot.Unavailable error) {
            check(error.status().equals(status), "expected " + status + " but got " + error.status());
        }
    }

    private static final class EventCounter {
        private final List<String> events = new ArrayList<>();
        @Subscribe public void onEvent(Object event) { events.add(event.getClass().getSimpleName()); }
    }

    private static Area rectangle(double x, double y, double width, double height) {
        return new Area(new Rectangle2D.Double(x, y, width, height));
    }

    private static List<Long> path(Area area) {
        var signature = new ArrayList<Long>();
        var iter = area.getPathIterator(null);
        var coords = new double[6];
        while (!iter.isDone()) {
            int command = iter.currentSegment(coords);
            signature.add((long) command);
            if (command == PathIterator.SEG_MOVETO || command == PathIterator.SEG_LINETO) {
                signature.add(Double.doubleToLongBits(coords[0]));
                signature.add(Double.doubleToLongBits(coords[1]));
            } else check(command == PathIterator.SEG_CLOSE, "linear contour fixture");
            iter.next();
        }
        return signature;
    }

    private static Zone detachedZone(NativePathSnapshot snapshot) {
        return (Zone) get(snapshot, NativePathSnapshot.class, "zone");
    }

    private static Field field(Class<?> type, String name) throws ReflectiveOperationException {
        var field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static Object get(Object object, Class<?> type, String name) {
        try { return field(type, name).get(object); }
        catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }

    private static void set(Object object, Class<?> type, String name, Object value) {
        try { field(type, name).set(object, value); }
        catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
}
