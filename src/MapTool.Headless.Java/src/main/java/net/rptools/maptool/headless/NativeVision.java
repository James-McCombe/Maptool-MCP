// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.util.*;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.ui.zone.FogUtil;
import net.rptools.maptool.client.ui.zone.vbl.NodedTopology;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.topology.MaskTopology;
import net.rptools.maptool.model.topology.VisibilityType;
import org.locationtech.jts.geom.Envelope;
import static net.rptools.maptool.headless.NativeTopology.WorkLimitReason.*;

/** Stored GM vision facts and a bounded native topology-only token sight point sample. */
final class NativeVision {
    private static final int MAX_ATTACHMENTS = 32;
    private static final int MAX_LIGHT_COMPONENTS = 64;
    private static final int MAX_LIGHT_CATEGORIES = 256;
    private static final int MAX_LIGHT_DEFINITIONS = 4096;
    private static final int MAX_TEXT_LENGTH = 256;
    private static final int MAX_TOKENS = 4096;
    private static final int MAX_NODING_SEGMENTS = 512;
    private static final int MAX_VISION_PIXELS = 1_000_000;

    private NativeVision() {}

    static Map<String, Object> context(MapToolClient client, Campaign campaign, Zone zone, JsonObject request) {
        NativeDistances.Endpoint point = null;
        if (request.has("point")) {
            var value = request.get("point");
            if (!value.isJsonObject() || !value.getAsJsonObject().keySet().equals(Set.of("x", "y")))
                throw new IllegalArgumentException("Invalid vision sample point");
            point = NativeDistances.endpoint(zone, value);
        }
        Token token = null;
        if (request.has("tokenId")) {
            String id = NativeAdapter.requireString(request, "tokenId");
            token = zone.getToken(GUID.valueOf(id));
            if (token == null || !token.getId().toString().equals(id)) throw new IllegalArgumentException("Unknown token");
        }
        var policy = NativeDistances.serverPolicy(client);
        var policyResult = new LinkedHashMap<String, Object>();
        policyResult.put("individualFog", policy == null ? null : policy.isUseIndividualFOW());
        policyResult.put("individualViews", policy == null ? null : policy.isUseIndividualViews());

        var result = NativeSpatial.mapContext(campaign, zone);
        result.put("visionMode", zone.getVisionType().name());
        result.put("visionRange", zone.getTokenVisionDistance());
        result.put("unitsPerCell", finite(zone.getUnitsPerCell()));
        result.put("hasFog", zone.hasFog());
        result.put("lightingStyle", zone.getLightingStyle().name());
        result.put("policy", policyResult);
        result.put("point", point == null ? null : point.value());
        result.put("globalFog", fog(zone.getExposedArea(), point));
        result.put("token", token == null ? null : tokenContext(campaign, zone, token, point));
        return result;
    }

    private static Map<String, Object> tokenContext(Campaign campaign, Zone zone, Token token,
                                                     NativeDistances.Endpoint point) {
        var result = new LinkedHashMap<String, Object>();
        result.put("tokenId", token.getId().toString());
        result.put("layer", token.getLayer().name());
        result.put("visible", token.isVisible());
        result.put("visibleOnlyToOwner", token.isVisibleOnlyToOwner());
        result.put("alwaysVisible", token.isAlwaysVisible());
        result.put("hasSight", token.getHasSight());
        String storedSight = token.getSightType();
        result.put("sightType", compact(storedSight));
        // Campaign.getSightType resolves a null name to the campaign's default type.
        // A missing non-null name remains unresolved, as in the desktop token sight path.
        var sight = campaign.getSightType(storedSight);
        result.put("sight", sight == null ? null : sightMetadata(sight));

        // Zone's single-GUID overload creates missing history. The map accessor can
        // look up the existing entry without creating one for the token.
        var historyId = token.getExposedAreaGUID();
        var history = historyId == null ? null : zone.getExposedAreaMetaData().get(historyId);
        result.put("historicalFog", history == null ? fogResult("missing_history", null, null)
                : fog(history.getExposedAreaHistory(), point));
        result.put("attachedLights", attachedLights(campaign, token));
        result.put("sightSample", sightSample(zone, token, sight, point));
        return result;
    }

