// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.*;
import java.awt.EventQueue;
import java.awt.Rectangle;
import java.awt.geom.Area;
import java.awt.geom.Point2D;
import java.util.List;
import java.util.Map;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.*;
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
            unavailable(line(client, crossed, point(0, 0), point(1200, 1200)), "work_limit");
            available(line(client, smallCross, point(0, 10), point(40, 10)), true);
            available(line(client, smallCross, point(0, 10), point(10, 10)), false);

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
            unavailable(oversizedResult, "work_limit");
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
    }

    private static void unavailable(JsonObject result, String status) {
        equal(result, "status", status);
        equal(result, "blocked", "null");
        equal(result, "maskContacts", "[]");
        equal(result, "wallContacts", "[]");
        equal(result, "wallContactCount", "0");
        equal(result, "terrainHints", "[]");
        equal(result, "terrainHintCount", "0");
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
