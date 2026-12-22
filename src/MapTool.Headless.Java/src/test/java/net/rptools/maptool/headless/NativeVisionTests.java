// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.*;
import com.google.protobuf.StringValue;
import java.awt.EventQueue;
import java.awt.Rectangle;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.ServerPolicy;
import static net.rptools.maptool.headless.NativeSpatialTests.*;

final class NativeVisionTests {
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();

    static void run(MapToolClient client) throws Exception {
        EventQueue.invokeAndWait(() -> {
            var campaign = new Campaign();
            var properties = campaign.getCampaignProperties();
            var glow = lightSource("Fixture glow", LightSource.Type.NORMAL, false, false,
                    List.of(light(15, 100), light(25, -50)));
            var localAura = lightSource("Fixture aura", LightSource.Type.AURA, true, true, List.of(light(7, 80)));
            var invalidLight = lightSource("Invalid radius", LightSource.Type.NORMAL, false, false, List.of(light(Double.NaN, 100)));
            var tooManyComponents = lightSource("Wide light", LightSource.Type.NORMAL, false, true,
                    Collections.nCopies(65, light(1, 50)));
            var missingId = new GUID();
            var catalog = new CategorizedLights();
            for (var source : List.of(glow, invalidLight, tooManyComponents)) catalog.addToCategory("Fixture", source);
            properties.setLightSources(catalog);
            var personal = LightSource.createPersonal(false, false, List.of(light(5, 80)));
            var types = new Sights();
            types.add(new SightType("Fixture Circle", 10, 1, ShapeType.CIRCLE, 0, 0, 0, false, personal));
            types.add(new SightType("Fixture Grid", 10, 1, ShapeType.GRID, 0, 0, 0, true, null));
            types.add(new SightType("Invalid range", Float.NaN, 1, ShapeType.CIRCLE, 0, 0, 0, false, null));
            types.add(new SightType("Large range", 100_000, 1, ShapeType.CIRCLE, 0, 0, 0, false, null));
            types.add(new SightType("Zero range", 0, 1, ShapeType.CIRCLE, 0, 0, 0, false, null));
            properties.setSightTypes(types);
            campaign.replaceCampaignProperties(CampaignProperties.fromDto(properties.toDto().toBuilder()
                    .setDefaultSightType(StringValue.of("Fixture Circle")).build()));

            var square = zone(campaign, new SquareGrid());
            square.setVisionType(Zone.VisionType.NIGHT);
            square.setLightingStyle(Zone.LightingStyle.ENVIRONMENTAL);
            square.setTokenVisionDistance(30);
            square.setHasFog(true);
            square.getExposedArea().add(area(85, 0, 60, 50));
            var viewer = sightToken(square, "Fixture Circle");
            viewer.setLayer(Zone.Layer.GM);
            viewer.setVisible(false);
            viewer.setVisibleOnlyToOwner(true);
            viewer.setIsAlwaysVisible(true);
            viewer.setExposedAreaGUID(new GUID());
            square.setExposedAreaMetaData(viewer.getExposedAreaGUID(), new ExposedAreaMetaData(area(-50, 0, 40, 40)));
            viewer.addUniqueLightSource(localAura);
            for (GUID id : List.of(glow.getId(), localAura.getId(), missingId, invalidLight.getId(), tooManyComponents.getId()))
                viewer.addLightSource(id);
            square.getWalls().string(new Point2D.Double(80, -200), builder -> builder.push(new Point2D.Double(80, 200)));

            var noHistory = sightToken(square, "Fixture Circle");
            noHistory.setExposedAreaGUID(new GUID());
            var emptyHistory = sightToken(square, "Fixture Circle");
            emptyHistory.setExposedAreaGUID(new GUID());
            square.setExposedAreaMetaData(emptyHistory.getExposedAreaGUID(), new ExposedAreaMetaData(new Area()));
            var defaultSight = sightToken(square, null);
            var noSight = sightToken(square, "Fixture Circle");
            noSight.setHasSight(false);
            var missingSight = sightToken(square, "Unknown sight");
            var gridSight = sightToken(square, "Fixture Grid");
            var invalidSight = sightToken(square, "Invalid range");
            var largeSight = sightToken(square, "Large range");
            var attachments = sightToken(square, "Fixture Circle");
            for (int i = 0; i < 33; i++) attachments.addLightSource(new GUID());

            var day = zone(campaign, new SquareGrid());
            day.setVisionType(Zone.VisionType.DAY);
            var dayViewer = sightToken(day, "Fixture Circle");
            day.updateMaskTopology(area(75, -200, 5, 400), false, Zone.TopologyType.WALL_VBL);
            var off = zone(campaign, new SquareGrid());
            var offViewer = sightToken(off, "Fixture Circle");
            var iso = zone(campaign, new IsometricGrid());
            iso.setVisionType(Zone.VisionType.DAY);
            var isoViewer = sightToken(iso, "Fixture Circle");
            var invalidScale = zone(campaign, new SquareGrid());
            invalidScale.setVisionType(Zone.VisionType.DAY);
            invalidScale.setUnitsPerCell(0);
            var scaleViewer = sightToken(invalidScale, "Fixture Circle");
            var gridless = zone(campaign, new GridlessGrid());
            gridless.setVisionType(Zone.VisionType.DAY);
            var gridlessViewer = sightToken(gridless, "Fixture Circle");
            gridlessViewer.setSnapToGrid(false);
            gridlessViewer.setSnapToScale(false);
            var noVisionArea = zone(campaign, new SquareGrid());
            noVisionArea.setVisionType(Zone.VisionType.DAY);
            noVisionArea.setTokenVisionDistance(0);
            var zeroViewer = sightToken(noVisionArea, "Zero range");
            var complexFog = zone(campaign, new SquareGrid());
            var fogPath = new Path2D.Double();
            for (int i = 0; i < 3300; i++) {
                fogPath.append(new Rectangle((i % 100) * 4, (i / 100) * 4, 1, 1), false);
            }
            var fogArea = new Area(fogPath);
            complexFog.getExposedArea().add(fogArea);
            var fogViewer = sightToken(complexFog, "Fixture Circle");
            fogViewer.setExposedAreaGUID(new GUID());
            complexFog.setExposedAreaMetaData(fogViewer.getExposedAreaGUID(), new ExposedAreaMetaData(fogArea));
            var complex = zone(campaign, new SquareGrid());
            complex.setVisionType(Zone.VisionType.DAY);
            var complexViewer = sightToken(complex, "Fixture Circle");
            for (int i = 0; i < 513; i++) {
                final int x = 1000 + i * 2;
                complex.getWalls().string(new Point2D.Double(x, 0), builder -> builder.push(new Point2D.Double(x, 10)));
            }
            var complexMasks = zone(campaign, new SquareGrid());
            complexMasks.setVisionType(Zone.VisionType.DAY);
            var maskViewer = sightToken(complexMasks, "Fixture Circle");
            var inRange = rectangles(103, -120, 70);
            complexMasks.updateMaskTopology(inRange, false, Zone.TopologyType.COVER_VBL);
            var complexMbl = zone(campaign, new SquareGrid());
            var mblViewer = dayViewer(complexMbl);
            complexMbl.updateMaskTopology(inRange, false, Zone.TopologyType.MBL);

            // A shape-wide retry can discard distant independent masks, but must
            // retain local walls and MBL for the very same native visibility solver.
            var denseOpen = zone(campaign, new SquareGrid());
            var openViewer = dayViewer(denseOpen);
            distantMasks(denseOpen, 103);
            var dense = zone(campaign, new SquareGrid());
            var denseViewer = dayViewer(dense);
            distantMasks(dense, 1640);
            var reference = zone(campaign, new SquareGrid());
            var referenceViewer = dayViewer(reference);
            for (var map : List.of(dense, reference)) {
                map.updateMaskTopology(area(75, -200, 5, 400), false, Zone.TopologyType.WALL_VBL);
                map.updateMaskTopology(area(-10, -200, 5, 400), false, Zone.TopologyType.MBL);
            }
            var fragmented = zone(campaign, new SquareGrid());
            var fragmentedViewer = dayViewer(fragmented);
            var fragmentedWall = rectangles(103, 1000, 1000);
            fragmentedWall.add(area(75, -200, 5, 400));
            fragmented.updateMaskTopology(fragmentedWall, false, Zone.TopologyType.WALL_VBL);

            // AWT can emit two touching contours for the tall rectangle when
            // building a sufficiently large Area. Preserve that raw seam in
            // the single-input legacy WALL path and exercise native noding.
            var seamDense = NativeObstructionTests.seamZone(campaign, Zone.TopologyType.WALL_VBL, 75, 10, false);
            check(NativeObstructionTests.horizontalSeam(seamDense.getMaskTopology(Zone.TopologyType.WALL_VBL), 75, false),
                    "dense sight mask retains its shared edge");
            var seamViewer = dayViewer(seamDense);
            var seamSparse = zone(campaign, new SquareGrid());
            var seamSparseViewer = dayViewer(seamSparse);
            seamSparse.updateMaskTopology(area(75, 0, 30, 30), false, Zone.TopologyType.WALL_VBL);
            // The same seam with multiple native union inputs encounters the
            // dense union budget before noding and must rebuild the local Area.
            var pairSeam = NativeObstructionTests.pairSeamZone(campaign, Zone.TopologyType.WALL_VBL, 75);
            var pairViewer = dayViewer(pairSeam);
            check(NativeObstructionTests.horizontalSeam(pairSeam.getMaskTopology(Zone.TopologyType.WALL_VBL), 75, false),
                    "multi-input dense sight mask retains its shared edge");

            // The retained wall reaches beyond the sight bounds and overlaps a
            // distant HILL_VBL, which in turn overlaps all the distant MBL rings.
            // These MBL rings have no direct intersection with the wall or sight.
            var connectedMasks = zone(campaign, new SquareGrid());
            var connectedViewer = dayViewer(connectedMasks);
            var longWall = area(75, -200, 5, 700);
            connectedMasks.updateMaskTopology(longWall, false, Zone.TopologyType.WALL_VBL);
            connectedMasks.updateMaskTopology(area(70, 490, 140, 700), false, Zone.TopologyType.HILL_VBL);
            connectedMasks.updateMaskTopology(rectangles(103, 75, 1000), false, Zone.TopologyType.MBL);
            var isolatedWall = zone(campaign, new SquareGrid());
            var isolatedViewer = dayViewer(isolatedWall);
            isolatedWall.updateMaskTopology(longWall, false, Zone.TopologyType.WALL_VBL);
            var mixed = zone(campaign, new SquareGrid());
            var mixedViewer = dayViewer(mixed);
            distantMasks(mixed, 103);
            mixed.getWalls().string(new Point2D.Double(1000, 1000),
                    builder -> builder.push(new Point2D.Double(1000, 1010)));

            var ownMask = zone(campaign, new SquareGrid());
            var ownViewer = ownMaskViewer(ownMask);
            distantMasks(ownMask, 103);
            var ownReference = zone(campaign, new SquareGrid());
            var ownReferenceViewer = ownMaskViewer(ownReference);

            var hole = zone(campaign, new SquareGrid());
            var holeViewer = dayViewer(hole);
            distantMasks(hole, 103);
            var holeReference = zone(campaign, new SquareGrid());
            var holeReferenceViewer = dayViewer(holeReference);
            var ring = area(-300, -300, 700, 700);
            ring.subtract(area(10, -5, 70, 50));
            for (var map : List.of(hole, holeReference))
                map.updateMaskTopology(ring, false, Zone.TopologyType.WALL_VBL);
            var obscured = zone(campaign, new SquareGrid());
            var obscuredViewer = dayViewer(obscured);
            distantMasks(obscured, 103);
            obscured.updateMaskTopology(area(-300, -300, 700, 700), false, Zone.TopologyType.WALL_VBL);
            var obscuredReference = zone(campaign, new SquareGrid());
            var obscuredReferenceViewer = dayViewer(obscuredReference);
            obscuredReference.updateMaskTopology(area(-300, -300, 700, 700), false, Zone.TopologyType.WALL_VBL);

            var fractionalExtent = zone(campaign, new SquareGrid());
            fractionalExtent.setVisionType(Zone.VisionType.DAY);
            fractionalExtent.setUnitsPerCell(0.00049999995);
            var fractionalViewer = sightToken(fractionalExtent, "Fixture Circle");
            var saturatedExtent = zone(campaign, new SquareGrid());
            saturatedExtent.setVisionType(Zone.VisionType.DAY);
            saturatedExtent.setUnitsPerCell(1e-300);
            var saturatedViewer = sightToken(saturatedExtent, "Fixture Circle");

            client.setCampaign(campaign);
            client.getPlayer().setRole(Player.Role.GM);
            var policy = new ServerPolicy();
            policy.setUseIndividualFOW(true);
            policy.setUseIndividualViews(false);
            client.setServerPolicy(policy);
            NativeAdapter.execute(client, "set_current_map", query(day, null, null));
            var selection = query(day, null, null);
            selection.add("tokenIds", GSON.toJsonTree(List.of(dayViewer.getId().toString())));
            NativeAdapter.execute(client, "select_tokens", selection);
            var baseline = campaign.toDto();
            var baselineSelection = NativeAdapter.selection.state();
            var historyCount = square.getExposedAreaMetaData().size();

            var result = inspect(client, square, null, null);
            equal(result, "campaignId", campaign.getId().toString());
            equal(result, "mapId", square.getId().toString());
            equal(result, "coordinateSpace", "zone_pixels");
            equal(result, "visionMode", "NIGHT");
            equal(result, "visionRange", "30");
            equal(result, "unitsPerCell", "2.5");
            equal(result, "hasFog", "true");
            equal(result, "lightingStyle", "ENVIRONMENTAL");
            equal(result, "policy", "{\"individualFog\":true,\"individualViews\":false}");
            equal(result, "point", "null");
            equal(result, "token", "null");
            fog(result.getAsJsonObject("globalFog"), "available", "false", "null");
            result = inspect(client, square, viewer, point(100, 16));
            equal(result, "point", point(100, 16));
            fog(result.getAsJsonObject("globalFog"), "available", "false", "true");
            var token = result.getAsJsonObject("token");
            equal(token, "tokenId", viewer.getId().toString());
            equal(token, "layer", "GM");
            equal(token, "visible", "false");
            equal(token, "visibleOnlyToOwner", "true");
            equal(token, "alwaysVisible", "true");
            equal(token, "hasSight", "true");
            equal(token, "sightType", "Fixture Circle");
            equal(token, "sight", "{\"name\":\"Fixture Circle\",\"shape\":\"CIRCLE\",\"distance\":10,\"width\":0,"
                    + "\"arc\":0,\"offset\":0,\"multiplier\":1,\"scaleWithToken\":false,\"personalLight\":true}");
            fog(token.getAsJsonObject("historicalFog"), "available", "false", "false");
            sample(token, "available", "false");
            equal(token.getAsJsonObject("sightSample"), "center", point(32, 16));

            var lights = token.getAsJsonObject("attachedLights");
            equal(lights, "status", "available");
            equal(lights, "count", "5");
            equal(lights, "truncated", "false");
            var resolved = attached(lights, glow.getId());
            equal(resolved, "status", "available");
            equal(resolved, "name", "Fixture glow");
            equal(resolved, "type", "NORMAL");
            equal(resolved, "range", "25");
            equal(resolved, "hasDarkness", "true");
            equal(resolved, "scaleWithToken", "false");
            equal(resolved, "ignoresVbl", "false");
            resolved = attached(lights, localAura.getId());
            equal(resolved, "status", "available");
            equal(resolved, "type", "AURA");
            equal(resolved, "range", "7");
            equal(resolved, "hasDarkness", "false");
            equal(resolved, "scaleWithToken", "true");
            equal(resolved, "ignoresVbl", "true");
            resolved = attached(lights, missingId);
            equal(resolved, "status", "missing_reference");
            for (var field : List.of("name", "type", "range", "hasDarkness", "scaleWithToken", "ignoresVbl")) equal(resolved, field, "null");
            resolved = attached(lights, invalidLight.getId());
            equal(resolved, "status", "invalid_geometry");
            equal(resolved, "range", "null");
            resolved = attached(lights, tooManyComponents.getId());
            equal(resolved, "status", "work_limit");
            equal(resolved, "range", "null");
            check(!resolved.has("workLimit"), "light diagnostics remain status-only");

            result = inspect(client, square, viewer, point(-30, 16));
            fog(result.getAsJsonObject("globalFog"), "available", "false", "false");
            token = result.getAsJsonObject("token");
            fog(token.getAsJsonObject("historicalFog"), "available", "false", "true");
            sample(token, "available", "true");
            sample(inspect(client, square, viewer, point(-300, 16)).getAsJsonObject("token"), "available", "false");
            token = inspect(client, square, viewer, null).getAsJsonObject("token");
            fog(token.getAsJsonObject("historicalFog"), "available", "false", "null");
            sample(token, "not_requested", "null");
            equal(token.getAsJsonObject("sightSample"), "center", "null");

            token = inspect(client, square, noHistory, point(0, 0)).getAsJsonObject("token");
            fog(token.getAsJsonObject("historicalFog"), "missing_history", "null", "null");
            token = inspect(client, square, emptyHistory, point(0, 0)).getAsJsonObject("token");
            fog(token.getAsJsonObject("historicalFog"), "available", "true", "false");
            token = inspect(client, square, defaultSight, point(-30, 16)).getAsJsonObject("token");
            equal(token, "sightType", "null");
            equal(token.getAsJsonObject("sight"), "name", "Fixture Circle");
            sample(token, "available", "true");
            sample(inspect(client, square, noSight, point(0, 0)).getAsJsonObject("token"), "no_sight", "null");
            sample(inspect(client, square, missingSight, point(0, 0)).getAsJsonObject("token"), "missing_sight", "null");
            sample(inspect(client, square, gridSight, point(0, 0)).getAsJsonObject("token"), "unsupported_shape", "null");
            sample(inspect(client, square, invalidSight, point(0, 0)).getAsJsonObject("token"), "invalid_geometry", "null");
            workLimit(inspect(client, square, largeSight, point(0, 0)).getAsJsonObject("token"),
                    "vision_extent", "null", 1000000, 2000000);
            workLimit(inspect(client, fractionalExtent, fractionalViewer, point(0, 0)).getAsJsonObject("token"),
                    "vision_extent", "null", 1000000, 1000001);
            workLimit(inspect(client, saturatedExtent, saturatedViewer, point(0, 0)).getAsJsonObject("token"),
                    "vision_extent", "null", 1000000, Long.MAX_VALUE);
            sample(inspect(client, off, offViewer, point(0, 0)).getAsJsonObject("token"), "vision_off", "null");
            sample(inspect(client, iso, isoViewer, point(0, 0)).getAsJsonObject("token"), "unsupported_grid", "null");
            sample(inspect(client, invalidScale, scaleViewer, point(0, 0)).getAsJsonObject("token"), "invalid_scale", "null");
            sample(inspect(client, gridless, gridlessViewer, point(-30, 16)).getAsJsonObject("token"), "available", "true");
            sample(inspect(client, noVisionArea, zeroViewer, point(32, 16)).getAsJsonObject("token"), "empty_or_indeterminate", "null");
            workLimit(inspect(client, complex, complexViewer, point(0, 0)).getAsJsonObject("token"),
                    "wall_count", "null", 512, 513);
            workLimit(inspect(client, complexMasks, maskViewer, point(0, 0)).getAsJsonObject("token"),
                    "noding_points", "COVER_VBL", 512, 515);
            workLimit(inspect(client, complexMbl, mblViewer, point(0, 0)).getAsJsonObject("token"),
                    "noding_points", "MBL", 512, 515);
            sample(inspect(client, denseOpen, openViewer, point(0, 0)).getAsJsonObject("token"), "available", "true");
            equalSamples(client, dense, denseViewer, reference, referenceViewer, point(100, 16), "false");
            equalSamples(client, dense, denseViewer, reference, referenceViewer, point(-30, 16), "true");
            equalSamples(client, fragmented, fragmentedViewer, day, dayViewer, point(100, 16), "false");
            equalSamples(client, fragmented, fragmentedViewer, day, dayViewer, point(-30, 16), "true");
            equalSamples(client, seamDense, seamViewer, seamSparse, seamSparseViewer, point(130, 16), "false");
            equalSamples(client, seamDense, seamViewer, seamSparse, seamSparseViewer, point(130, -45), "true");
            equalSamples(client, pairSeam, pairViewer, seamSparse, seamSparseViewer, point(130, 16), "false");
            equalSamples(client, pairSeam, pairViewer, seamSparse, seamSparseViewer, point(130, -45), "true");
            check(NativeObstructionTests.horizontalSeam(seamDense.getMaskTopology(Zone.TopologyType.WALL_VBL), 75, false),
                    "sight queries preserve the raw contours");
            check(NativeObstructionTests.horizontalSeam(pairSeam.getMaskTopology(Zone.TopologyType.WALL_VBL), 75, false),
                    "multi-input sight queries preserve the raw map contours");
            sample(inspect(client, isolatedWall, isolatedViewer, point(-30, 16)).getAsJsonObject("token"),
                    "available", "true");
            workLimit(inspect(client, connectedMasks, connectedViewer, point(-30, 16)).getAsJsonObject("token"),
                    "noding_points", "MBL", 512, 515);
            workLimit(inspect(client, mixed, mixedViewer, point(0, 0)).getAsJsonObject("token"),
                    "noding_points", "COVER_VBL", 512, 516);
            equalSamples(client, ownMask, ownViewer, ownReference, ownReferenceViewer, point(100, 16), "false");
            equalSamples(client, ownMask, ownViewer, ownReference, ownReferenceViewer, point(-30, 16), "true");
            equalSamples(client, hole, holeViewer, holeReference, holeReferenceViewer, point(32, 16), "true");
            equalSamples(client, hole, holeViewer, holeReference, holeReferenceViewer, point(100, 16), "false");
            sample(inspect(client, obscuredReference, obscuredReferenceViewer, point(32, 16)).getAsJsonObject("token"),
                    "empty_or_indeterminate", "null");
            workLimit(inspect(client, obscured, obscuredViewer, point(32, 16)).getAsJsonObject("token"),
                    "noding_points", "COVER_VBL", 512, 515);
            result = inspect(client, complexFog, fogViewer, point(0, 0));
            fog(result.getAsJsonObject("globalFog"), "work_limit", "null", "null");
            fog(result.getAsJsonObject("token").getAsJsonObject("historicalFog"), "work_limit", "null", "null");
            result = inspect(client, complexFog, fogViewer, null);
            fog(result.getAsJsonObject("globalFog"), "available", "false", "null");
            fog(result.getAsJsonObject("token").getAsJsonObject("historicalFog"), "available", "false", "null");
            result = inspect(client, day, dayViewer, point(100, 16));
            equal(result, "visionMode", "DAY");
            equal(result, "lightingStyle", "OVERTOP");
            equal(result, "hasFog", "false");
            sample(result.getAsJsonObject("token"), "available", "false");
            sample(inspect(client, day, dayViewer, point(-30, 16)).getAsJsonObject("token"), "available", "true");
            lights = inspect(client, square, attachments, null).getAsJsonObject("token").getAsJsonObject("attachedLights");
            equal(lights, "count", "33");
            equal(lights, "truncated", "true");
            check(lights.getAsJsonArray("lights").size() == 32, "attachment cap");
            var largeCatalogCampaign = new Campaign();
            var largeCatalogZone = zone(largeCatalogCampaign, new SquareGrid());
            var catalogToken = sightToken(largeCatalogZone, null);
            catalogToken.addLightSource(glow.getId());
            var largeCatalog = new CategorizedLights();
            for (int i = 0; i < 257; i++) largeCatalog.addToCategory("Fixture category " + i, glow);
            var catalogProperties = largeCatalogCampaign.getCampaignProperties();
            catalogProperties.setLightSources(largeCatalog);
            largeCatalogCampaign.replaceCampaignProperties(catalogProperties);
            var catalogResult = GSON.toJsonTree(NativeVision.context(client, largeCatalogCampaign, largeCatalogZone,
                    query(largeCatalogZone, catalogToken, null))).getAsJsonObject();
            lights = catalogResult.getAsJsonObject("token").getAsJsonObject("attachedLights");
            equal(lights, "count", "1");
            equal(lights, "status", "work_limit");
            equal(lights, "truncated", "true");
            equal(lights, "lights", "[]");
            check(!lights.has("workLimit"), "light catalogue diagnostics remain status-only");

            policy.setUseIndividualFOW(false);
            policy.setUseIndividualViews(true);
            client.setServerPolicy(policy);
            result = inspect(client, square, viewer, point(-30, 16));
            equal(result, "policy", "{\"individualFog\":false,\"individualViews\":true}");
            fog(result.getAsJsonObject("token").getAsJsonObject("historicalFog"), "available", "false", "true");
            policy.setUseIndividualFOW(true);
            policy.setUseIndividualViews(false);
            client.setServerPolicy(policy);
            try {
                var field = MapToolClient.class.getDeclaredField("serverPolicy");
                field.setAccessible(true);
                var saved = field.get(client);
                try {
                    field.set(client, null);
                    result = inspect(client, square, null, null);
                    equal(result, "policy", "{\"individualFog\":null,\"individualViews\":null}");
                } finally {
                    field.set(client, saved);
                }
            } catch (ReflectiveOperationException error) {
                throw new AssertionError(error);
            }
            check(square.getExposedAreaMetaData().size() == historyCount, "missing token history must not be allocated");
            check(baseline.equals(campaign.toDto()) && baselineSelection.equals(NativeAdapter.selection.state()),
                    "vision queries preserve campaign and selection");
            rejects(() -> inspect(client, square, dayViewer, point(0, 0)), IllegalArgumentException.class);
            rejects(() -> inspect(client, square, viewer, "{\"x\":1000001,\"y\":0}"), IllegalArgumentException.class);
            rejects(() -> inspect(client, square, viewer, "{\"x\":0,\"y\":0.5}"), IllegalArgumentException.class);
            rejects(() -> inspect(client, square, viewer, "{\"x\":0,\"z\":1}"), IllegalArgumentException.class);
            client.getPlayer().setRole(Player.Role.PLAYER);
            rejects(() -> inspect(client, square, viewer, null), IllegalStateException.class);
            client.getPlayer().setRole(Player.Role.GM);
            disconnected(client, square, viewer);
            check(StageOne.failure.get() == null, "vision queries leave passive runtime responsive");
        });
    }

