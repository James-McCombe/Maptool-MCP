// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.*;
import java.awt.Rectangle;
import java.util.*;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.walker.WalkerMetric;
import net.rptools.maptool.model.*;
import net.rptools.maptool.server.ServerPolicy;

/** Bounded geometric measurements over one native map, on the model thread. */
final class NativeDistances {
    private static final int MAX_COORDINATE = 1_000_000;
    private static final int MAX_CANDIDATES = 4096;
    private static final int MAX_CELL_PAIRS = 262_144;
    private static final int MAX_NAME_LENGTH = 256;

    private NativeDistances() {}

    record Endpoint(Map<String, Object> value, Token token, int x, int y, boolean cell) {}

    record Region(double minX, double minY, double maxX, double maxY) {
        static Region from(Rectangle rect) {
            return new Region(rect.getMinX(), rect.getMinY(), rect.getMaxX(), rect.getMaxY());
        }

        static Region point(double x, double y) { return new Region(x, y, x, y); }

        double centerX() { return (minX + maxX) / 2; }

        double centerY() { return (minY + maxY) / 2; }

        double gap(Region other) {
            double x = Math.max(0, Math.max(minX - other.maxX, other.minX - maxX));
            double y = Math.max(0, Math.max(minY - other.maxY, other.minY - maxY));
            return Math.hypot(x, y);
        }
    }

    record Location(String status, Set<CellPoint> cells, Region region) {
        static Location unavailable(String status) { return new Location(status, Set.of(), null); }

        static Location cells(Set<CellPoint> cells) { return new Location("available", cells, null); }

        static Location region(Region region) { return new Location("available", Set.of(), region); }
    }

    private record Context(Zone zone, String metric, String gridType, WalkerMetric walkerMetric,
                           String gridMetric, Double units, String status) {}

    private record Measurement(String status, Double cells, Double distance) {
        static Measurement unavailable(String status) { return new Measurement(status, null, null); }
    }

    private static final class Budget {
        private long remaining = MAX_CELL_PAIRS;

        boolean spend(long count) {
            if (count > remaining) return false;
            remaining -= count;
            return true;
        }
    }

    static Map<String, Object> distance(MapToolClient client, Campaign campaign, Zone zone,
                                        JsonObject request) {
        var from = endpoint(zone, request.get("from"));
        var to = endpoint(zone, request.get("to"));
        var context = context(client, zone, metric(request));
        Measurement measurement;
        if (!context.status().equals("available")) {
            measurement = Measurement.unavailable(context.status());
        } else {
            measurement = measure(context, locate(context, from), locate(context, to), new Budget());
        }
        var result = resultContext(campaign, context);
        result.put("from", from.value());
        result.put("to", to.value());
        result.put("status", measurement.status());
        result.put("cells", measurement.cells());
        result.put("distance", measurement.distance());
        return result;
    }

    static Map<String, Object> findTokens(MapToolClient client, Campaign campaign, Zone zone,
                                          JsonObject request) {
        boolean rectangular = request.has("rectangle");
        Endpoint origin = null;
        Region area = null;
        double radius = 0;
        String metric;
        if (rectangular) {
            if (request.has("origin") || request.has("radius") || request.has("metric"))
                throw new IllegalArgumentException("Rectangle and radius queries are exclusive");
            area = rectangle(request.get("rectangle"));
            metric = "rectangle";
        } else {
            origin = endpoint(zone, request.get("origin"));
            radius = nonnegativeNumber(request.get("radius"));
            metric = metric(request);
        }
        var layer = request.has("layer") ? Zone.Layer.valueOf(NativeAdapter.requireString(request, "layer")) : null;
        Boolean visible = request.has("visible") ? bool(request.get("visible")) : null;
        boolean details = request.has("includeDetails") && bool(request.get("includeDetails"));
        int limit = request.has("limit") ? integer(request.get("limit"), 1, 50) : 20;

        var context = context(client, zone, metric);
        var result = resultContext(campaign, context);
        if (!context.status().equals("available")) return emptySearch(result, context.status());
        Location originLocation = rectangular ? Location.region(area) : locate(context, origin);
        if (!originLocation.status().equals("available")) return emptySearch(result, originLocation.status());

        if (zone.getTokenCount() > MAX_CANDIDATES) return emptySearch(result, "work_limit");
        var candidates = zone.getAllTokens();
        var budget = new Budget();
        var matches = new ArrayList<Match>();
        int unavailable = 0;
        for (var token : candidates) {
            if (layer != null && token.getLayer() != layer || visible != null && token.isVisible() != visible
                    || !rectangular && origin.token() == token) continue;
            var location = locate(context, new Endpoint(null, token, 0, 0, false));
            if (!location.status().equals("available")) {
                unavailable++;
                continue;
            }
            if (rectangular) {
                if (originLocation.region().gap(location.region()) == 0) matches.add(new Match(token, null));
            } else {
                var distance = measure(context, originLocation, location, budget);
                if (distance.status().equals("work_limit")) return emptySearch(result, "work_limit");
                if (!distance.status().equals("available")) {
                    unavailable++;
                } else if (distance.distance() <= radius) {
                    matches.add(new Match(token, distance.distance()));
                }
            }
        }
        Comparator<Match> byId = Comparator.comparing(match -> match.token().getId().toString());
        matches.sort(rectangular ? byId : Comparator.comparingDouble((Match match) -> match.distance()).thenComparing(byId));
        result.put("status", "available");
        result.put("matched", matches.size());
        result.put("unavailable", unavailable);
        result.put("truncated", matches.size() > limit);
        result.put("tokens", matches.stream().limit(limit).map(match -> matchResult(match, details)).toList());
        return result;
    }

