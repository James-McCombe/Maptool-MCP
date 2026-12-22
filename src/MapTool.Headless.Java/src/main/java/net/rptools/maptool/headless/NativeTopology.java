// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.Shape;
import java.awt.geom.Area;
import java.awt.geom.PathIterator;
import java.util.*;
import net.rptools.lib.GeometryUtil;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.topology.MaskTopology;
import net.rptools.maptool.model.topology.VisibilityType;
import net.rptools.maptool.model.topology.Wall;
import org.locationtech.jts.algorithm.ConvexHull;
import org.locationtech.jts.geom.*;

/** Read-only GM topology contacts on one map. The result concerns geometry, not legal movement. */
final class NativeTopology {
    private static final int MAX_TOKENS = 4096;
    private static final int MAX_WALLS = 4096;
    static final int MAX_PATH_SEGMENTS = 16_384;
    static final int MAX_UNION_PAIRS = 32_768;
    private static final int MAX_CONTACTS = 64;
    // GeometryUtil flattens paths at 1e-10 and uses a precision scale of 1e10 before
    // its final reduction. This range leaves headroom for that intermediate arithmetic.
    private static final double MAX_GEOMETRY_COORDINATE = 100_000_000;
    static final double NATIVE_FLATNESS = 1e-10;

    private NativeTopology() {}

    enum WorkLimitReason {
        TOKEN_COUNT, WALL_COUNT, MAP_PATH, TOKEN_PATH, TRANSFORMED_PATH, UNION_PAIRS, UNION_PATH,
        VISION_EXTENT, VISION_PATH, NODING_POINTS, VISIBLE_PATH
    }

    static final class WorkLimit extends RuntimeException {
        private final WorkLimitReason reason;
        private final Zone.TopologyType type;
        private final long limit;
        private final long attempted;

        // Historical fog and light catalogue limits keep their existing status-only contract.
        WorkLimit() {
            this(null, null, 0, 0);
        }

        WorkLimit(WorkLimitReason reason, Zone.TopologyType type, long limit, long attempted) {
            this.reason = reason;
            this.type = type;
            this.limit = limit;
            this.attempted = attempted;
        }

        Map<String, Object> detail() {
            var result = new LinkedHashMap<String, Object>();
            result.put("reason", reason.name().toLowerCase(Locale.ROOT));
            result.put("topologyType", type == null ? null : type.name());
            result.put("limit", limit);
            result.put("attempted", attempted);
            return result;
        }
    }
    static final class InvalidGeometry extends RuntimeException {}

    record PathComplexity(int rings, int edges) {}

    static final class Budget {
        private int segmentsRemaining = MAX_PATH_SEGMENTS;
        private long unionPairsRemaining = MAX_UNION_PAIRS;

        PathComplexity checkPath(PathIterator path) {
            return checkPath(path, null, null);
        }

        private PathComplexity checkPath(PathIterator path, WorkLimitReason reason, Zone.TopologyType type) {
            int rings = 0;
            int edges = 0;
            var coordinates = new double[6];
            while (!path.isDone()) {
                if (--segmentsRemaining < 0)
                    throw new WorkLimit(reason, type, MAX_PATH_SEGMENTS, MAX_PATH_SEGMENTS - segmentsRemaining);
                int kind = path.currentSegment(coordinates);
                if (kind == PathIterator.SEG_MOVETO) rings++;
                // Weight curves by polynomial degree to also bound intersections
                // of original curved edges, even where flattening is very coarse.
                edges += switch (kind) {
                    case PathIterator.SEG_MOVETO -> 0;
                    case PathIterator.SEG_LINETO, PathIterator.SEG_CLOSE -> 1;
                    case PathIterator.SEG_QUADTO -> 2;
                    case PathIterator.SEG_CUBICTO -> 3;
                    default -> throw new InvalidGeometry();
                };
                int length = switch (kind) {
                    case PathIterator.SEG_MOVETO, PathIterator.SEG_LINETO -> 2;
                    case PathIterator.SEG_QUADTO -> 4;
                    case PathIterator.SEG_CUBICTO -> 6;
                    case PathIterator.SEG_CLOSE -> 0;
                    default -> throw new InvalidGeometry();
                };
                for (int index = 0; index < length; index++) {
                    if (!validCoordinate(coordinates[index])) throw new InvalidGeometry();
                }
                path.next();
            }
            return new PathComplexity(rings, edges);
        }