    private static Map<String, Object> sightMetadata(SightType sight) {
        var result = new LinkedHashMap<String, Object>();
        result.put("name", compact(sight.getName()));
        result.put("shape", sight.getShape().name());
        result.put("distance", finite(sight.getDistance()));
        result.put("width", finite(sight.getWidth()));
        result.put("arc", sight.getArc());
        result.put("offset", sight.getOffset());
        result.put("multiplier", finite(sight.getMultiplier()));
        result.put("scaleWithToken", sight.isScaleWithToken());
        result.put("personalLight", sight.getPersonalLightSource() != null);
        return result;
    }

    private static Map<String, Object> fog(Area area, NativeDistances.Endpoint point) {
        if (area == null) return fogResult("invalid_geometry", null, null);
        if (point == null) return fogResult("available", area.isEmpty(), null);
        try {
            // Area.contains reads the path; bound it without copying or changing the
            // stored global or token-specific historical exposure area.
            new NativeTopology.Budget().checkPath(area.getPathIterator(null));
            return fogResult("available", area.isEmpty(), area.contains(point.x(), point.y()));
        } catch (NativeTopology.WorkLimit error) {
            return fogResult("work_limit", null, null);
        } catch (RuntimeException error) {
            return fogResult("invalid_geometry", null, null);
        }
    }

    private static Map<String, Object> fogResult(String status, Boolean empty, Boolean contains) {
        var result = new LinkedHashMap<String, Object>();
        result.put("status", status);
        result.put("empty", empty);
        result.put("containsPoint", contains);
        return result;
    }

    private static Map<String, Object> attachedLights(Campaign campaign, Token token) {
        var attachments = token.getLightSources();
        int count = attachments.size();
        var lights = new ArrayList<Map<String, Object>>();
        List<CategorizedLights.Category> categories = null;
        String status = "available";
        try {
            for (int index = 0; index < Math.min(count, MAX_ATTACHMENTS); index++) {
                var attachment = attachments.get(index);
                var id = attachment.getId();
                // AttachedLightSource.resolve first uses a token-local definition, then
                // the first campaign category containing the ID. Campaign.getLightSources
                // defensively copies the whole catalogue, so take one bounded lookup view
                // lazily and reuse it for the requested attachments instead of copying it
                // again for each native resolve call.
                var source = token.getUniqueLightSource(id);
                if (source == null) {
                    if (categories == null) categories = lightCategories(campaign);
                    for (var category : categories) {
                        var found = category.lights().get(id);
                        if (found.isPresent()) {
                            source = found.get();
                            break;
                        }
                    }
                }
                lights.add(lightMetadata(id, source));
            }
        } catch (NativeTopology.WorkLimit limit) {
            status = "work_limit";
            lights.clear();
        }
        return Map.of("count", count, "truncated", count > lights.size(), "status", status, "lights", lights);
    }

    private static List<CategorizedLights.Category> lightCategories(Campaign campaign) {
        var categories = new ArrayList<CategorizedLights.Category>();
        long definitions = 0;
        for (var category : campaign.getLightSources().getCategories()) {
            definitions += category.lights().size();
            if (categories.size() >= MAX_LIGHT_CATEGORIES || definitions > MAX_LIGHT_DEFINITIONS)
                throw new NativeTopology.WorkLimit();
            categories.add(category);
        }
        return categories;
    }

    private static Map<String, Object> lightMetadata(GUID id, LightSource light) {
        var result = new LinkedHashMap<String, Object>();
        result.put("id", id.toString());
        result.put("name", light == null ? null : compact(light.getName()));
        result.put("type", light == null ? null : light.getType().name());
        result.put("scaleWithToken", light == null ? null : light.isScaleWithToken());
        result.put("ignoresVbl", light == null ? null : light.isIgnoresVBL());

        String status = "missing_reference";
        Double range = null;
        Boolean darkness = null;
        if (light != null) {
            var components = light.getLightList();
            if (components.size() > MAX_LIGHT_COMPONENTS) {
                status = "work_limit";
            } else if (components.stream().anyMatch(component -> !Double.isFinite(component.getRadius())
                    || component.getRadius() < 0)) {
                status = "invalid_geometry";
            } else {
                status = "available";
                range = light.getMaxRange();
                darkness = components.stream().anyMatch(component -> component.getLumens() < 0);
            }
        }
        result.put("status", status);
        result.put("range", range);
        result.put("hasDarkness", darkness);
        return result;
    }