    private record Match(Token token, Double distance) {}

    private static Map<String, Object> matchResult(Match match, boolean details) {
        var token = match.token();
        String name = Objects.toString(token.getName(), "");
        if (name.codePointCount(0, name.length()) > MAX_NAME_LENGTH)
            name = name.substring(0, name.offsetByCodePoints(0, MAX_NAME_LENGTH));
        var result = new LinkedHashMap<String, Object>();
        result.put("tokenId", token.getId().toString());
        result.put("name", name);
        result.put("distance", match.distance());
        if (details) {
            result.put("x", token.getX());
            result.put("y", token.getY());
            result.put("layer", token.getLayer().name());
            result.put("visible", token.isVisible());
        }
        return result;
    }

    private static Map<String, Object> emptySearch(Map<String, Object> result, String status) {
        result.put("status", status);
        result.put("matched", 0);
        result.put("unavailable", 0);
        result.put("truncated", false);
        result.put("tokens", List.of());
        return result;
    }

    private static Context context(MapToolClient client, Zone zone, String metric) {
        var grid = zone.getGrid();
        var type = NativeSpatial.gridType(grid);
        double units = zone.getUnitsPerCell();
        Double scale = Double.isFinite(units) ? units : null;
        boolean gridMetric = metric.equals("grid");
        String status = "available";
        String metricName = null;
        WalkerMetric walker = null;
        if (!NativeSpatial.supportsOccupiedCells(grid) && !type.equals("gridless")) {
            status = "unsupported_grid";
        } else if (gridMetric && type.equals("gridless")) {
            status = "gridless";
        } else if (!NativeSpatial.validGridGeometry(grid)) {
            status = "invalid_geometry";
        } else if (!metric.equals("rectangle") && (scale == null || scale <= 0)) {
            status = "invalid_scale";
        } else if (gridMetric) {
            if (grid.isHex()) {
                metricName = "hex";
            } else {
                var policy = serverPolicy(client);
                if (policy != null) walker = policy.getMovementMetric();
                if (walker == null) status = "missing_policy";
                else metricName = walker.name();
            }
        }
        return new Context(zone, metric, type, walker, metricName, scale, status);
    }

    static ServerPolicy serverPolicy(MapToolClient client) {
        try {
            // The pinned client copies its policy. Before synchronization that field can
            // be null and the copy constructor throws. Preserve explicit missing policy.
            return client.getServerPolicy();
        } catch (NullPointerException absentPolicy) {
            return null;
        }
    }

    static Location locateCenter(Zone zone, Endpoint endpoint) {
        return locate(new Context(zone, "center", NativeSpatial.gridType(zone.getGrid()),
                null, null, null, "available"), endpoint);
    }

    private static Map<String, Object> resultContext(Campaign campaign, Context context) {
        var result = new LinkedHashMap<String, Object>();
        result.put("campaignId", campaign.getId().toString());
        result.put("mapId", context.zone().getId().toString());
        result.put("metric", context.metric());
        result.put("gridType", context.gridType());
        result.put("gridMetric", context.gridMetric());
        result.put("unitsPerCell", context.units());
        return result;
    }

    private static Location locate(Context context, Endpoint endpoint) {
        boolean gridMetric = context.metric().equals("grid");
        var grid = context.zone().getGrid();
        if (endpoint.token() != null) {
            var geometry = NativeSpatial.tokenGeometry(context.zone(), endpoint.token());
            if (!gridMetric) return geometry.bounds() == null ? Location.unavailable(geometry.boundsStatus())
                    : Location.region(Region.from(geometry.bounds()));
            if (!geometry.cellsStatus().equals("available")) return Location.unavailable(geometry.cellsStatus());
            // Native cell-distance arithmetic is int-based, even in hex coordinates.
            if (geometry.occupied().stream().anyMatch(cell -> !boundedCell(cell)))
                return Location.unavailable("invalid_geometry");
            return Location.cells(geometry.occupied());
        }
        if (!gridMetric && !endpoint.cell()) return Location.region(Region.point(endpoint.x(), endpoint.y()));
        if (context.gridType().equals("gridless")) return Location.unavailable("gridless");
        CellPoint cell;
        if (endpoint.cell()) {
            cell = new CellPoint(endpoint.x(), endpoint.y());
        } else {
            if (!NativeSpatial.safeRelativePosition(grid, endpoint.x(), endpoint.y()))
                return Location.unavailable("invalid_geometry");
            cell = grid.convert(new ZonePoint(endpoint.x(), endpoint.y()));
        }
        if (!boundedCell(cell) || !NativeSpatial.safeCellPosition(grid, cell))
            return Location.unavailable("invalid_geometry");
        if (gridMetric) return Location.cells(Set.of(cell));
        var center = grid.getCellCenter(cell);
        if (!Double.isFinite(center.x) || !Double.isFinite(center.y)) return Location.unavailable("invalid_geometry");
        return Location.region(Region.point(center.x, center.y));
    }

