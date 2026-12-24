// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.thoughtworks.xstream.XStream;
import java.awt.EventQueue;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.geom.Area;
import java.awt.geom.PathIterator;
import java.lang.reflect.Field;
import java.util.*;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.walker.WalkerMetric;
import net.rptools.maptool.client.walker.astar.PathPreview;
import net.rptools.maptool.client.walker.astar.PathReachability;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.topology.WallTopology;
import net.rptools.maptool.server.proto.*;

/** One exclusively owned movement model, captured on the native model thread. */
final class NativePathSnapshot {
    // Match the pinned proof's input limits before materializing native geometry.
    private static final int MAX_CELL = 2048;
    private static final int MAX_GRID_OFFSET = 100_000;
    private static final int MAX_FOOTPRINT_OFFSET = 16;
    private static final int MAX_FOOTPRINT_CELLS = 64;
    private static final int MAX_TOKENS = 128;
    private static final int MAX_TERRAIN_CELLS = 1024;
    private static final int MAX_WALLS = 128;
    private static final int MAX_VERTICES = 256;
    private static final int MAX_TOKEN_MASK_SEGMENTS = 512;
    private static final int MAX_SOURCE_SEGMENTS = 16_384;
    private static final int MAX_LOCAL_COORDINATE = 1_000_000;
    private static final int MAX_COST = 10_000;
    private static final int MAX_EXPANDED_NODES = 20_000;
    // Token's native constructor clones campaign properties. The pinned native readResolve
    // instead supplies owned defaults for this constant-only blank token, as in the isolated proof.
    private static final String BLANK_TOKEN = """
            <net.rptools.maptool.model.Token>
              <imageAssetMap/>
              <state/>
              <propertyType>Basic</propertyType>
              <name></name>
              <tokenShape>SQUARE</tokenShape>
              <tokenType>NPC</tokenType>
              <layer>TOKEN</layer>
              <sizeScale>1.0</sizeScale>
              <scaleX>1.0</scaleX>
              <scaleY>1.0</scaleY>
              <width>50</width>
              <height>50</height>
            </net.rptools.maptool.model.Token>
            """;
    private static final XStream TOKEN_FACTORY = tokenFactory();

    static final class Unavailable extends RuntimeException {
        private final String status;
        private final String resource;

        private Unavailable(String status) {
            this(status, null);
        }

        private Unavailable(String status, String resource) {
            super(status);
            this.status = status;
            this.resource = resource;
        }

        String status() { return status; }
        String resource() { return resource; }
    }

    private final Zone zone;
    private final TokenFootprint footprint;
    private final GUID actorId;
    private final Set<Token.TerrainModifierOperation> ignored;
    private final WalkerMetric metric;
    private final boolean vblBlocksMovement;
    private final int startX, startY, goalX, goalY;
    private final double unitsPerCell;
    private final String rounding;

    private NativePathSnapshot(Zone zone, TokenFootprint footprint, GUID actorId,
                               Set<Token.TerrainModifierOperation> ignored, WalkerMetric metric,
                               boolean vblBlocksMovement, CellPoint start, int goalX, int goalY) {
        this.zone = zone;
        this.footprint = footprint;
        this.actorId = actorId;
        this.ignored = ignored;
        this.metric = metric;
        this.vblBlocksMovement = vblBlocksMovement;
        this.startX = start.x;
        this.startY = start.y;
        this.goalX = goalX;
        this.goalY = goalY;
        this.unitsPerCell = zone.getUnitsPerCell();
        this.rounding = zone.getAStarRounding().name();
    }

    int startX() { return startX; }
    int startY() { return startY; }
    int goalX() { return goalX; }
    int goalY() { return goalY; }
    String gridMetric() { return metric.name(); }
    double unitsPerCell() { return unitsPerCell; }
    boolean vblBlocksMovement() { return vblBlocksMovement; }
    String rounding() { return rounding; }

