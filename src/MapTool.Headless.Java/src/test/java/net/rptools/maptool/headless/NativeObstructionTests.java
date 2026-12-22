// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.*;
import java.awt.EventQueue;
import java.awt.Rectangle;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.model.topology.*;
import net.rptools.maptool.server.ServerPolicy;
import static net.rptools.maptool.headless.NativeSpatialTests.*;

final class NativeObstructionTests {
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();

    static void run(MapToolClient client) throws Exception {
        EventQueue.invokeAndWait(() -> {
            var campaign = new Campaign();
            var walls = zone(campaign, new SquareGrid());
            var enabled = wall(walls, 10, -10, 10, 10, new Wall.Data());
            var disabled = wall(walls, 30, -10, 30, 10, new Wall.Data(Wall.Direction.Left,
                    Wall.MovementDirectionModifier.Disabled, Map.of(VisibilityType.Sight, Wall.DirectionModifier.ReverseDirection,
                    VisibilityType.Light, Wall.DirectionModifier.Disabled, VisibilityType.Aura, Wall.DirectionModifier.ForceBoth)));
            var masks = zone(campaign, new SquareGrid());
            mask(masks, Zone.TopologyType.MBL, 20, -4, 1, 8);
            mask(masks, Zone.TopologyType.WALL_VBL, 40, -4, 1, 8);
            mask(masks, Zone.TopologyType.HILL_VBL, 50, -4, 1, 8);
            mask(masks, Zone.TopologyType.PIT_VBL, 55, -4, 1, 8);
            mask(masks, Zone.TopologyType.COVER_VBL, 58, -4, 1, 8);

            var actors = zone(campaign, new SquareGrid());
            var actor = token(actors, "Large", -93, -59);
            actor.setMaskTopology(Zone.TopologyType.MBL, area(0, 0, 31, 17));
            actor.setTerrainModifierOperation(Token.TerrainModifierOperation.ADD);
            actor.setTerrainModifier(2);
            // This mask grazes the edge of the sweep, while the center line is clear.
            mask(actors, Zone.TopologyType.MBL, 40, 41, 2, 3);
            var transformed = zone(campaign, new SquareGrid());
            var rotated = token(transformed, "Medium", 100, 100);
            rotated.setSnapToGrid(false);
            rotated.setSnapToScale(false);
            rotated.setWidth(20);
            rotated.setHeight(10);
            rotated.setScaleX(2);
            rotated.setScaleY(2);
            rotated.setShape(Token.TokenShape.TOP_DOWN);
            // Native facing -90 is natural alignment, so 0 rotates by -90°.
            rotated.setFacing(0);
            rotated.setMaskTopology(Zone.TopologyType.MBL, area(0, 0, 20, 10));
            var legacyZone = zone(campaign, new SquareGrid());
            var legacyFixture = token(legacyZone, "Medium", 7, -9);
            legacyFixture.setFacing(0);
            legacyFixture.setMaskTopology(Zone.TopologyType.MBL, area(0, 0, 31, 17));
            var legacy = Token.fromDto(legacyFixture.toDto().toBuilder().setTokenShape("UnknownLegacyShape").build());
            legacyZone.putToken(legacy);
            var crossed = zone(campaign, new SquareGrid());
            var horizontalStrips = new Area();
            var verticalStrips = new Area();
            for (int i = 0; i < 300; i++) {
                horizontalStrips.add(area(0, i * 4, 1200, 2));
                verticalStrips.add(area(i * 4, 0, 2, 1200));
            }
            crossed.updateMaskTopology(horizontalStrips, false, Zone.TopologyType.MBL);
            var strips = token(crossed, "Medium", 0, 0);
            strips.setSnapToGrid(false);
            strips.setSnapToScale(false);
            strips.setWidth(1200);
            strips.setHeight(1200);
            strips.setMaskTopology(Zone.TopologyType.MBL, verticalStrips);
            var smallCross = zone(campaign, new SquareGrid());
            mask(smallCross, Zone.TopologyType.MBL, 0, 20, 80, 2);
            var shortStrip = token(smallCross, "Medium", 0, 0);
            shortStrip.setSnapToGrid(false);
            shortStrip.setSnapToScale(false);
            shortStrip.setWidth(80);
            shortStrip.setHeight(80);
            shortStrip.setMaskTopology(Zone.TopologyType.MBL, area(20, 0, 2, 80));

            var mapPathLimit = zone(campaign, new SquareGrid());
            mapPathLimit.updateMaskTopology(disjointRectangles(1640), false, Zone.TopologyType.PIT_VBL);
            var tokenPathLimit = zone(campaign, new SquareGrid());
            var excessiveMask = token(tokenPathLimit, "Medium", 0, 0);
            excessiveMask.setMaskTopology(Zone.TopologyType.HILL_VBL, disjointRectangles(1640));
            var transformedPathLimit = zone(campaign, new SquareGrid());
            var largeMask = token(transformedPathLimit, "Medium", 0, 0);
            largeMask.setSnapToGrid(false);
            largeMask.setSnapToScale(false);
            largeMask.setWidth(400);
            largeMask.setHeight(40);
            largeMask.setMaskTopology(Zone.TopologyType.COVER_VBL, disjointRectangles(820));
            var unionPathLimit = zone(campaign, new SquareGrid());
            unionPathLimit.updateMaskTopology(disjointRectangles(820), false, Zone.TopologyType.MBL);

            var focusedTransform = zone(campaign, new SquareGrid());
            var focusedMap = distantRectangles(1640, 10000);
            focusedMap.add(donut(1.000001));
            focusedTransform.updateMaskTopology(focusedMap, false, Zone.TopologyType.MBL);
            rotatedMask(focusedTransform, 100, 100);

            var collapsedRounding = zone(campaign, new SquareGrid());
            var collapsingMap = distantRectangles(1640, 10000);
            collapsingMap.add(donut(0.000001));
            collapsedRounding.updateMaskTopology(collapsingMap, false, Zone.TopologyType.MBL);

            var seamDense = seamZone(campaign, Zone.TopologyType.MBL, 0, 10, false);
            var seamSparse = zone(campaign, new SquareGrid());
            mask(seamSparse, Zone.TopologyType.MBL, 0, 0, 30, 30);
            var movedSeam = seamZone(campaign, Zone.TopologyType.MBL, 0, 10.000001, false);
            var seamWithHole = seamZone(campaign, Zone.TopologyType.MBL, 0, 10, true);
            var seamWithToken = seamZone(campaign, Zone.TopologyType.MBL, 0, 10, false);
            var farSeamToken = token(seamWithToken, "Medium", 5000, 5000);
            farSeamToken.setMaskTopology(Zone.TopologyType.MBL, area(0, 0, 31, 17));
            var pairSeam = pairSeamZone(campaign, Zone.TopologyType.MBL, 0);
            var pairReference = zone(campaign, new SquareGrid());
            mask(pairReference, Zone.TopologyType.MBL, 0, 0, 30, 30);
            // A second selected Area overlaps the rebuilt map mask, so the
            // localized native union must retain its extension beyond that mask.
            seamToken(pairSeam, Zone.TopologyType.MBL, 25, 15);
            seamToken(pairReference, Zone.TopologyType.MBL, 25, 15);
            check(horizontalSeam(seamDense.getMaskTopology(Zone.TopologyType.MBL), 0, false), "dense mask retains a shared horizontal edge");
            check(horizontalSeam(movedSeam.getMaskTopology(Zone.TopologyType.MBL), 0, true), "moved mask retains a shared horizontal edge");
            check(horizontalSeam(seamWithHole.getMaskTopology(Zone.TopologyType.MBL), 0, false), "mask with a hole retains a shared horizontal edge");
            check(horizontalSeam(seamWithToken.getMaskTopology(Zone.TopologyType.MBL), 0, false), "map with an independent token input retains a shared horizontal edge");

            // The distant contours and masks exceed the ordinary conversion budget,
            // yet fit within a single bounded scan of the unflattened geometry.
            var dense = zone(campaign, new SquareGrid());
            var sparse = zone(campaign, new SquareGrid());
            dense.updateMaskTopology(distantRectangles(1359, 10000), false, Zone.TopologyType.MBL);
            dense.updateMaskTopology(distantRectangles(1269, 20000), false, Zone.TopologyType.WALL_VBL);
            for (int i = 0; i < 83; i++) {
                var distant = token(dense, "Medium", 30000 + i * 100, 30000);
                distant.setMaskTopology(Zone.TopologyType.MBL, area(0, 0, 31, 17));
            }
            var denseActor = localMovementMasks(dense);
            var sparseActor = localMovementMasks(sparse);
            var scanLimit = zone(campaign, new SquareGrid());
            scanLimit.updateMaskTopology(distantRectangles(3280, 10000), false, Zone.TopologyType.MBL);
            var nearScanLimit = zone(campaign, new SquareGrid());
            var nearScanPath = new Path2D.Double();
            for (int i = 0; i < 3274; i++) nearScanPath.append(new Rectangle(i * 40, 0, 8, 8), false);
            nearScanLimit.updateMaskTopology(new Area(nearScanPath), false, Zone.TopologyType.MBL);
            seamToken(nearScanLimit, Zone.TopologyType.MBL, 5000, 5000);
            var curved = zone(campaign, new SquareGrid());
            var curvedMask = distantRectangles(1640, 10000);
            curvedMask.add(new Area(new Ellipse2D.Double(20000, 20000, 20, 20)));
            curved.updateMaskTopology(curvedMask, false, Zone.TopologyType.MBL);
            wall(curved, -8, -12, -8, 0, new Wall.Data());
            terrain(curved, Token.TerrainModifierOperation.BLOCK, 1, -30, -30);

            var terrain = zone(campaign, new SquareGrid());
            var add = terrain(terrain, Token.TerrainModifierOperation.ADD, 1.5, 7, -9);
            var block = terrain(terrain, Token.TerrainModifierOperation.BLOCK, 123, 7, -9);
            var multiply = terrain(terrain, Token.TerrainModifierOperation.MULTIPLY, 2, 7, -9);
            var free = terrain(terrain, Token.TerrainModifierOperation.FREE, 123, 7, -9);
            terrain(terrain, Token.TerrainModifierOperation.BLOCK, 0, 507, -9);
            var invalid = terrain(terrain, Token.TerrainModifierOperation.ADD, Double.NaN, 7, -9);
            var gridless = zone(campaign, new GridlessGrid());
            var iso = zone(campaign, new IsometricGrid());
            var huge = zone(campaign, new SquareGrid());
            var invalidActor = token(huge, "Medium", Integer.MAX_VALUE, 0);
            var capped = zone(campaign, new SquareGrid());
            for (int i = 0; i < 65; i++) {
                wall(capped, i, -5, i, 5, new Wall.Data(Wall.Direction.Both, Wall.MovementDirectionModifier.Disabled, Map.of()));
                terrain(capped, Token.TerrainModifierOperation.ADD, i, 7, -9);
            }
            var soleBlocker = wall(capped, 65, -5, 65, 5, new Wall.Data());

            client.setCampaign(campaign);
            client.getPlayer().setRole(Player.Role.GM);
            var policy = new ServerPolicy();
            policy.setVblBlocksMove(false);
            client.setServerPolicy(policy);
            NativeAdapter.execute(client, "set_current_map", mapQuery(actors));
            var selection = mapQuery(actors);
            selection.add("tokenIds", GSON.toJsonTree(List.of(actor.getId().toString())));
            NativeAdapter.execute(client, "select_tokens", selection);
            var baseline = campaign.toDto();
            var selectionBaseline = NativeAdapter.selection.state();

            var result = line(client, walls, point(0, 0), point(40, 0));
            equal(result, "campaignId", campaign.getId().toString());
            equal(result, "mapId", walls.getId().toString());
            equal(result, "coordinateSpace", "zone_pixels");
            equal(result, "gridType", "square");
            equal(result, "mode", "line");
            equal(result, "start", point(0, 0));
            equal(result, "end", point(40, 0));
            equal(result, "geometryBounds", rect(0, 0, 40, 0));
            equal(result, "excludedTokenId", "null");
            available(result, true);
            equal(result, "wallContactCount", "2");
            var contacts = result.getAsJsonArray("wallContacts");
            check(contacts.size() == 2, "both enabled and disabled walls described");
            var hit = contact(contacts, enabled);
            equal(hit, "movementModifier", "ForceBoth");
            equal(hit, "from", point(10, -10));
            equal(hit, "to", point(10, 10));
            hit = contact(contacts, disabled);
            equal(hit, "movementModifier", "Disabled");
            equal(hit, "direction", "Left");
            equal(hit, "sightModifier", "ReverseDirection");
            equal(hit, "lightModifier", "Disabled");
            equal(hit, "auraModifier", "ForceBoth");
            result = line(client, walls, point(20, 0), point(40, 0));
            available(result, false);
            equal(result, "wallContactCount", "1");
            available(line(client, walls, point(0, 10), point(15, 10)), true);
            available(line(client, walls, point(0, 11), point(40, 11)), false);
            available(line(client, walls, point(10, 0), point(10, 0)), true);

            result = line(client, masks, point(0, 0), point(60, 0));
            available(result, true);
            equal(result, "vblBlocksMovement", "false");
            var maskContacts = result.getAsJsonArray("maskContacts");
            check(maskContacts.size() == 5, "all native mask types reported");
            check(maskContact(maskContacts, "MBL").get("blocksMovement").getAsBoolean(), "MBL always blocks");
            for (String type : List.of("WALL_VBL", "HILL_VBL", "PIT_VBL", "COVER_VBL"))
                equal(maskContact(maskContacts, type), "blocksMovement", "false");
            available(line(client, masks, point(35, 0), point(60, 0)), false);
            policy.setVblBlocksMove(true);
            client.setServerPolicy(policy);
            result = line(client, masks, point(35, 0), point(60, 0));
            equal(result, "vblBlocksMovement", "true");
            available(result, true);
            for (var hitMask : result.getAsJsonArray("maskContacts")) equal(hitMask.getAsJsonObject(), "blocksMovement", "true");
            policy.setVblBlocksMove(false);
            client.setServerPolicy(policy);
            available(line(client, masks, point(0, 4), point(30, 4)), true);
            available(line(client, masks, point(0, 5), point(30, 5)), false);

            // A point request starts inside the actor's own transformed mask.
            available(line(client, actors, point(-43, -9), point(-10, -9)), true);
            result = line(client, actors, endpoint(actor), point(157, -9));
            available(result, false);
            equal(result, "start", point(-43, -9));
            equal(result, "excludedTokenId", actor.getId().toString());
            equal(result, "terrainHintCount", "1"); // Source terrain is still a native terrain hint.
            result = segment(client, actors, endpoint(actor), point(157, -9), "sweep");
            available(result, true);
            equal(result, "geometryBounds", rect(-93, -59, 300, 100));
            equal(result, "excludedTokenId", actor.getId().toString());
            equal(result, "mode", "sweep");
            available(line(client, transformed, point(100, 95), point(140, 95)), true);
            available(line(client, transformed, point(100, 85), point(140, 85)), false);
            check(legacy.toDto().getTokenShape().equals("UnknownLegacyShape"), "legacy shape fixture intact before query");
            available(line(client, legacyZone, point(0, 16), point(70, 16)), true);
            check(legacy.toDto().getTokenShape().equals("UnknownLegacyShape"), "native mask inspection must not normalize legacy token shape");
            // Intersecting 300 strips each would produce 89,401 holes in their union.
            // Both source Areas are small; reject before constructing the expanded union.
            workLimit(line(client, crossed, point(0, 0), point(1200, 1200)), "union_pairs", "MBL", 32768, 1440000);
            available(line(client, smallCross, point(0, 10), point(40, 10)), true);
            available(line(client, smallCross, point(0, 10), point(10, 10)), false);
            // A broad envelope retains all the contours, so the original limits
            // and their diagnostics must survive an unsuccessful focused retry.
            workLimit(line(client, mapPathLimit, point(-10000, -10000), point(10000, 10000)), "map_path", "PIT_VBL", 16384, 16385);
            workLimit(line(client, tokenPathLimit, point(-10000, -10000), point(10000, 10000)), "token_path", "HILL_VBL", 16384, 16385);
            workLimit(line(client, transformedPathLimit, point(-10000, -10000), point(10000, 10000)), "transformed_path", "COVER_VBL", 16384, 16385);
            workLimit(line(client, unionPathLimit, point(-10000, -10000), point(10000, 10000)), "union_path", "MBL", 16384, 16385);
            available(line(client, mapPathLimit, point(-10, -10), point(-5, -5)), false);
            // A geometrically distant token still needs a bounded native transform.
            workLimit(line(client, transformedPathLimit, point(-10000, -10000), point(-9995, -9995)), "transformed_path", "COVER_VBL", 16384, 16385);
            available(line(client, unionPathLimit, point(-10, -10), point(-5, -5)), false);
            workLimit(line(client, tokenPathLimit, point(-10, -10), point(-5, -5)), "token_path", "HILL_VBL", 16384, 16385);
            workLimit(line(client, scanLimit, point(-10, -10), point(-5, -5)), "map_path", "MBL", 16384, 16385);
            // The selector spends 16,370 paths on the map and ten on the
            // distant token. Reading the unchanged five-path subset again
            // would exhaust its allowance even though there is no merge.
            available(line(client, nearScanLimit, point(-5, 4), point(10, 4)), true);
            available(line(client, nearScanLimit, point(-5, 3), point(3, -5)), false);
            workLimit(line(client, curved, point(-10, -10), point(-5, -5)), "map_path", "MBL", 16384, 16385);
            // The thin remote donut's individually valid rings collapse onto each
            // other under native precision reduction. The remote location cannot
            // justify reporting the segment as clear.
            workLimit(line(client, collapsedRounding, point(-10, -10), point(-5, -5)), "map_path", "MBL", 16384, 16385);
            sameMovement(line(client, focusedTransform, point(100, 95), point(140, 95)),
                    line(client, transformed, point(100, 95), point(140, 95)), true);
            sameMovement(line(client, focusedTransform, point(100, 85), point(140, 85)),
                    line(client, transformed, point(100, 85), point(140, 85)), false);

            sameMovement(line(client, seamDense, point(-5, -5), point(65, -5)),
                    line(client, seamSparse, point(-5, -5), point(65, -5)), false);
            sameMovement(line(client, seamDense, point(-5, 15), point(65, 15)),
                    line(client, seamSparse, point(-5, 15), point(65, 15)), true);
            sameMovement(line(client, seamDense, point(-5, 5), point(65, 5)),
                    line(client, seamSparse, point(-5, 5), point(65, 5)), true);
            sameMovement(line(client, seamDense, point(-5, 10), point(65, 10)),
                    line(client, seamSparse, point(-5, 10), point(65, 10)), true);
            // Even a pre-existing seam is ambiguous if precision moves its edges.
            workLimit(line(client, movedSeam, point(-5, -5), point(65, -5)), "map_path", "MBL", 16384, 16385);
            // The exception requires independent shells without holes in the input.
            workLimit(line(client, seamWithHole, point(-5, -5), point(65, -5)), "map_path", "MBL", 16384, 16385);
            // The map's subset can merge the same seam when another native input
            // exists. It still has to prove equality at both native precisions.
            sameMovement(line(client, seamWithToken, point(-5, 15), point(65, 15)),
                    line(client, seamSparse, point(-5, 15), point(65, 15)), true);
            sameMovement(line(client, seamWithToken, point(-5, -5), point(65, -5)),
                    line(client, seamSparse, point(-5, -5), point(65, -5)), false);

            // This 6,202-edge map and its four-edge token inputs exhaust the
            // cross-area preflight at the second token (24,808 + 24,824).
            // Preserve that first witness when the focused query is also too broad.
            check(horizontalSeam(pairSeam.getMaskTopology(Zone.TopologyType.MBL), 0, false), "pair-budget map retains its shared edge");
            workLimit(line(client, pairSeam, point(-10000, -10000), point(10000, 10000)), "union_pairs", "MBL", 32768, 49632);
            sameMovement(line(client, pairSeam, point(-5, -5), point(65, -5)),
                    line(client, pairReference, point(-5, -5), point(65, -5)), false);
            // The diagonal's envelope meets one of the seam-connected shells,
            // while the line itself stays outside. This exercises the merge
            // proof for a clear result as well as the blocked probes below.
            sameMovement(line(client, pairSeam, point(-5, 3), point(3, -5)),
                    line(client, pairReference, point(-5, 3), point(3, -5)), false);
            sameMovement(line(client, pairSeam, point(-5, 10), point(65, 10)),
                    line(client, pairReference, point(-5, 10), point(65, 10)), true);
            sameMovement(line(client, pairSeam, point(40, 20), point(40, 20)),
                    line(client, pairReference, point(40, 20), point(40, 20)), true);
            check(horizontalSeam(pairSeam.getMaskTopology(Zone.TopologyType.MBL), 0, false),
                    "multi-input movement queries preserve the raw map contours");

            // Compare the focused result against the same nearby native geometry
            // without the distant clutter. Point, line, and full sweep must agree.
            sameMovement(line(client, dense, point(-43, -9), point(-10, -9)),
                    line(client, sparse, point(-43, -9), point(-10, -9)), true);
            sameMovement(line(client, dense, endpoint(denseActor), point(157, -9)),
                    line(client, sparse, endpoint(sparseActor), point(157, -9)), false);
            sameMovement(segment(client, dense, endpoint(denseActor), point(157, -9), "sweep"),
                    segment(client, sparse, endpoint(sparseActor), point(157, -9), "sweep"), true);
            sameMovement(line(client, dense, point(40, 40), point(40, 44)),
                    line(client, sparse, point(40, 40), point(40, 44)), true);
            sameMovement(line(client, dense, point(41, 42), point(41, 42)),
                    line(client, sparse, point(41, 42), point(41, 42)), true);
            sameMovement(line(client, dense, point(160, -9), point(160, -9)),
                    line(client, sparse, point(160, -9), point(160, -9)), false);
            sameMovement(line(client, dense, point(260, 0), point(340, 0)),
                    line(client, sparse, point(260, 0), point(340, 0)), false);
            policy.setVblBlocksMove(true);
            client.setServerPolicy(policy);
            sameMovement(line(client, dense, point(260, 0), point(340, 0)),
                    line(client, sparse, point(260, 0), point(340, 0)), true);
            policy.setVblBlocksMove(false);
            client.setServerPolicy(policy);
            // Entire enclosing contours, holes and nested islands survive selection.
            sameMovement(line(client, dense, point(550, 0), point(570, 0)),
                    line(client, sparse, point(550, 0), point(570, 0)), false);
            sameMovement(line(client, dense, point(590, 0), point(610, 0)),
                    line(client, sparse, point(590, 0), point(610, 0)), true);
            sameMovement(line(client, dense, point(510, 0), point(530, 0)),
                    line(client, sparse, point(510, 0), point(530, 0)), true);
            sameMovement(line(client, dense, point(805, 5), point(807, 5)),
                    line(client, sparse, point(805, 5), point(807, 5)), true);
            sameMovement(line(client, dense, point(900, 95), point(940, 95)),
                    line(client, sparse, point(900, 95), point(940, 95)), true);
            sameMovement(line(client, dense, point(1000, 16), point(1070, 16)),
                    line(client, sparse, point(1000, 16), point(1070, 16)), true);

            result = line(client, terrain, point(0, 16), point(70, 16));
            available(result, false); // BLOCK terrain is a hint, separate from topology.
            equal(result, "terrainHintCount", "4");
            equal(result, "terrainUnavailable", "1");
            var hints = result.getAsJsonArray("terrainHints");
            equal(hint(hints, add), "operation", "ADD");
            equal(hint(hints, add), "value", "1.5");
            equal(hint(hints, block), "operation", "BLOCK");
            equal(hint(hints, block), "value", "null");
            equal(hint(hints, multiply), "operation", "MULTIPLY");
            equal(hint(hints, multiply), "value", "2");
            equal(hint(hints, free), "operation", "FREE");
            equal(hint(hints, free), "value", "null");
            check(Double.isNaN(invalid.getTerrainModifier()), "invalid terrain unchanged");
            result = line(client, capped, point(0, 0), point(70, 0));
            available(result, true);
            equal(result, "wallContactCount", "66");
            equal(result, "wallContactsTruncated", "true");
            check(result.getAsJsonArray("wallContacts").size() == 64, "wall cap");
            equal(contact(result.getAsJsonArray("wallContacts"), soleBlocker), "movementModifier", "ForceBoth");
            equal(result, "terrainHintCount", "65");
            equal(result, "terrainHintsTruncated", "true");
            check(result.getAsJsonArray("terrainHints").size() == 64, "terrain cap");

            result = line(client, walls, "{\"cellX\":0,\"cellY\":0}", point(32, 16));
            equal(result, "start", point(32, 16));
            available(result, false);
            available(line(client, gridless, point(0, 0), point(30, 40)), false);
            unavailable(line(client, gridless, "{\"cellX\":0,\"cellY\":0}", point(30, 40)), "gridless");
            unavailable(line(client, iso, point(0, 0), point(30, 40)), "unsupported_grid");
            unavailable(line(client, huge, endpoint(invalidActor), point(0, 0)), "invalid_geometry");
            rejects(() -> segment(client, walls, point(0, 0), point(10, 10), "sweep"), IllegalArgumentException.class);
            rejects(() -> line(client, walls, endpoint(actor), point(0, 0)), IllegalArgumentException.class);
            rejects(() -> line(client, walls, "{\"x\":1000001,\"y\":0}", point(0, 0)), IllegalArgumentException.class);
            rejects(() -> segment(client, walls, point(0, 0), point(10, 10), "unknown"), IllegalArgumentException.class);
            var oversized = new Zone() {
                @Override public int getTokenCount() { return 4097; }
                @Override public List<Token> getAllTokens() { throw new AssertionError("Oversized token list allocated"); }
            };
            oversized.setGrid(new SquareGrid());
            var oversizedResult = GSON.toJsonTree(NativeTopology.checkSegment(client, campaign, oversized,
                    query(oversized, point(0, 0), point(10, 10), null))).getAsJsonObject();
            workLimit(oversizedResult, "token_count", "null", 4096, 4097);
            try {
                var policyField = MapToolClient.class.getDeclaredField("serverPolicy");
                policyField.setAccessible(true);
                var savedPolicy = policyField.get(client);
                try {
                    policyField.set(client, null);
                    unavailable(line(client, walls, point(0, 0), point(10, 10)), "missing_policy");
                } finally {
                    policyField.set(client, savedPolicy);
                }
            } catch (ReflectiveOperationException error) {
                throw new AssertionError(error);
            }
            client.getPlayer().setRole(Player.Role.PLAYER);
            rejects(() -> line(client, walls, point(0, 0), point(10, 10)), IllegalStateException.class);
            client.getPlayer().setRole(Player.Role.GM);
            check(baseline.equals(campaign.toDto()) && selectionBaseline.equals(NativeAdapter.selection.state()),
                    "obstruction queries preserve campaign and selection");
            check(horizontalSeam(seamDense.getMaskTopology(Zone.TopologyType.MBL), 0, false)
                    && horizontalSeam(movedSeam.getMaskTopology(Zone.TopologyType.MBL), 0, true)
                    && horizontalSeam(seamWithHole.getMaskTopology(Zone.TopologyType.MBL), 0, false)
                    && horizontalSeam(seamWithToken.getMaskTopology(Zone.TopologyType.MBL), 0, false),
                    "obstruction queries leave the raw seam contours intact");
            check(!client.getServerPolicy().getVblBlocksMove(), "obstruction leaves native policy unchanged");
            disconnected(client, walls);
            check(StageOne.failure.get() == null, "obstruction queries leave passive runtime responsive");
        });
    }