    private static Token sightToken(Zone zone, String sight) {
        var result = token(zone, zone.getGrid() instanceof GridlessGrid ? null : "Medium", 7, -9);
        result.setHasSight(true);
        result.setSightType(sight);
        return result;
    }

    private static Token dayViewer(Zone zone) {
        zone.setVisionType(Zone.VisionType.DAY);
        return sightToken(zone, "Fixture Circle");
    }

    private static Token ownMaskViewer(Zone zone) {
        var viewer = dayViewer(zone);
        viewer.setSnapToGrid(false);
        viewer.setSnapToScale(false);
        viewer.setWidth(50);
        viewer.setHeight(50);
        viewer.setScaleX(1);
        viewer.setScaleY(1);
        viewer.setShape(Token.TokenShape.TOP_DOWN);
        viewer.setFacing(-90);
        // The image-coordinate strip is on the east side of the viewer's center.
        viewer.setMaskTopology(Zone.TopologyType.WALL_VBL, area(38, -191, 5, 400));
        return viewer;
    }

    private static Area rectangles(int count, int x, int y) {
        var path = new Path2D.Double();
        for (int i = 0; i < count; i++)
            path.append(new Rectangle(x + (i % 30) * 4, y + (i / 30) * 4, 2, 2), false);
        return new Area(path);
    }

