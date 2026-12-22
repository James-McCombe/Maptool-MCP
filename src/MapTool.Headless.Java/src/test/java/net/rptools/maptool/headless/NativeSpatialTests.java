// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.*;
import java.awt.EventQueue;
import java.awt.Point;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.player.Player;

final class NativeSpatialTests {
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();

    static void run(MapToolClient client) throws Exception {
        EventQueue.invokeAndWait(() -> {
            var campaign = new Campaign();
            var square = zone(campaign, new SquareGrid());
            square.setWidth(1200);
            square.setHeight(800);
            square.setBoard(-30, 15);
            square.setMapAsset(new MD5Key("0123456789abcdef0123456789abcdef"));
            var large = token(square, "Large", -93, -59);
            var free = token(square, "Medium", -29, 13);
            free.setSnapToGrid(false);
            free.setSnapToScale(false);
            free.setScaleX(2);
            free.setScaleY(0.5);
            var nativeSize = token(square, "Medium", 7, -9);
            nativeSize.setSnapToScale(false);
            var malformed = token(square, "Medium", 7, -9);
            malformed.setSnapToScale(false);
            malformed.setWidth(0);
            var extremePosition = token(square, "Medium", Integer.MAX_VALUE, Integer.MIN_VALUE);
            var extremeScale = token(square, "Medium", 7, -9);
            extremeScale.setSnapToScale(false);
            extremeScale.setScaleX(Double.MAX_VALUE);
            var extremeOffsetZone = zone(campaign, new SquareGrid());
            extremeOffsetZone.getGrid().setOffset(Integer.MIN_VALUE, Integer.MAX_VALUE);
            var extremeOffsetToken = token(extremeOffsetZone, "Medium", 0, 0);

            var horizontal = zone(campaign, new HexGridHorizontal());
            var horizontalEven = hexToken(horizontal, -2, -2);
            var horizontalOdd = hexToken(horizontal, -2, -1);
            var vertical = zone(campaign, new HexGridVertical());
            var verticalEven = hexToken(vertical, -2, -2);
            var verticalOdd = hexToken(vertical, -1, -2);
            var noGrid = zone(campaign, new GridlessGrid());
            var gridless = token(noGrid, null, -29, 13);
            gridless.setSnapToGrid(false);
            gridless.setSnapToScale(false);
            var iso = zone(campaign, new IsometricGrid());
            var isometric = token(iso, null, 7, -9);
            var manyCells = zone(campaign, new SquareGrid());
            var wide = syntheticWideFootprint(manyCells, 260);

            client.setCampaign(campaign);
            client.getPlayer().setRole(Player.Role.GM);
            NativeAdapter.execute(client, "set_current_map", query(horizontal, null));
            var selectionQuery = query(horizontal, null);
            selectionQuery.add("tokenIds", GSON.toJsonTree(List.of(horizontalEven.getId().toString())));
            NativeAdapter.execute(client, "select_tokens", selectionQuery);
            var baseline = campaign.toDto();
            var baselineSelection = NativeAdapter.selection.state();

            var map = mapGeometry(client, square);
            identity(map, campaign, square, null);
            equal(map, "coordinateSpace", "zone_pixels");
            equal(map, "mapDimensions", "{\"status\":\"unbounded\",\"storedWidth\":1200,\"storedHeight\":800}");
            equal(map, "board", "{\"x\":-30,\"y\":15,\"imagePresent\":true}");
            equal(map, "grid", "{\"type\":\"square\",\"size\":50,\"offsetX\":7,\"offsetY\":-9,"
                    + "\"unitsPerCell\":2.5,\"cellWidth\":50,\"cellHeight\":50,\"occupiedCellsSupported\":true}");
            var footprint = footprint(client, square, large);
            identity(footprint, campaign, square, large);
            equal(footprint, "coordinateSpace", "zone_pixels");
            equal(footprint, "gridType", "square");
            equal(footprint, "position", "{\"x\":-93,\"y\":-59}");
            equal(footprint, "dimensions", "{\"width\":31,\"height\":17}");
            equal(footprint, "snapToGrid", "true");
            equal(footprint, "snapToScale", "true");
            equal(footprint, "footprint", "{\"name\":\"Large\",\"scale\":1}");
            equal(footprint, "footprintBoundsStatus", "available");
            equal(footprint, "footprintBounds", rect(-93, -59, 100, 100));
            occupied(footprint, "[[-2,-1],[-2,0],[-1,-1],[-1,0]]", rect(-93, -59, 100, 100));

            footprint = footprint(client, square, free);
            equal(footprint, "footprintBounds", rect(-29, 13, 62, 8));
            unavailable(footprint, "unsnapped");
            footprint = footprint(client, square, nativeSize);
            equal(footprint, "footprintBoundsStatus", "available");
            unavailable(footprint, "unsnapped");
            footprint = footprint(client, square, malformed);
            equal(footprint, "footprintBoundsStatus", "invalid_geometry");
            equal(footprint, "footprintBounds", "null");
            footprint = footprint(client, square, extremePosition);
            equal(footprint, "footprintBoundsStatus", "invalid_geometry");
            equal(footprint, "footprintBounds", "null");
            unavailable(footprint, "invalid_geometry");
            footprint = footprint(client, square, extremeScale);
            equal(footprint, "footprintBoundsStatus", "invalid_geometry");
            equal(footprint, "footprintBounds", "null");
            footprint = footprint(client, extremeOffsetZone, extremeOffsetToken);
            equal(footprint, "footprintBoundsStatus", "invalid_geometry");
            equal(footprint, "footprintBounds", "null");
            unavailable(footprint, "invalid_geometry");

            checkHex(client, horizontal, horizontalEven, "hex_horizontal", "[[-2,-2],[-2,-1],[-1,-2]]");
            checkHex(client, horizontal, horizontalOdd, "hex_horizontal", "[[-2,-1],[-1,-1],[-1,0]]");
            checkHex(client, vertical, verticalEven, "hex_vertical", "[[-2,-2],[-2,-1],[-1,-2]]");
            checkHex(client, vertical, verticalOdd, "hex_vertical", "[[-1,-2],[-1,-1],[0,-1]]");
            map = mapGeometry(client, noGrid);
            equal(map, "mapDimensions", "{\"status\":\"unbounded\",\"storedWidth\":0,\"storedHeight\":0}");
            equal(map.getAsJsonObject("board"), "imagePresent", "false");
            equal(map.getAsJsonObject("grid"), "type", "gridless");
            equal(map.getAsJsonObject("grid"), "occupiedCellsSupported", "false");
            equal(map.getAsJsonObject("grid"), "cellWidth", "null");
            equal(map.getAsJsonObject("grid"), "cellHeight", "null");
            footprint = footprint(client, noGrid, gridless);
            equal(footprint, "footprintBoundsStatus", "available");
            equal(footprint, "footprintBounds", rect(-29, 13, 31, 17));
            unavailable(footprint, "gridless");
            equal(mapGeometry(client, iso).getAsJsonObject("grid"), "type", "isometric");
            footprint = footprint(client, iso, isometric);
            equal(footprint, "footprintBoundsStatus", "unsupported_grid");
            unavailable(footprint, "unsupported_grid");

            var occupancy = footprint(client, manyCells, wide).getAsJsonObject("occupiedCells");
            equal(occupancy, "status", "available");
            equal(occupancy, "truncated", "true");
            equal(occupancy, "count", "260");
            equal(occupancy, "bounds", rect(7, -9, 13000, 50));
            var cells = occupancy.getAsJsonArray("cells");
            check(cells.size() == 256, "wide footprint response limit");
            for (int x = 0; x < 256; x++) {
                check(cells.get(x).equals(JsonParser.parseString(point(x, 0))), "wide footprint sorted cell " + x);
            }

            for (String operation : List.of("get_map_geometry", "get_token_footprint")) {
                var missingMap = query(square, large);
                missingMap.addProperty("mapId", new GUID().toString());
                rejects(() -> NativeAdapter.execute(client, operation, missingMap), IllegalArgumentException.class);
                var malformedMap = query(square, large);
                malformedMap.addProperty("mapId", false);
                rejects(() -> NativeAdapter.execute(client, operation, malformedMap), IllegalArgumentException.class);
                client.getPlayer().setRole(Player.Role.PLAYER);
                rejects(() -> NativeAdapter.execute(client, operation, query(square, large)), IllegalStateException.class);
                client.getPlayer().setRole(Player.Role.GM);
            }
            rejects(() -> footprint(client, horizontal, large), IllegalArgumentException.class);
            rejects(() -> NativeAdapter.execute(client, "get_token_footprint", query(square, null)), IllegalArgumentException.class);
            check(baseline.equals(campaign.toDto()) && baselineSelection.equals(NativeAdapter.selection.state()),
                    "campaign and current selection preserved by geometry queries");
            disconnected(client, square, large);
            check(StageOne.failure.get() == null, "spatial queries left passive runtime responsive");
        });
    }