    private static Wall wall(Zone zone, int x1, int y1, int x2, int y2, Wall.Data data) {
        var walls = zone.getWalls();
        var before = walls.getWalls().toList();
        walls.string(new Point2D.Double(x1, y1), builder -> builder.push(new Point2D.Double(x2, y2), data));
        return walls.getWalls().filter(item -> !before.contains(item)).findFirst().orElseThrow();
    }

    private static Area area(int x, int y, int width, int height) { return new Area(new Rectangle(x, y, width, height)); }

    private static Area disjointRectangles(int count) {
        var path = new Path2D.Double();
        for (int i = 0; i < count; i++)
            path.append(new Rectangle((i % 100) * 4, (i / 100) * 4, 1, 1), false);
        return new Area(path);
    }

    private static Area distantRectangles(int count, int offset) {
        var path = new Path2D.Double();
        for (int i = 0; i < count; i++)
            path.append(new Rectangle(offset + (i % 100) * 40, offset + (i / 100) * 40, 8, 8), false);
        return new Area(path);
    }

    private static Area donut(double inset) {
        var donut = area(20000, 20000, 10, 10);
        donut.subtract(new Area(new Rectangle2D.Double(20000 + inset, 20000 + inset,
                10 - 2 * inset, 10 - 2 * inset)));
        return donut;
    }