    private static void distantMasks(Zone zone, int count) {
        zone.updateMaskTopology(rectangles(count, 1000, 1000), false, Zone.TopologyType.COVER_VBL);
    }

    private static void equalSamples(MapToolClient client, Zone dense, Token denseViewer, Zone reference,
                                     Token referenceViewer, String point, String contains) {
        var expected = inspect(client, reference, referenceViewer, point).getAsJsonObject("token");
        sample(expected, "available", contains);
        var actual = inspect(client, dense, denseViewer, point).getAsJsonObject("token");
        sample(actual, "available", contains);
        equal(actual, "sightSample", expected.getAsJsonObject("sightSample").toString());
    }

    private static Area area(int x, int y, int width, int height) { return new Area(new Rectangle(x, y, width, height)); }

    private static Light light(double range, int lumens) {
        return new Light(ShapeType.CIRCLE, 0, range, 0, 0, null, lumens, false, false);
    }

    private static LightSource lightSource(String name, LightSource.Type type, boolean scale, boolean ignoresVbl, List<Light> lights) {
        return LightSource.createRegular(name, new GUID(), type, scale, ignoresVbl, lights);
    }

    private static String point(int x, int y) { return "{\"x\":" + x + ",\"y\":" + y + "}"; }

    private static JsonObject query(Zone zone, Token token, String point) {
        var result = new JsonObject();
        result.addProperty("mapId", zone.getId().toString());
        if (token != null) result.addProperty("tokenId", token.getId().toString());
        if (point != null) result.add("point", JsonParser.parseString(point));
        return result;
    }