    PathPreview.Result compute(long timeoutMillis) {
        return PathPreview.compute(zone, new CellPoint(startX, startY), new CellPoint(goalX, goalY),
                footprint, actorId, ignored, metric, vblBlocksMovement, timeoutMillis, MAX_EXPANDED_NODES);
    }

    PathReachability.Result reachable(double movementBudget, int limit, boolean includeDetails, long timeoutMillis) {
        return PathReachability.compute(zone, new CellPoint(startX, startY), footprint, actorId,
                ignored, metric, vblBlocksMovement, movementBudget, limit, includeDetails,
                timeoutMillis, MAX_EXPANDED_NODES);
    }

    static NativePathSnapshot capture(MapToolClient client, Zone source, Token actor, int goalX, int goalY) {
        return capture(client, source, actor, new CellPoint(goalX, goalY));
    }

    static NativePathSnapshot captureReachability(MapToolClient client, Zone source, Token actor) {
        return capture(client, source, actor, null);
    }

    private static NativePathSnapshot capture(MapToolClient client, Zone source, Token actor, CellPoint goal) {
        try {
            require(EventQueue.isDispatchThread(), "invalid_input");
            require(client != null && client.getPlayer() != null && client.getPlayer().isGM(), "invalid_input");
            require(source != null && actor != null && actor.getId() != null
                    && source.getToken(actor.getId()) == actor, "unsupported_token");
            var policy = NativeDistances.serverPolicy(client);
            require(policy != null && policy.getMovementMetric() != null, "missing_policy");
            require(policy.isUsingAstarPathfinding(), "astar_disabled");
            require(goal == null || (within(goal.x, MAX_CELL) && within(goal.y, MAX_CELL)), "invalid_input");

            var originalGrid = source.getGrid();
            require(originalGrid != null && originalGrid.getClass() == SquareGrid.class, "unsupported_grid");
            require(originalGrid.getSize() >= Grid.MIN_GRID_SIZE && originalGrid.getSize() <= Grid.MAX_GRID_SIZE
                    && within(originalGrid.getOffsetX(), MAX_GRID_OFFSET)
                    && within(originalGrid.getOffsetY(), MAX_GRID_OFFSET), "invalid_geometry");
            require(source.getUnitsPerCell() > 0 && within(source.getUnitsPerCell(), MAX_COST), "invalid_scale");
            // Unlike the ordinary getter, reading the nullable scalar does not normalize the source zone.
            var rounding = (Zone.AStarRoundingOptions) field(Zone.class, "aStarRounding").get(source);
            if (rounding == null) rounding = Zone.AStarRoundingOptions.NONE;

            // A shallow grid clone preserves the native selection of any already loaded footprints.
            // Loading a missing catalog modifies only this clone. Its source references never escape capture.
            var catalogGrid = (SquareGrid) originalGrid.clone();
            var catalog = catalogGrid.getFootprints();
            require(catalog != null && !catalog.isEmpty(), "unsupported_geometry");
            limit(catalog.size() <= MAX_TOKENS, "footprint_catalog");
            var actorScalars = actor.clone();
            require(actorScalars != null && actorScalars.getLayer() == Zone.Layer.TOKEN, "unsupported_token");
            require(actor.isSnapToGrid() && actor.isSnapToScale(), "unsnapped");
            var start = anchor(actor, catalogGrid);
            var exact = catalogGrid.convert(start);
            require(exact.x == actor.getX() && exact.y == actor.getY(), "unsnapped");
            var ignored = copyIgnored(actor);

            limit(source.getTokenCount() <= MAX_TOKENS, "tokens");
            // Zone has both a token index and an ordered list. Reject disagreement before copying either.
            var tokenIndex = (Map<?, ?>) field(Zone.class, "tokenMap").get(source);
            require(tokenIndex != null, "invalid_geometry");
            limit(tokenIndex.size() <= MAX_TOKENS, "tokens");
            var tokens = source.getAllTokens();
            require(tokens.size() == source.getTokenCount() && tokens.size() == tokenIndex.size(), "invalid_geometry");

            var copiedFootprints = new LinkedHashMap<String, TokenFootprint>();
            var actorFootprint = copyFootprint(actor.getFootprint(catalogGrid), copiedFootprints);
            var maskScan = new MaskScan();
            boolean vbl = policy.getVblBlocksMove();
            var mapMasks = new EnumMap<Zone.TopologyType, Area>(Zone.TopologyType.class);
            for (var type : Zone.TopologyType.values()) {
                if (!vbl && type != Zone.TopologyType.MBL) continue;
                var area = source.getMaskTopology(type);
                if (area != null) mapMasks.put(type, maskScan.copy(area, catalogGrid, MAX_SOURCE_SEGMENTS));
            }

            // The blank zone excludes drawings, fog, assets, properties, macros and initiative history.
            // Zone.fromDto would construct a new grid, whose native constructor publishes GridChanged.
            var detached = new Zone();
            detached.setUnitsPerCell(source.getUnitsPerCell());
            detached.setAStarRounding(rounding);
            var wallDto = copyWalls(source.getWalls(), catalogGrid);
            var clonedWalls = WallTopology.fromDto(wallDto);
            require(wallDto.equals(clonedWalls.toDto()), "geometry_error");
            field(Zone.class, "walls").set(detached, clonedWalls);
            var detachedTokens = new ArrayList<CapturedToken>();
            var tokenIds = new HashSet<String>();
            int terrainCells = 0;
            int order = 0;
            for (var token : tokens) {
                require(token != null && token.getId() != null && source.getToken(token.getId()) == token,
                        "invalid_geometry");
                String id = token.getId().toString();
                require(tokenIds.add(id), "invalid_geometry");
                // Native scalar normalization (terrain, layer and shape) is allowed only on the clone.
                var scalars = token.clone();
                require(scalars != null, "unsupported_geometry");
                var terrain = scalars.getTerrainModifierOperation();
                boolean contributesTerrain = terrain != Token.TerrainModifierOperation.NONE;
                boolean contributesMasks = token != actor && token.hasAnyMaskTopology();
                if (token != actor && !contributesTerrain && !contributesMasks) continue;

                var origin = anchor(token, catalogGrid);
                var tokenFootprint = token == actor ? actorFootprint
                        : copyFootprint(token.getFootprint(catalogGrid), copiedFootprints);
                if (contributesTerrain) {
                    require(within(scalars.getTerrainModifier(), MAX_COST), "invalid_geometry");
                    require(terrain != Token.TerrainModifierOperation.ADD || scalars.getTerrainModifier() >= 0,
                            "invalid_geometry");
                    terrainCells += tokenFootprint.getOccupiedCells(origin).size();
                    limit(terrainCells <= MAX_TERRAIN_CELLS, "terrain_cells");
                }

                // No source data is passed into the deserializer. Each blank token receives only
                // the bounded movement fields below, with no campaign-property constructor call.
                var copy = (Token) TOKEN_FACTORY.fromXML(BLANK_TOKEN);
                copy.setId(GUID.valueOf(id));
                copy.setX(token.getX());
                copy.setY(token.getY());
                // The relative source order is authoritative for native mask union and terrain.
                copy.setZOrder(order++);
                copy.setSnapToGrid(token.isSnapToGrid());
                copy.setSnapToScale(token.isSnapToScale());
                copy.setLayer(scalars.getLayer());
                copy.setTerrainModifierOperation(terrain);
                copy.setTerrainModifier(contributesTerrain ? scalars.getTerrainModifier() : 0);
                if (contributesMasks) {
                    copyTransform(scalars, copy);
                    // The proof checks other tokens' masks even when that topology type is non-blocking.
                    for (var type : token.getMaskTopologyTypes()) {
                        var area = token.getMaskTopology(type);
                        require(area != null && !area.isEmpty(), "invalid_geometry");
                        copy.setMaskTopology(type, maskScan.copy(area, null, MAX_TOKEN_MASK_SEGMENTS));
                    }
                }
                detachedTokens.add(new CapturedToken(copy, tokenFootprint));
            }
            require(tokenIds.contains(actor.getId().toString()), "unsupported_token");

            // All selected footprints are independent native objects. The square walker and token
            // mask transform will resolve them from this grid instead of the connected grid's cache.
            // SquareGrid has no additional instance fields in 1.18.9. Replace every
            // reference-bearing Grid field before transferring the clone to the worker.
            catalogGrid.setZone(detached);
            field(Grid.class, "footprintList").set(catalogGrid, List.copyOf(copiedFootprints.values()));
            field(Grid.class, "movementKeys").set(catalogGrid, null);
            field(Grid.class, "cellShape").set(catalogGrid,
                    new Area(new Rectangle(0, 0, catalogGrid.getSize(), catalogGrid.getSize())));
            field(Zone.class, "grid").set(detached, catalogGrid);
            installTokens(detached, detachedTokens);
            for (var entry : mapMasks.entrySet()) {
                // Zone.getMaskTopology returns its mutable Area. Adding to an empty Area would run
                // another geometry union. Assign the already bounded native copy directly to avoid
                // changing contours/precision or publishing an event from Zone.updateMaskTopology.
                field(Zone.class, zoneMaskField(entry.getKey())).set(detached, entry.getValue());
            }
            var detachedActor = detached.getToken(GUID.valueOf(actor.getId().toString()));
            require(detachedActor != null, "geometry_error");
            return new NativePathSnapshot(detached, actorFootprint, detachedActor.getId(), ignored,
                    policy.getMovementMetric(), vbl, start, goal == null ? start.x : goal.x,
                    goal == null ? start.y : goal.y);
        } catch (Unavailable failure) {
            throw failure;
        } catch (ReflectiveOperationException | CloneNotSupportedException | SecurityException failure) {
            throw new Unavailable("unsupported_geometry");
        } catch (RuntimeException failure) {
            throw new Unavailable("geometry_error");
        }
    }