    private static Area seamMask(int left, double shortHeight, boolean hole) {
        return seamMask(left, shortHeight, hole, false);
    }

    private static Area seamMask(int left, double shortHeight, boolean hole, boolean pairLimit) {
        // At the first sweep row in JDK Area construction, the tall rectangle
        // and 511 short rectangles create 1024 links. The next sweep row flushes
        // intermediate contours, introducing a horizontal seam in the tall box.
        var path = new Path2D.Double();
        path.append(new Rectangle2D.Double(left, 0, 30, 30), false);
        for (int i = 0; i < 511; i++)
            path.append(new Rectangle2D.Double(1000 + i * 3, 0, 1, shortHeight), false);
        for (int i = 0; i < (pairLimit ? 1036 : 1200); i++)
            path.append(new Rectangle2D.Double(3000 + (i % 100) * 3, 100 + (i / 100) * 3, 1, 1), false);
        if (pairLimit) {
            // Six additional boundary edges make exactly 6,202 edges in total.
            path.moveTo(9000, 9000);
            path.lineTo(9000, 9004);
            path.lineTo(9002, 9004);
            path.lineTo(9002, 9002);
            path.lineTo(9004, 9002);
            path.lineTo(9004, 9000);
            path.closePath();
        }
        if (hole) path.append(donut(1), false);
        return new Area(path);
    }