    private static JsonObject inspect(MapToolClient client, Zone zone, Token token, String point) {
        var result = GSON.toJsonTree(NativeAdapter.execute(client, "get_vision_context", query(zone, token, point))).getAsJsonObject();
        check(!result.toString().contains("must not be exposed"), "vision output excludes token properties");
        return result;
    }

    private static void fog(JsonObject result, String status, String empty, String contains) {
        equal(result, "status", status);
        equal(result, "empty", empty);
        equal(result, "containsPoint", contains);
        check(!result.has("workLimit"), "fog diagnostics remain status-only");
    }

    private static void sample(JsonObject token, String status, String contains) {
        var result = token.getAsJsonObject("sightSample");
        equal(result, "status", status);
        equal(result, "containsPoint", contains);
        check(result.has("workLimit") == status.equals("work_limit"), "sight diagnostics occur only for work_limit");
    }

    private static void workLimit(JsonObject token, String reason, String type, long limit, long attempted) {
        sample(token, "work_limit", "null");
        NativeObstructionTests.workLimit(token.getAsJsonObject("sightSample"), reason, type, limit, attempted);
    }

    private static JsonObject attached(JsonObject lights, GUID id) {
        return lights.getAsJsonArray("lights").asList().stream().map(JsonElement::getAsJsonObject)
                .filter(item -> item.get("id").getAsString().equals(id.toString())).findFirst().orElseThrow();
    }

    private static void disconnected(MapToolClient client, Zone zone, Token token) {
        try {
            var output = new java.io.StringWriter();
            var protocol = NativeAdapter.class.getDeclaredField("protocol");
            protocol.setAccessible(true);
            protocol.set(null, new java.io.PrintWriter(output));
            var respond = NativeAdapter.class.getDeclaredMethod("respond", MapToolClient.class, String.class);
            respond.setAccessible(true);
            respond.invoke(null, client, GSON.toJson(Map.of("id", "vision", "operation", "get_vision_context",
                    "parameters", query(zone, token, point(100, 16)))));
            var result = JsonParser.parseString(output.toString()).getAsJsonObject();
            equal(result, "success", "false");
            equal(result.getAsJsonObject("error"), "code", "state_unavailable");
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }
}