    private record CapturedToken(Token token, TokenFootprint footprint) { }

    private static XStream tokenFactory() {
        var factory = new XStream();
        factory.allowTypes(new Class<?>[]{Token.class});
        return factory;
    }

    @SuppressWarnings("unchecked")
    private static void installTokens(Zone detached, List<CapturedToken> tokens) throws ReflectiveOperationException {
        // Install only into the empty synthetic zone. Zone.putToken would publish a global event.
        var index = (Map<GUID, Token>) field(Zone.class, "tokenMap").get(detached);
        var ordered = (List<Token>) field(Zone.class, "tokenOrderedList").get(detached);
        require(index.isEmpty() && ordered.isEmpty(), "geometry_error");
        for (var entry : tokens) {
            var token = entry.token();
            token.setFootprint(detached.getGrid(), entry.footprint());
            index.put(token.getId(), token);
            ordered.add(token);
        }
    }

    private static void copyTransform(Token scalars, Token copy) {
        require(scalars.getWidth() > 0 && within(scalars.getWidth(), MAX_LOCAL_COORDINATE)
                && scalars.getHeight() > 0 && within(scalars.getHeight(), MAX_LOCAL_COORDINATE)
                && scalars.getScaleX() > 0 && within(scalars.getScaleX(), MAX_FOOTPRINT_OFFSET)
                && scalars.getScaleY() > 0 && within(scalars.getScaleY(), MAX_FOOTPRINT_OFFSET)
                && scalars.getSizeScale() > 0 && within(scalars.getSizeScale(), MAX_FOOTPRINT_OFFSET)
                && within(scalars.getAnchorX(), MAX_LOCAL_COORDINATE)
                && within(scalars.getAnchorY(), MAX_LOCAL_COORDINATE), "invalid_geometry");
        // Width and height getters already select effective dimensions, even for iso-flipped tokens.
        copy.setIsFlippedIso(scalars.getIsFlippedIso());
        copy.setWidth(scalars.getWidth());
        copy.setHeight(scalars.getHeight());
        copy.setScaleX(scalars.getScaleX());
        copy.setScaleY(scalars.getScaleY());
        copy.setSizeScale(scalars.getSizeScale());
        copy.setAnchor(scalars.getAnchorX(), scalars.getAnchorY());
        copy.setFlippedX(scalars.isFlippedX());
        copy.setFlippedY(scalars.isFlippedY());
        copy.setShape(scalars.getShape());
        if (scalars.hasFacing()) {
            // Token.setFacing normalizes by repeated subtraction. Reject corrupt native facing values
            // before invoking it, since normal MapTool setters only store angles in this range.
            int facing = scalars.getFacing();
            require(facing >= -179 && facing <= 180, "invalid_geometry");
            copy.setFacing(facing);
        }
    }