    static Zone seamZone(Campaign campaign, Zone.TopologyType maskType, int left, double shortHeight, boolean hole) {
        return seamZone(campaign, maskType, seamMask(left, shortHeight, hole));
    }

    static Zone pairSeamZone(Campaign campaign, Zone.TopologyType maskType, int left) {
        var zone = seamZone(campaign, maskType, seamMask(left, 10, false, true));
        seamToken(zone, maskType, 5000, 5000);
        seamToken(zone, maskType, 6000, 6000);
        return zone;
    }

    static void seamToken(Zone zone, Zone.TopologyType type, int x, int y) {
        var token = token(zone, "Medium", x, y);
        token.setSnapToGrid(false);
        token.setSnapToScale(false);
        token.setWidth(20);
        token.setHeight(10);
        token.setShape(Token.TokenShape.TOP_DOWN);
        token.setFacing(-90);
        token.setMaskTopology(type, area(0, 0, 20, 10));
    }

    private static Zone seamZone(Campaign campaign, Zone.TopologyType maskType, Area raw) {
        // Supply the exact native Area without another authoring operation that
        // might normalize its shared edge before the query reads it.
        var zone = new Zone() {
            @Override public Area getMaskTopology(TopologyType type) {
                return type == maskType ? raw : super.getMaskTopology(type);
            }
        };
        zone.setName("Synthetic seam map");
        zone.setWidth(0);
        zone.setHeight(0);
        zone.setBackgroundPaint(new DrawableColorPaint(0));
        zone.setGrid(new SquareGrid());
        zone.getGrid().setSize(50);
        zone.getGrid().setOffset(7, -9);
        zone.setUnitsPerCell(2.5);
        campaign.putZone(zone);
        return zone;
    }