    private static boolean boundedCell(CellPoint cell) {
        return Math.abs((long) cell.x) <= MAX_COORDINATE && Math.abs((long) cell.y) <= MAX_COORDINATE;
    }

    private static Measurement measure(Context context, Location from, Location to, Budget budget) {
        if (!from.status().equals("available")) return Measurement.unavailable(from.status());
        if (!to.status().equals("available")) return Measurement.unavailable(to.status());
        var grid = context.zone().getGrid();
        Double cells = null;
        double distance;
        if (context.metric().equals("grid")) {
            if (!budget.spend((long) from.cells().size() * to.cells().size()))
                return Measurement.unavailable("work_limit");
            double minimum = Double.POSITIVE_INFINITY;
            for (var source : from.cells()) {
                for (var target : to.cells()) {
                    minimum = Math.min(minimum, grid.cellDistance(source, target, context.walkerMetric()));
                }
            }
            if (!Double.isFinite(minimum) || minimum < 0) return Measurement.unavailable("invalid_geometry");
            cells = minimum;
            distance = minimum * context.units();
        } else {
            var a = from.region();
            var b = to.region();
            double pixels = context.metric().equals("center") ? Math.hypot(a.centerX() - b.centerX(), a.centerY() - b.centerY())
                    : a.gap(b);
            distance = pixels / grid.getSize() * context.units();
        }
        if (!Double.isFinite(distance)) return Measurement.unavailable("invalid_scale");
        return new Measurement("available", cells, distance);
    }

    static Endpoint endpoint(Zone zone, JsonElement value) {
        if (value == null || !value.isJsonObject()) throw new IllegalArgumentException("Invalid endpoint");
        var fields = value.getAsJsonObject();
        if (fields.keySet().equals(Set.of("tokenId"))) {
            String id = NativeAdapter.requireString(fields, "tokenId");
            var token = zone.getToken(GUID.valueOf(id));
            if (token == null || !token.getId().toString().equals(id)) throw new IllegalArgumentException("Unknown token");
            return new Endpoint(Map.of("tokenId", id), token, 0, 0, false);
        }
        boolean cell = fields.keySet().equals(Set.of("cellX", "cellY"));
        if (!cell && !fields.keySet().equals(Set.of("x", "y"))) throw new IllegalArgumentException("Invalid endpoint");
        String xKey = cell ? "cellX" : "x";
        String yKey = cell ? "cellY" : "y";
        int x = coordinate(fields.get(xKey));
        int y = coordinate(fields.get(yKey));
        return new Endpoint(Map.of(xKey, x, yKey, y), null, x, y, cell);
    }

    private static Region rectangle(JsonElement value) {
        if (value == null || !value.isJsonObject()) throw new IllegalArgumentException("Invalid rectangle");
        var fields = value.getAsJsonObject();
        if (!fields.keySet().equals(Set.of("x", "y", "width", "height")))
            throw new IllegalArgumentException("Invalid rectangle");
        int x = coordinate(fields.get("x"));
        int y = coordinate(fields.get("y"));
        int width = integer(fields.get("width"), 1, MAX_COORDINATE);
        int height = integer(fields.get("height"), 1, MAX_COORDINATE);
        return new Region(x, y, (double) x + width, (double) y + height);
    }

    private static String metric(JsonObject fields) {
        String metric = fields.has("metric") ? NativeAdapter.requireString(fields, "metric") : "grid";
        if (!Set.of("grid", "center", "bounds").contains(metric)) throw new IllegalArgumentException("Invalid metric");
        return metric;
    }

    private static int coordinate(JsonElement value) {
        return integer(value, -MAX_COORDINATE, MAX_COORDINATE);
    }

    private static int integer(JsonElement value, int min, int max) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
            throw new IllegalArgumentException("Invalid integer");
        try {
            int number = value.getAsBigDecimal().intValueExact();
            if (number < min || number > max) throw new IllegalArgumentException("Integer outside query limits");
            return number;
        } catch (ArithmeticException error) {
            throw new IllegalArgumentException("Invalid integer", error);
        }
    }

    private static double nonnegativeNumber(JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
            throw new IllegalArgumentException("Invalid radius");
        double number = value.getAsDouble();
        if (!Double.isFinite(number) || number < 0) throw new IllegalArgumentException("Invalid radius");
        return number;
    }

    private static boolean bool(JsonElement value) {
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean())
            throw new IllegalArgumentException("Invalid boolean");
        return value.getAsBoolean();
    }
}