    private static Set<Token.TerrainModifierOperation> copyIgnored(Token actor) throws ReflectiveOperationException {
        // getTerrainModifiersIgnored inserts NONE into a shared mutable set when empty.
        var raw = (Set<?>) field(Token.class, "terrainModifiersIgnored").get(actor);
        require(raw != null, "invalid_geometry");
        require(raw.size() <= Token.TerrainModifierOperation.values().length, "invalid_geometry");
        if (raw.isEmpty()) return Set.of(Token.TerrainModifierOperation.NONE);
        var ignored = EnumSet.noneOf(Token.TerrainModifierOperation.class);
        for (var item : raw) {
            require(item instanceof Token.TerrainModifierOperation, "invalid_geometry");
            ignored.add((Token.TerrainModifierOperation) item);
        }
        return Set.copyOf(ignored);
    }

    private static TokenFootprint copyFootprint(TokenFootprint source, Map<String, TokenFootprint> copies)
            throws ReflectiveOperationException {
        require(source != null && source.getClass() == TokenFootprint.class && source.getId() != null
                && source.getScale() > 0 && within(source.getScale(), MAX_FOOTPRINT_OFFSET), "unsupported_geometry");
        // The native DTO preserves raw square offsets and scale but omits offset translators.
        // Inspect the bounded raw set before any method materializes occupied cells.
        var translators = (List<?>) field(TokenFootprint.class, "translatorList").get(source);
        require(translators != null && translators.isEmpty(), "unsupported_geometry");
        var offsets = (Set<?>) field(TokenFootprint.class, "cellSet").get(source);
        require(offsets != null, "invalid_geometry");
        limit(offsets.size() <= MAX_FOOTPRINT_CELLS, "footprint_cells");
        for (var offset : offsets) {
            require(offset instanceof Point, "invalid_geometry");
            var point = (Point) offset;
            require(within(point.x, MAX_FOOTPRINT_OFFSET) && within(point.y, MAX_FOOTPRINT_OFFSET), "invalid_geometry");
        }
        var originalCells = source.getOccupiedCells(new CellPoint(0, 0));
        limit(originalCells.size() <= MAX_FOOTPRINT_CELLS, "footprint_cells");
        require(originalCells.contains(new CellPoint(0, 0)), "invalid_geometry");
        var dto = source.toDto();
        var id = source.getId().toString();
        var copied = copies.get(id);
        if (copied == null) {
            copied = TokenFootprint.fromDto(dto);
            copies.put(id, copied);
        }
        require(copied.getScale() == source.getScale()
                && copied.getOccupiedCells(new CellPoint(0, 0)).equals(originalCells), "geometry_error");
        return copied;
    }