        PathComplexity checkArea(Shape area, WorkLimitReason reason, Zone.TopologyType type) {
            var raw = checkPath(area.getPathIterator(null), reason, type);
            var flattened = checkPath(area.getPathIterator(null, NATIVE_FLATNESS), reason, type);
            return new PathComplexity(flattened.rings(), Math.max(raw.edges(), flattened.edges()));
        }

        long addUnionInput(long previousEdges, int nextEdges, Zone.TopologyType type) {
            // Pairwise Area.add() can produce a quadratic number of new boundary
            // segments (e.g., intersecting stripes). Reserve worst-case cross-area
            // intersections across all input areas before attempting the union.
            unionPairsRemaining -= previousEdges * nextEdges;
            if (unionPairsRemaining < 0)
                throw new WorkLimit(WorkLimitReason.UNION_PAIRS, type, MAX_UNION_PAIRS,
                        MAX_UNION_PAIRS - unionPairsRemaining);
            return previousEdges + nextEdges;
        }
    }

    static Map<String, Object> checkSegment(MapToolClient client, Campaign campaign, Zone zone,
                                            JsonObject request) {
        var from = NativeDistances.endpoint(zone, request.get("from"));
        var to = NativeDistances.endpoint(zone, request.get("to"));
        String mode = request.has("mode") ? NativeAdapter.requireString(request, "mode") : "line";
        if (!Set.of("line", "sweep").contains(mode) || mode.equals("sweep") && from.token() == null)
            throw new IllegalArgumentException("Invalid segment mode or sweep source");

        var grid = zone.getGrid();
        var type = NativeSpatial.gridType(grid);
        var result = NativeSpatial.mapContext(campaign, zone);
        result.put("from", from.value());
        result.put("to", to.value());
        result.put("mode", mode);
        result.put("gridType", type);
        result.put("start", null);
        result.put("end", null);
        result.put("geometryBounds", null);
        result.put("excludedTokenId", from.token() == null ? null : from.token().getId().toString());
        result.put("vblBlocksMovement", null);
        result.put("blocked", null);
        result.put("maskContacts", List.of());
        result.put("wallContactCount", 0);
        result.put("wallContactsTruncated", false);
        result.put("wallContacts", List.of());
        result.put("terrainHintCount", 0);
        result.put("terrainUnavailable", 0);
        result.put("terrainHintsTruncated", false);
        result.put("terrainHints", List.of());

        if (!NativeSpatial.supportsOccupiedCells(grid) && !type.equals("gridless"))
            return status(result, "unsupported_grid");
        if (!NativeSpatial.validGridGeometry(grid)) return status(result, "invalid_geometry");

        var start = NativeDistances.locateCenter(zone, from);
        var end = NativeDistances.locateCenter(zone, to);
        if (!start.status().equals("available")) return status(result, start.status());
        if (!end.status().equals("available")) return status(result, end.status());
        var policy = NativeDistances.serverPolicy(client);
        if (policy == null) return status(result, "missing_policy");
        boolean vbl = policy.getVblBlocksMove();
        result.put("vblBlocksMovement", vbl);

        try {
            var factory = GeometryUtil.getGeometryFactory();
            var source = point(start.region().centerX(), start.region().centerY());
            var destination = point(end.region().centerX(), end.region().centerY());
            Geometry shape = mode.equals("sweep") ? sweep(factory, start.region(), source, destination)
                    : line(factory, source, destination);
            result.put("start", pointResult(source));
            result.put("end", pointResult(destination));
            var envelope = shape.getEnvelopeInternal();
            result.put("geometryBounds", Map.of("x", envelope.getMinX(), "y", envelope.getMinY(),
                    "width", envelope.getWidth(), "height", envelope.getHeight()));

            // The native token accessor copies its list. The wall accessor is a stream
            // over the graph's edges, so stop reading it once the work limit is known.
            int tokenCount = zone.getTokenCount();
            if (tokenCount > MAX_TOKENS)
                throw new WorkLimit(WorkLimitReason.TOKEN_COUNT, null, MAX_TOKENS, tokenCount);
            var walls = zone.getWalls();
            var wallList = walls.getWalls().limit(MAX_WALLS + 1L).toList();
            if (wallList.size() > MAX_WALLS)
                throw new WorkLimit(WorkLimitReason.WALL_COUNT, null, MAX_WALLS, wallList.size());
            var tokens = zone.getAllTokens();
            var wallContacts = new ArrayList<Map<String, Object>>();
            boolean blocked = false;
            for (var wall : wallList) {
                var segment = walls.asLineSegment(wall);
                var a = point(segment.p0.x, segment.p0.y);
                var b = point(segment.p1.x, segment.p1.y);
                if (a.equals2D(b)) throw new InvalidGeometry();
                if (shape.intersects(line(factory, a, b))) {
                    var data = wall.data();
                    boolean movement = switch (data.movementModifier()) {
                        case ForceBoth -> true;
                        case Disabled -> false;
                    };
                    blocked |= movement;
                    wallContacts.add(Map.of("fromId", wall.from().toString(), "toId", wall.to().toString(),
                            "from", pointResult(a), "to", pointResult(b), "direction", data.direction().name(),
                            "movementModifier", data.movementModifier().name(),
                            "sightModifier", data.directionModifier(VisibilityType.Sight).name(),
                            "lightModifier", data.directionModifier(VisibilityType.Light).name(),
                            "auraModifier", data.directionModifier(VisibilityType.Aura).name()));
                }
            }
            wallContacts.sort(Comparator.comparing((Map<String, Object> wall) -> !wall.get("movementModifier").equals("ForceBoth"))
                    .thenComparing(wall -> (String) wall.get("fromId"))
                    .thenComparing(wall -> (String) wall.get("toId")));

            Set<Zone.TopologyType> contactedTypes;
            try {
                var budget = new Budget();
                contactedTypes = EnumSet.noneOf(Zone.TopologyType.class);
                for (var maskType : Zone.TopologyType.values()) {
                    if (touchesMask(zone, tokens, from.token(), maskType, shape, budget))
                        contactedTypes.add(maskType);
                }
            } catch (WorkLimit original) {
                try {
                    contactedTypes = EnumSet.noneOf(Zone.TopologyType.class);
                    for (var mask : localizedMaskPolygons(zone, tokens, from.token(), envelope, false, new Budget())) {
                        if (shape.intersects(mask.getPolygon())) contactedTypes.add(mask.getType());
                    }
                } catch (RuntimeException unavailable) {
                    // The bounded retry could not establish a complete result. Preserve
                    // the original failure and its diagnostic, never partial contacts.
                    throw original;
                }
            }
            var maskContacts = new ArrayList<Map<String, Object>>();
            for (var maskType : Zone.TopologyType.values()) {
                if (contactedTypes.contains(maskType)) {
                    boolean movement = vbl || maskType == Zone.TopologyType.MBL;
                    blocked |= movement;
                    maskContacts.add(Map.of("type", maskType.name(), "blocksMovement", movement));
                }
            }

            var terrain = new ArrayList<Map<String, Object>>();
            int terrainUnavailable = 0;
            for (var token : tokens) {
                // Older native tokens can normalize scalar terrain fields in this getter.
                // The shallow clone protects the original; this inspection does not edit
                // any shared areas, properties, footprints or collections.
                var detached = token.clone();
                if (detached == null) throw new InvalidGeometry();
                var operation = detached.getTerrainModifierOperation();
                if (operation == Token.TerrainModifierOperation.NONE) continue;
                var bounds = NativeSpatial.tokenGeometry(zone, token).bounds();
                if (bounds == null || !validCoordinate(bounds.getMinX()) || !validCoordinate(bounds.getMaxX())
                        || !validCoordinate(bounds.getMinY()) || !validCoordinate(bounds.getMaxY())) {
                    terrainUnavailable++;
                    continue;
                }
                var area = factory.toGeometry(new Envelope(bounds.getMinX(), bounds.getMaxX(),
                        bounds.getMinY(), bounds.getMaxY()));
                if (!shape.intersects(area)) continue;
                Double value = switch (operation) {
                    case ADD, MULTIPLY -> detached.getTerrainModifier();
                    case BLOCK, FREE -> null;
                    case NONE -> throw new IllegalStateException();
                };
                if (value != null && !Double.isFinite(value)) {
                    terrainUnavailable++;
                    continue;
                }
                var hint = new LinkedHashMap<String, Object>();
                hint.put("tokenId", token.getId().toString());
                hint.put("operation", operation.name());
                hint.put("value", value);
                terrain.add(hint);
            }
            terrain.sort(Comparator.comparing(hint -> (String) hint.get("tokenId")));

            result.put("blocked", blocked);
            result.put("maskContacts", maskContacts);
            result.put("wallContactCount", wallContacts.size());
            result.put("wallContactsTruncated", wallContacts.size() > MAX_CONTACTS);
            result.put("wallContacts", wallContacts.stream().limit(MAX_CONTACTS).toList());
            result.put("terrainHintCount", terrain.size());
            result.put("terrainUnavailable", terrainUnavailable);
            result.put("terrainHintsTruncated", terrain.size() > MAX_CONTACTS);
            result.put("terrainHints", terrain.stream().limit(MAX_CONTACTS).toList());
            return status(result, "available");
        } catch (WorkLimit error) {
            result.put("workLimit", error.detail());
            return status(result, "work_limit");
        } catch (RuntimeException error) {
            // Invalid native topology or geometry conversion cannot establish a clear segment.
            return status(result, "invalid_geometry");
        }
    }