    static Zone zone(Campaign campaign, Grid grid) {
        var zone = new Zone();
        zone.setName("Shared map name");
        zone.setWidth(0);
        zone.setHeight(0);
        zone.setBackgroundPaint(new DrawableColorPaint(0));
        zone.setGrid(grid);
        grid.setSize(50);
        grid.setOffset(7, -9);
        zone.setUnitsPerCell(2.5);
        campaign.putZone(zone);
        return zone;
    }

    static Token token(Zone zone, String footprintName, int x, int y) {
        var token = new Token();
        token.setName("Shared token name");
        token.setLayer(Zone.Layer.TOKEN);
        token.setX(x);
        token.setY(y);
        token.setWidth(31);
        token.setHeight(17);
        token.setSnapToGrid(true);
        token.setSnapToScale(true);
        if (footprintName != null) {
            token.setFootprint(zone.getGrid(), zone.getGrid().getFootprints().stream()
                    .filter(size -> size.getName().equals(footprintName)).findFirst().orElseThrow());
        }
        token.setProperty("FixtureSecret", "must not be exposed");
        zone.putToken(token);
        return token;
    }

    static Token hexToken(Zone zone, int x, int y) {
        // Native centers place the fixture away from ambiguous hex edges. Expected
        // occupied cells are literal reference coordinates, including odd negative axes.
        var center = zone.getGrid().convert(new CellPoint(x, y));
        return token(zone, "Large", center.x, center.y);
    }