    private static WallTopologyDto copyWalls(WallTopology walls, Grid grid) throws ReflectiveOperationException {
        require(walls != null, "invalid_geometry");
        // The serializer walks the separate vertex index, not the graph stream.
        var vertexIndex = (Map<?, ?>) field(WallTopology.class, "verticesById").get(walls);
        require(vertexIndex != null, "invalid_geometry");
        limit(vertexIndex.size() <= MAX_VERTICES, "wall_vertices");
        try (var vertices = walls.getVertices(); var edges = walls.getWalls()) {
            var vertexList = vertices.limit(MAX_VERTICES + 1L).toList();
            var wallList = edges.limit(MAX_WALLS + 1L).toList();
            limit(vertexList.size() <= MAX_VERTICES, "wall_vertices");
            limit(wallList.size() <= MAX_WALLS, "walls");
            require(vertexList.size() == vertexIndex.size(), "invalid_geometry");
            var ids = new HashSet<String>();
            for (var vertex : vertexList) {
                require(vertex != null && vertex.id() != null && vertex.position() != null
                        && worldWithin(vertex.position().getX(), vertex.position().getY(), grid)
                        && ids.add(vertex.id().toString()), "invalid_geometry");
            }
            for (var wall : wallList) {
                require(wall != null && wall.from() != null && wall.to() != null && wall.data() != null
                        && ids.contains(wall.from().toString()) && ids.contains(wall.to().toString()), "invalid_geometry");
            }
            var dto = walls.toDto();
            require(dto.getVerticesCount() == vertexList.size() && dto.getWallsCount() == wallList.size(),
                    "geometry_error");
            return dto;
        }
    }