    private static boolean touchesMask(Zone zone, List<Token> tokens, Token actor, Zone.TopologyType type,
                                       Geometry shape, Budget budget) {
        return maskPolygons(zone, tokens, actor, type, budget).stream()
                .anyMatch(mask -> shape.intersects(mask.getPolygon()));
    }

    static List<MaskTopology> maskPolygons(Zone zone, List<Token> tokens, Token actor, Zone.TopologyType type,
                                           Budget budget) {
        var areas = new ArrayList<Area>();
        long edges = 0;
        var mapArea = zone.getMaskTopology(type);
        if (mapArea != null && !mapArea.isEmpty()) {
            edges = budget.addUnionInput(edges, budget.checkArea(mapArea, WorkLimitReason.MAP_PATH, type).edges(), type);
            areas.add(mapArea);
        }
        for (var token : tokens) {
            if (actor == token) continue;
            var mask = token.getMaskTopology(type);
            if (mask == null || mask.isEmpty()) continue;
            // Validate original shape complexity before native transformation. Native
            // TokenUtil scales from stored image dimensions, without fetching the image.
            budget.checkArea(mask, WorkLimitReason.TOKEN_PATH, type);
            var transformed = transformMask(zone, token, type);
            edges = budget.addUnionInput(edges,
                    budget.checkArea(transformed, WorkLimitReason.TRANSFORMED_PATH, type).edges(), type);
            areas.add(transformed);
        }
        return unionMasks(areas, type, budget);
    }