    static Token syntheticWideFootprint(Zone zone, int count) {
        var offsets = new Point[count - 1];
        for (int i = 0; i < offsets.length; i++) offsets[i] = new Point(i + 1, 0);
        var footprint = new TokenFootprint("Synthetic wide", offsets);
        try {
            // Built-in tables have no preset this large. Replace only this detached
            // fixture's table to exercise the output and work caps using native occupancy.
            var field = Grid.class.getDeclaredField("footprintList");
            field.setAccessible(true);
            var presets = new ArrayList<>(zone.getGrid().getFootprints());
            presets.add(footprint);
            field.set(zone.getGrid(), presets);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
        return token(zone, footprint.getName(), 7, -9);
    }

    private static JsonObject query(Zone zone, Token token) {
        var query = new JsonObject();
        query.addProperty("mapId", zone.getId().toString());
        if (token != null) query.addProperty("tokenId", token.getId().toString());
        return query;
    }

    private static JsonObject mapGeometry(MapToolClient client, Zone zone) {
        return GSON.toJsonTree(NativeAdapter.execute(client, "get_map_geometry", query(zone, null))).getAsJsonObject();
    }

    private static JsonObject footprint(MapToolClient client, Zone zone, Token token) {
        var result = GSON.toJsonTree(NativeAdapter.execute(client, "get_token_footprint", query(zone, token))).getAsJsonObject();
        check(!result.toString().contains("must not be exposed"), "spatial result excludes token properties");
        return result;
    }

    private static void identity(JsonObject result, Campaign campaign, Zone zone, Token token) {
        equal(result, "campaignId", campaign.getId().toString());
        equal(result, "mapId", zone.getId().toString());
        if (token != null) equal(result, "tokenId", token.getId().toString());
    }

    private static void checkHex(MapToolClient client, Zone zone, Token token, String type, String expected) {
        var grid = mapGeometry(client, zone).getAsJsonObject("grid");
        equal(grid, "type", type);
        equal(grid, "occupiedCellsSupported", "true");
        var result = footprint(client, zone, token);
        equal(result, "gridType", type);
        var occupancy = result.getAsJsonObject("occupiedCells");
        equal(occupancy, "status", "available");
        equal(occupancy, "count", "3");
        equal(occupancy, "truncated", "false");
        checkCells(occupancy, expected);
        check(occupancy.get("bounds").isJsonObject(), "hex bounds present");
        equal(result, "footprintBoundsStatus", "available");
    }

    private static void occupied(JsonObject result, String expected, String bounds) {
        var occupancy = result.getAsJsonObject("occupiedCells");
        equal(occupancy, "status", "available");
        equal(occupancy, "count", Integer.toString(JsonParser.parseString(expected).getAsJsonArray().size()));
        equal(occupancy, "truncated", "false");
        checkCells(occupancy, expected);
        equal(occupancy, "bounds", bounds);
    }

    private static void checkCells(JsonObject occupancy, String expected) {
        var list = new JsonArray();
        for (var coordinate : JsonParser.parseString(expected).getAsJsonArray()) {
            var xy = coordinate.getAsJsonArray();
            list.add(JsonParser.parseString(point(xy.get(0).getAsInt(), xy.get(1).getAsInt())));
        }
        check(list.equals(occupancy.get("cells")), "occupied cell order and coordinates: " + occupancy);
    }

    private static void unavailable(JsonObject result, String status) {
        equal(result, "occupiedCells", "{\"status\":\"" + status
                + "\",\"count\":null,\"truncated\":false,\"cells\":[],\"bounds\":null}");
    }

    private static String point(int x, int y) {
        return "{\"x\":" + x + ",\"y\":" + y + "}";
    }

    private static String rect(int x, int y, int width, int height) {
        return "{\"x\":" + x + ",\"y\":" + y + ",\"width\":" + width + ",\"height\":" + height + "}";
    }

    static void equal(JsonObject result, String field, String expected) {
        var actual = result.get(field);
        JsonElement value;
        if (expected.startsWith("{") || expected.startsWith("[") || expected.equals("true")
                || expected.equals("false") || expected.equals("null") || expected.matches("-?\\d+(\\.\\d+)?")) {
            value = JsonParser.parseString(expected);
        } else {
            value = new JsonPrimitive(expected);
        }
        check(value.equals(actual), field + " expected " + value + ", got " + actual);
    }

    static void rejects(Runnable action, Class<? extends RuntimeException> errorType) {
        try {
            action.run();
            throw new AssertionError("Expected " + errorType.getSimpleName());
        } catch (RuntimeException error) {
            check(errorType.isInstance(error), "expected " + errorType.getSimpleName() + ", got " + error);
        }
    }

    private static void disconnected(MapToolClient client, Zone zone, Token token) {
        try {
            var output = new java.io.StringWriter();
            var protocol = NativeAdapter.class.getDeclaredField("protocol");
            protocol.setAccessible(true);
            protocol.set(null, new java.io.PrintWriter(output));
            var respond = NativeAdapter.class.getDeclaredMethod("respond", MapToolClient.class, String.class);
            respond.setAccessible(true);
            for (String operation : List.of("get_map_geometry", "get_token_footprint")) {
                var parameters = query(zone, operation.equals("get_map_geometry") ? null : token);
                respond.invoke(null, client, GSON.toJson(Map.of("id", operation, "operation", operation, "parameters", parameters)));
            }
            check(output.toString().lines().map(line -> JsonParser.parseString(line).getAsJsonObject())
                    .filter(response -> !response.get("success").getAsBoolean()
                            && response.getAsJsonObject("error").get("code").getAsString().equals("state_unavailable"))
                    .count() == 2, "IPC rejects disconnected geometry queries");
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
}