    static boolean horizontalSeam(Area area, int left, boolean moved) {
        var horizontalEdges = new ArrayList<double[]>();
        var path = area.getPathIterator(null);
        var coordinate = new double[6];
        int ring = 0;
        int localContours = 0;
        double firstX = 0, firstY = 0, lastX = 0, lastY = 0;
        while (!path.isDone()) {
            int kind = path.currentSegment(coordinate);
            switch (kind) {
                case PathIterator.SEG_MOVETO -> {
                    ring++;
                    firstX = lastX = coordinate[0];
                    firstY = lastY = coordinate[1];
                    if (firstX >= left && firstX <= left + 30 && firstY >= 0 && firstY <= 30) localContours++;
                }
                case PathIterator.SEG_LINETO, PathIterator.SEG_CLOSE -> {
                    double x = coordinate[0], nextY = coordinate[1];
                    if (kind == PathIterator.SEG_CLOSE) {
                        x = firstX;
                        nextY = firstY;
                    }
                    if (lastY == nextY && lastX >= left && lastX <= left + 30 && x >= left && x <= left + 30 && lastX != x
                            && (lastY != Math.rint(lastY)) == moved)
                        horizontalEdges.add(new double[] { ring, lastY, Math.min(lastX, x), Math.max(lastX, x) });
                    lastX = x;
                    lastY = nextY;
                }
                default -> throw new AssertionError("Linear seam fixture expected");
            }
            path.next();
        }
        if (localContours != 2) return false;
        for (var a : horizontalEdges)
            for (var b : horizontalEdges)
                if (a[0] != b[0] && a[1] == b[1] && Math.max(a[2], b[2]) < Math.min(a[3], b[3])) return true;
        return false;
    }