    static Area transformMask(Zone zone, Token token, Zone.TopologyType type) {
        if (token.getWidth() <= 0 || token.getHeight() <= 0
                || token.isSnapToScale() && (!Double.isFinite(token.getSizeScale()) || token.getSizeScale() <= 0)
                || NativeSpatial.tokenGeometry(zone, token).bounds() == null) throw new InvalidGeometry();
        // TokenUtil may normalize the scalar shape of an older token; the shallow
        // clone prevents that write reaching the cached token. Its raw mask is read
        // only and the native transformation produces a new Area.
        var detached = token.clone();
        if (detached == null) throw new InvalidGeometry();
        var transformed = detached.getTransformedMaskTopology(zone, type);
        if (transformed == null || transformed.isEmpty()) throw new InvalidGeometry();
        return transformed;
    }

    static List<MaskTopology> localizedMaskPolygons(Zone zone, List<Token> tokens, Token actor, Envelope query,
                                                    boolean crossType, Budget budget) {
        var selected = NativeMaskSelection.select(zone, tokens, actor, query, crossType);
        var masks = new ArrayList<MaskTopology>();
        for (var type : Zone.TopologyType.values()) {
            var inputs = selected.getOrDefault(type, List.of());
            var areas = new ArrayList<Area>();
            long edges = 0;
            for (var input : inputs) {
                var reason = input.token() ? WorkLimitReason.TRANSFORMED_PATH : WorkLimitReason.MAP_PATH;
                var complexity = budget.checkArea(input.shape(), reason, type);
                if (complexity.rings() != input.rings()) throw new InvalidGeometry();
                edges = budget.addUnionInput(edges, complexity.edges(), type);
                if (input.shape() instanceof Area area) {
                    areas.add(area);
                } else {
                    if (inputs.size() != 1) throw new InvalidGeometry();
                    int rings = budget.checkArea(input.shape(), WorkLimitReason.UNION_PATH, type).rings();
                    if (rings != input.rings()) throw new InvalidGeometry();
                    // The native singleton union performs no geometric union;
                    // MaskTopology.createFromLegacy delegates to these same two
                    // methods. Preserve the selected original contours directly.
                    var part = new ArrayList<MaskTopology>();
                    for (var polygon : GeometryUtil.toJtsPolygons(input.shape()))
                        part.add(MaskTopology.create(type, polygon));
                    masks.addAll(validateMasks(part, rings));
                }
            }
            masks.addAll(unionMasks(areas, type, budget));
        }
        return masks;
    }