    private static final class MaskScan {
        private int scanned;

        Area copy(Area source, Grid grid, int maxSegments) {
            int segments = 0;
            var path = source.getPathIterator(null);
            var coords = new double[6];
            while (!path.isDone()) {
                limit(++scanned <= MAX_SOURCE_SEGMENTS, "snapshot_mask_segments");
                limit(++segments <= maxSegments, "input_mask_segments");
                switch (path.currentSegment(coords)) {
                    case PathIterator.SEG_MOVETO, PathIterator.SEG_LINETO -> require(grid == null
                            ? within(coords[0], MAX_LOCAL_COORDINATE) && within(coords[1], MAX_LOCAL_COORDINATE)
                            : worldWithin(coords[0], coords[1], grid), "invalid_geometry");
                    case PathIterator.SEG_CLOSE -> { }
                    default -> throw new Unavailable("unsupported_geometry");
                }
                path.next();
            }
            // Native Area copies preserve the original curves, including exact double coordinates
            // and winding. Its public mutators operate on the receiver independently of the source.
            return new Area(source);
        }
    }

    private static CellPoint anchor(Token token, Grid grid) {
        require(worldWithin(token.getX(), token.getY(), grid), "invalid_geometry");
        var cell = grid.convert(new ZonePoint(token.getX(), token.getY()));
        require(within(cell.x, MAX_CELL) && within(cell.y, MAX_CELL), "invalid_geometry");
        return cell;
    }

    private static String zoneMaskField(Zone.TopologyType type) {
        // Pinned Zone.getMaskTopology implementation. These assignments target only the new zone.
        return switch (type) {
            case WALL_VBL -> "topology";
            case HILL_VBL -> "hillVbl";
            case PIT_VBL -> "pitVbl";
            case COVER_VBL -> "coverVbl";
            case MBL -> "topologyTerrain";
        };
    }

    private static Field field(Class<?> type, String name) throws ReflectiveOperationException {
        var field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static boolean within(double value, double bound) {
        return Double.isFinite(value) && Math.abs(value) <= bound;
    }

    private static boolean worldWithin(double x, double y, Grid grid) {
        return within((x - grid.getOffsetX()) / grid.getSize(), MAX_CELL)
                && within((y - grid.getOffsetY()) / grid.getSize(), MAX_CELL);
    }

    private static void require(boolean condition, String status) {
        if (!condition) throw new Unavailable(status);
    }

    private static void limit(boolean condition, String resource) {
        if (!condition) throw new Unavailable("work_limit", resource);
    }
}