    private static Token localMovementMasks(Zone zone) {
        var actor = token(zone, "Large", -93, -59);
        actor.setMaskTopology(Zone.TopologyType.MBL, area(0, 0, 31, 17));
        mask(zone, Zone.TopologyType.MBL, 40, 41, 2, 3);
        mask(zone, Zone.TopologyType.WALL_VBL, 300, -4, 2, 8);

        var enclosing = area(500, -100, 200, 200);
        enclosing.subtract(area(520, -80, 160, 160));
        enclosing.add(area(595, -5, 10, 10));
        zone.updateMaskTopology(enclosing, false, Zone.TopologyType.MBL);

        // The query touches the map mask, which overlaps the first token mask,
        // which overlaps the second. All are separate native union inputs.
        mask(zone, Zone.TopologyType.MBL, 800, 0, 20, 10);
        for (int x : List.of(815, 830)) {
            var chain = token(zone, "Medium", x, 0);
            chain.setSnapToGrid(false);
            chain.setSnapToScale(false);
            chain.setWidth(20);
            chain.setHeight(10);
            chain.setShape(Token.TokenShape.TOP_DOWN);
            chain.setFacing(-90);
            chain.setMaskTopology(Zone.TopologyType.MBL, area(0, 0, 20, 10));
        }

        rotatedMask(zone, 900, 100);

        var legacyFixture = token(zone, "Medium", 1007, -9);
        legacyFixture.setFacing(0);
        legacyFixture.setMaskTopology(Zone.TopologyType.MBL, area(0, 0, 31, 17));
        zone.putToken(Token.fromDto(legacyFixture.toDto().toBuilder().setTokenShape("UnknownLegacyShape").build()));
        return actor;
    }