    private static Map<String, Object> sightSample(Zone zone, Token token, SightType sight,
                                                    NativeDistances.Endpoint point) {
        if (point == null) return sampleResult("not_requested", null, null);
        if (zone.getVisionType() == Zone.VisionType.OFF) return sampleResult("vision_off", null, null);
        if (!token.getHasSight()) return sampleResult("no_sight", null, null);
        if (sight == null) return sampleResult("missing_sight", null, null);
        var grid = zone.getGrid();
        if (!NativeSpatial.supportsOccupiedCells(grid) && !NativeSpatial.gridType(grid).equals("gridless"))
            return sampleResult("unsupported_grid", null, null);
        // Native grid-shaped vision may allocate large grid caches and enumerate cells.
        if (sight.getShape() == ShapeType.GRID) return sampleResult("unsupported_shape", null, null);
        double units = zone.getUnitsPerCell();
        if (!Double.isFinite(units) || units <= 0) return sampleResult("invalid_scale", null, null);

        Map<String, Integer> centerResult = null;
        try {
            // Use the native shallow clone for shape calculation; any normalization of
            // scalar token fields must remain detached from campaign state.
            var detached = token.clone();
            if (detached == null) throw new NativeTopology.InvalidGeometry();
            var bounds = NativeSpatial.tokenGeometry(zone, detached).bounds();
            if (!NativeSpatial.validGridGeometry(grid) || bounds == null
                    || !NativeTopology.validCoordinate(grid.getOffsetX()) || !NativeTopology.validCoordinate(grid.getOffsetY()))
                throw new NativeTopology.InvalidGeometry();
            if (!NativeSpatial.safeCellPosition(grid, new CellPoint(0, 0))) throw new NativeTopology.InvalidGeometry();
            var nominal = detached.getFootprint(grid).getBounds(grid);
            if (nominal.width <= 0 || nominal.height <= 0) throw new NativeTopology.InvalidGeometry();
            if (nominal.width > MAX_VISION_PIXELS || nominal.height > MAX_VISION_PIXELS)
                throw visionExtentLimit(Math.max(nominal.width, nominal.height));
            double range = sight.getDistance() == 0 ? zone.getTokenVisionDistance() : sight.getDistance();
            if (!Double.isFinite(range) || range < 0) throw new NativeTopology.InvalidGeometry();
            double pixels = range * grid.getSize() / units;
            if (sight.isScaleWithToken()) pixels += grid.getCellShape() == null ? bounds.width / 2d
                    : Math.min(nominal.width, nominal.height) / 2d;
            if (!Double.isFinite(pixels)) throw new NativeTopology.InvalidGeometry();
            if (pixels > MAX_VISION_PIXELS) throw visionExtentLimit(pixels);
            if (sight.getShape() == ShapeType.BEAM) {
                double width = sight.getWidth() * grid.getSize() / units;
                if (!Double.isFinite(width) || width < 0) throw new NativeTopology.InvalidGeometry();
                if (width > MAX_VISION_PIXELS) throw visionExtentLimit(width);
            }
            if (sight.getShape() == ShapeType.BEAM || sight.getShape() == ShapeType.CONE) {
                long facing = -(long) detached.getFacing();
                long rotation = facing - sight.getOffset();
                if (Math.abs(facing) > Integer.MAX_VALUE || Math.abs(rotation) > Integer.MAX_VALUE)
                    throw new NativeTopology.InvalidGeometry();
            }

            // This follows the topology-only path of ZoneView.getTokenVisibleArea.
            var center = FogUtil.calculateVisionCenter(detached, zone);
            if (!NativeTopology.validCoordinate(center.x) || !NativeTopology.validCoordinate(center.y))
                throw new NativeTopology.InvalidGeometry();
            centerResult = Map.of("x", center.x, "y", center.y);
            var vision = sight.getVisionShape(detached, zone);
            vision.transform(AffineTransform.getTranslateInstance(center.x, center.y));
            var budget = new NativeTopology.Budget();
            budget.checkArea(vision, VISION_PATH, null);

            // The desktop prepares every topology kind including the source's own mask.
            // Bound the original input and the noding problem independently before invoking
            // the native visibility sweep. MBL participates in noding but not vision blocking.
            int tokenCount = zone.getTokenCount();
            if (tokenCount > MAX_TOKENS)
                throw new NativeTopology.WorkLimit(TOKEN_COUNT, null, MAX_TOKENS, tokenCount);
            var walls = zone.getWalls();
            var wallList = walls.getWalls().limit(MAX_NODING_SEGMENTS + 1L).toList();
            if (wallList.size() > MAX_NODING_SEGMENTS)
                throw new NativeTopology.WorkLimit(WALL_COUNT, null, MAX_NODING_SEGMENTS, wallList.size());
            for (var wall : wallList) {
                var segment = walls.asLineSegment(wall);
                if (!NativeTopology.validCoordinate(segment.p0.x) || !NativeTopology.validCoordinate(segment.p0.y)
                        || !NativeTopology.validCoordinate(segment.p1.x) || !NativeTopology.validCoordinate(segment.p1.y)
                        || segment.p0.equals2D(segment.p1)) throw new NativeTopology.InvalidGeometry();
            }
            var tokens = zone.getAllTokens();
            List<MaskTopology> masks = new ArrayList<>();
            long segments = wallList.size();
            NativeTopology.WorkLimit firstLimit = null;
            try {
                for (var type : Zone.TopologyType.values()) {
                    var part = NativeTopology.maskPolygons(zone, tokens, null, type, budget);
                    for (var mask : part) {
                        segments += mask.getPolygon().getNumPoints();
                        if (segments > MAX_NODING_SEGMENTS)
                            throw new NativeTopology.WorkLimit(NODING_POINTS, type, MAX_NODING_SEGMENTS, segments);
                        masks.add(mask);
                    }
                }
            } catch (NativeTopology.WorkLimit error) {
                // A selective retry is supported only for legacy masks on a map
                // with no graph walls. The full mask preparation may already have
                // exhausted its budget; this permits one fresh, bounded attempt.
                if (!wallList.isEmpty()) throw error;
                firstLimit = error;
            }
            try {
                if (firstLimit != null) {
                    var bounds2D = vision.getBounds2D();
                    var envelope = new Envelope(bounds2D.getMinX(), bounds2D.getMaxX(),
                            bounds2D.getMinY(), bounds2D.getMaxY());
                    // Native masks can affect sight by containing the origin as
                    // well as by contributing edges anywhere in the vision bounds.
                    envelope.expandToInclude(center.x, center.y);
                    budget = new NativeTopology.Budget();
                    budget.checkArea(vision, VISION_PATH, null);
                    masks = NativeTopology.localizedMaskPolygons(zone, tokens, null, envelope, true, budget);
                    segments = 0;
                    for (var mask : masks) {
                        segments += mask.getPolygon().getNumPoints();
                        if (segments > MAX_NODING_SEGMENTS)
                            throw new NativeTopology.WorkLimit(NODING_POINTS, mask.getType(), MAX_NODING_SEGMENTS, segments);
                    }
                }
                var topology = NodedTopology.prepare(walls, masks);
                var visible = FogUtil.calculateVisibility(VisibilityType.Sight, center, vision, topology);
                budget.checkArea(visible, VISIBLE_PATH, null);
                // FogUtil can return empty for genuine obstruction or its caught
                // solver failure. A retry establishes no result in either case.
                if (visible.isEmpty()) {
                    if (firstLimit != null) throw firstLimit;
                    return sampleResult("empty_or_indeterminate", centerResult, null);
                }
                return sampleResult("available", centerResult, visible.contains(point.x(), point.y()));
            } catch (RuntimeException error) {
                if (firstLimit != null) throw firstLimit;
                throw error;
            }
        } catch (NativeTopology.WorkLimit error) {
            var result = sampleResult("work_limit", centerResult, null);
            result.put("workLimit", error.detail());
            return result;
        } catch (RuntimeException error) {
            return sampleResult("invalid_geometry", centerResult, null);
        }
    }

    private static NativeTopology.WorkLimit visionExtentLimit(double extent) {
        // Round up to an integer witness. Java's narrowing conversion saturates at Long.MAX_VALUE.
        return new NativeTopology.WorkLimit(VISION_EXTENT, null, MAX_VISION_PIXELS, (long) Math.ceil(extent));
    }

    private static Map<String, Object> sampleResult(String status, Map<String, Integer> center, Boolean contains) {
        var result = new LinkedHashMap<String, Object>();
        result.put("status", status);
        result.put("center", center);
        result.put("containsPoint", contains);
        return result;
    }

    private static Double finite(double value) {
        return Double.isFinite(value) ? value : null;
    }

    private static String compact(String value) {
        return value != null && value.codePointCount(0, value.length()) > MAX_TEXT_LENGTH
                ? value.substring(0, value.offsetByCodePoints(0, MAX_TEXT_LENGTH)) : value;
    }
}