    private static List<MaskTopology> unionMasks(List<Area> areas, Zone.TopologyType type, Budget budget) {
        if (areas.isEmpty()) return List.of();

        // Zone.getMasks uses this native copying union and MaskTopology conversion.
        // Group by type to report the contacts, and preflight path complexity before
        // conversion so the native model thread does not attempt an unconstrained query.
        var union = GeometryUtil.union(areas);
        int rings = budget.checkArea(union, WorkLimitReason.UNION_PATH, type).rings();
        var masks = MaskTopology.createFromLegacy(type, union);
        if (union.isEmpty()) throw new InvalidGeometry();
        return validateMasks(masks, rings);
    }

    private static List<MaskTopology> validateMasks(List<MaskTopology> masks, int rings) {
        if (masks.isEmpty()) throw new InvalidGeometry();
        int convertedRings = 0;
        for (var mask : masks) {
            var polygon = mask.getPolygon();
            if (polygon.isEmpty() || !polygon.isValid() || polygon.getArea() <= 0) throw new InvalidGeometry();
            convertedRings += 1 + polygon.getNumInteriorRing();
        }
        // Native precision reduction may intentionally collapse a narrow ring. Such a
        // conversion cannot establish that this geometric query is clear.
        if (convertedRings < rings) throw new InvalidGeometry();
        return masks;
    }

    private static Geometry sweep(GeometryFactory factory, NativeDistances.Region region,
                                  Coordinate source, Coordinate destination) {
        double dx = destination.x - source.x;
        double dy = destination.y - source.y;
        Coordinate[] corners = {
                point(region.minX(), region.minY()), point(region.maxX(), region.minY()),
                point(region.minX(), region.maxY()), point(region.maxX(), region.maxY()),
                point(region.minX() + dx, region.minY() + dy), point(region.maxX() + dx, region.minY() + dy),
                point(region.minX() + dx, region.maxY() + dy), point(region.maxX() + dx, region.maxY() + dy)
        };
        var hull = new ConvexHull(corners, factory).getConvexHull();
        if (hull.isEmpty() || !hull.isValid()) throw new InvalidGeometry();
        return hull;
    }

    private static Geometry line(GeometryFactory factory, Coordinate a, Coordinate b) {
        return a.equals2D(b) ? factory.createPoint(a) : factory.createLineString(new Coordinate[] {a, b});
    }

    static boolean validCoordinate(double number) {
        return Double.isFinite(number) && Math.abs(number) <= MAX_GEOMETRY_COORDINATE;
    }

    private static Coordinate point(double x, double y) {
        if (!validCoordinate(x) || !validCoordinate(y)) throw new InvalidGeometry();
        return new Coordinate(x, y);
    }

    private static Map<String, Double> pointResult(Coordinate coordinate) {
        return Map.of("x", coordinate.x, "y", coordinate.y);
    }

    private static Map<String, Object> status(Map<String, Object> result, String status) {
        result.put("status", status);
        return result;
    }
}