    private static void rotatedMask(Zone zone, int x, int y) {
        var rotated = token(zone, "Medium", x, y);
        rotated.setSnapToGrid(false);
        rotated.setSnapToScale(false);
        rotated.setWidth(20);
        rotated.setHeight(10);
        rotated.setScaleX(2);
        rotated.setScaleY(2);
        rotated.setShape(Token.TokenShape.TOP_DOWN);
        rotated.setFacing(0);
        rotated.setMaskTopology(Zone.TopologyType.MBL, area(0, 0, 20, 10));
    }

    private static void sameMovement(JsonObject focused, JsonObject ordinary, boolean blocked) {
        available(ordinary, blocked);
        available(focused, blocked);
        for (String field : List.of("geometryBounds", "maskContacts", "vblBlocksMovement"))
            check(focused.get(field).equals(ordinary.get(field)), "focused segment agrees with ordinary " + field);
    }

    private static void mask(Zone zone, Zone.TopologyType type, int x, int y, int width, int height) {
        zone.updateMaskTopology(area(x, y, width, height), false, type);
    }

    private static Token terrain(Zone zone, Token.TerrainModifierOperation operation, double value, int x, int y) {
        var result = token(zone, "Medium", x, y);
        result.setTerrainModifierOperation(operation);
        result.setTerrainModifier(value);
        return result;
    }

    private static JsonObject mapQuery(Zone zone) {
        var result = new JsonObject();
        result.addProperty("mapId", zone.getId().toString());
        return result;
    }

    private static String endpoint(Token token) { return "{\"tokenId\":\"" + token.getId() + "\"}"; }

    private static String point(int x, int y) { return "{\"x\":" + x + ",\"y\":" + y + "}"; }

    private static String rect(int x, int y, int width, int height) {
        return "{\"x\":" + x + ",\"y\":" + y + ",\"width\":" + width + ",\"height\":" + height + "}";
    }

    private static JsonObject query(Zone zone, String from, String to, String mode) {
        var parameters = mapQuery(zone);
        parameters.add("from", JsonParser.parseString(from));
        parameters.add("to", JsonParser.parseString(to));
        if (mode != null) parameters.addProperty("mode", mode);
        return parameters;
    }

    private static JsonObject line(MapToolClient client, Zone zone, String from, String to) {
        return segment(client, zone, from, to, null);
    }

    private static JsonObject segment(MapToolClient client, Zone zone, String from, String to, String mode) {
        var result = GSON.toJsonTree(NativeAdapter.execute(client, "check_movement_segment", query(zone, from, to, mode))).getAsJsonObject();
        check(!result.toString().contains("must not be exposed"), "obstruction result excludes unrelated token properties");
        return result;
    }

    private static JsonObject contact(JsonArray contacts, Wall wall) {
        return contacts.asList().stream().map(JsonElement::getAsJsonObject)
                .filter(item -> item.get("fromId").getAsString().equals(wall.from().toString())
                        && item.get("toId").getAsString().equals(wall.to().toString())).findFirst().orElseThrow();
    }

    private static JsonObject maskContact(JsonArray contacts, String type) {
        return contacts.asList().stream().map(JsonElement::getAsJsonObject)
                .filter(item -> item.get("type").getAsString().equals(type)).findFirst().orElseThrow();
    }

    private static JsonObject hint(JsonArray hints, Token token) {
        return hints.asList().stream().map(JsonElement::getAsJsonObject)
                .filter(item -> item.get("tokenId").getAsString().equals(token.getId().toString())).findFirst().orElseThrow();
    }

    private static void available(JsonObject result, boolean blocked) {
        equal(result, "status", "available");
        equal(result, "blocked", Boolean.toString(blocked));
        check(!result.has("workLimit"), "available segment omits work limit diagnostics");
    }

    private static void unavailable(JsonObject result, String status) {
        equal(result, "status", status);
        equal(result, "blocked", "null");
        equal(result, "maskContacts", "[]");
        equal(result, "wallContacts", "[]");
        equal(result, "wallContactCount", "0");
        equal(result, "terrainHints", "[]");
        equal(result, "terrainHintCount", "0");
        check(result.has("workLimit") == status.equals("work_limit"), "segment diagnostics occur only for work_limit");
    }

    static void workLimit(JsonObject result, String reason, String type, long limit, long attempted) {
        equal(result, "status", "work_limit");
        var detail = result.getAsJsonObject("workLimit");
        check(detail.size() == 4, "work limit diagnostics are compact");
        equal(detail, "reason", reason);
        equal(detail, "topologyType", type);
        equal(detail, "limit", Long.toString(limit));
        equal(detail, "attempted", Long.toString(attempted));
        if (result.has("blocked")) unavailable(result, "work_limit");
    }

    private static void disconnected(MapToolClient client, Zone zone) {
        try {
            var output = new java.io.StringWriter();
            var protocol = NativeAdapter.class.getDeclaredField("protocol");
            protocol.setAccessible(true);
            protocol.set(null, new java.io.PrintWriter(output));
            var respond = NativeAdapter.class.getDeclaredMethod("respond", MapToolClient.class, String.class);
            respond.setAccessible(true);
            respond.invoke(null, client, GSON.toJson(Map.of("id", "segment", "operation", "check_movement_segment",
                    "parameters", query(zone, point(0, 0), point(20, 0), null))));
            var result = JsonParser.parseString(output.toString()).getAsJsonObject();
            equal(result, "success", "false");
            equal(result.getAsJsonObject("error"), "code", "state_unavailable");
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }
}
