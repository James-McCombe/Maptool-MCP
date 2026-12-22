// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.*;
import java.awt.EventQueue;
import java.util.List;
import java.util.Map;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.walker.WalkerMetric;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.ServerPolicy;
import static net.rptools.maptool.headless.NativeSpatialTests.*;

final class NativeDistancesTests {
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();

    static void run(MapToolClient client) throws Exception {
        EventQueue.invokeAndWait(() -> {
            var campaign = new Campaign();
            var square = zone(campaign, new SquareGrid());
            var origin = token(square, "Large", -93, -59);
            var touch = token(square, "Medium", 7, -59);
            touch.setName("🚩".repeat(260));
            touch.setVisible(true);
            var hidden = token(square, "Medium", 7, -9);
            hidden.setVisible(false);
            hidden.setLayer(Zone.Layer.GM);
            var far = token(square, "Medium", 107, 91);
            far.setVisible(true);
            var free = token(square, "Medium", 7, -59);
            free.setSnapToGrid(false);
            free.setSnapToScale(false);
            free.setVisible(true);
            var malformed = token(square, "Medium", 7, -59);
            malformed.setSnapToScale(false);
            malformed.setWidth(0);
            malformed.setVisible(true);

            var horizontal = zone(campaign, new HexGridHorizontal());
            var hex = hexToken(horizontal, -2, -1);
            var vertical = zone(campaign, new HexGridVertical());
            var verticalHex = hexToken(vertical, -1, -2);
            var gridless = zone(campaign, new GridlessGrid());
            var noGridToken = token(gridless, null, -10, 20);
            noGridToken.setSnapToScale(false);
            noGridToken.setSnapToGrid(false);
            var iso = zone(campaign, new IsometricGrid());
            var zeroScale = zone(campaign, new SquareGrid());
            zeroScale.setUnitsPerCell(0);
            var wideZone = zone(campaign, new SquareGrid());
            var wide = syntheticWideFootprint(wideZone, 520);
            var wideSibling = token(wideZone, "Synthetic wide", 7, 41);

            client.setCampaign(campaign);
            client.getPlayer().setRole(Player.Role.GM);
            var policy = new ServerPolicy();
            policy.setMovementMetric(null);
            client.setServerPolicy(policy);
            unavailable(distance(client, square, endpoint(origin), endpoint(far), null), "missing_policy");
            policy.setMovementMetric(WalkerMetric.ONE_TWO_ONE);
            client.setServerPolicy(policy);
            NativeAdapter.execute(client, "set_current_map", mapQuery(horizontal));
            var selectionQuery = mapQuery(horizontal);
            selectionQuery.add("tokenIds", GSON.toJsonTree(List.of(hex.getId().toString())));
            NativeAdapter.execute(client, "select_tokens", selectionQuery);
            var baseline = campaign.toDto();
            var baselineSelection = NativeAdapter.selection.state();

            var result = distance(client, square, endpoint(origin), endpoint(far), null);
            equal(result, "campaignId", campaign.getId().toString());
            equal(result, "mapId", square.getId().toString());
            equal(result, "from", endpoint(origin));
            equal(result, "to", endpoint(far));
            equal(result, "gridType", "square");
            equal(result, "metric", "grid");
            equal(result, "gridMetric", "ONE_TWO_ONE");
            equal(result, "unitsPerCell", "2.5");
            measured(result, 4.0, 10.0);
            // Native 2x2 occupancy overlaps a point in the far corner of the footprint.
            measured(distance(client, square, endpoint(origin), cell(-1, 0), "grid"), 0.0, 0.0);
            measured(distance(client, square, point(-92, -58), cell(0, 1), "grid"), 3.0, 7.5);
            policy.setMovementMetric(WalkerMetric.MANHATTAN);
            client.setServerPolicy(policy);
            result = distance(client, square, endpoint(origin), endpoint(far), "grid");
            equal(result, "gridMetric", "MANHATTAN");
            measured(result, 5.0, 12.5);
            policy.setMovementMetric(WalkerMetric.ONE_TWO_ONE);
            client.setServerPolicy(policy);
            result = distance(client, square, endpoint(origin), endpoint(far), "center");
            equal(result, "gridMetric", "null");
            measured(result, null, Math.sqrt(175 * 175 + 125 * 125) / 20);
            measured(distance(client, square, endpoint(origin), endpoint(far), "bounds"), null, Math.sqrt(12500) / 20);
            measured(distance(client, square, endpoint(origin), endpoint(touch), "bounds"), null, 0);
            measured(distance(client, square, cell(0, 0), point(32, 16), "center"), null, 0);
            unavailable(distance(client, square, endpoint(origin), endpoint(free), "grid"), "unsnapped");
            measured(distance(client, square, endpoint(origin), endpoint(free), "bounds"), null, 0);
            unavailable(distance(client, square, endpoint(origin), endpoint(malformed), "bounds"), "invalid_geometry");

            result = distance(client, horizontal, endpoint(hex), cell(-1, 0), "grid");
            equal(result, "gridMetric", "hex");
            measured(result, 0.0, 0.0);
            measured(distance(client, horizontal, cell(-2, -1), cell(-1, 0), "grid"), 1.0, 2.5);
            measured(distance(client, vertical, endpoint(verticalHex), cell(0, -1), "grid"), 0.0, 0.0);
            measured(distance(client, gridless, point(0, 0), point(30, 40), "center"), null, 2.5);
            measured(distance(client, gridless, endpoint(noGridToken), point(21, 37), "bounds"), null, 0);
            unavailable(distance(client, gridless, point(0, 0), point(30, 40), "grid"), "gridless");
            unavailable(distance(client, gridless, cell(0, 0), point(30, 40), "center"), "gridless");
            unavailable(distance(client, iso, point(0, 0), point(30, 40), "center"), "unsupported_grid");
            unavailable(distance(client, zeroScale, point(0, 0), point(30, 40), "center"), "invalid_scale");
            unavailable(distance(client, wideZone, endpoint(wide), endpoint(wideSibling), "grid"), "work_limit");

            var radius = json("{\"origin\":" + endpoint(origin) + ",\"radius\":2.5}");
            var area = search(client, square, radius);
            areaCounts(area, "available", 2, 2, false);
            ids(area, List.of(touch, hidden).stream().map(t -> t.getId().toString()).sorted().toList());
            for (var match : area.getAsJsonArray("tokens")) {
                var compact = match.getAsJsonObject();
                check(compact.keySet().equals(java.util.Set.of("tokenId", "name", "distance")), "compact result keys");
                equal(compact, "distance", "2.5");
            }
            radius.addProperty("limit", 1);
            area = search(client, square, radius);
            areaCounts(area, "available", 2, 2, true);
            check(area.getAsJsonArray("tokens").size() == 1, "search output limit");
            radius.addProperty("visible", true);
            radius.addProperty("layer", "TOKEN");
            radius.addProperty("includeDetails", true);
            area = search(client, square, radius);
            areaCounts(area, "available", 1, 2, false);
            ids(area, List.of(touch.getId().toString()));
            var detail = area.getAsJsonArray("tokens").get(0).getAsJsonObject();
            equal(detail, "layer", "TOKEN");
            equal(detail, "visible", "true");
            equal(detail, "x", "7");
            equal(detail, "y", "-59");
            check(detail.get("name").getAsString().equals("🚩".repeat(256)), "bounded Unicode token name");

            var rectangle = json("{\"rectangle\":{\"x\":-93,\"y\":-59,\"width\":100,\"height\":100}}");
            area = search(client, square, rectangle);
            equal(area, "metric", "rectangle");
            equal(area, "gridMetric", "null");
            areaCounts(area, "available", 4, 1, false);
            ids(area, List.of(origin, touch, hidden, free).stream().map(t -> t.getId().toString()).sorted().toList());
            for (var match : area.getAsJsonArray("tokens")) equal(match.getAsJsonObject(), "distance", "null");
            areaCounts(search(client, zeroScale, rectangle), "available", 0, 0, false);
            areaCounts(search(client, square, json("{\"origin\":" + endpoint(origin) + ",\"radius\":0,\"metric\":\"bounds\"}")),
                    "available", 3, 1, false);
            areaCounts(search(client, square, json("{\"origin\":" + endpoint(free) + ",\"radius\":100}")), "unsnapped", 0, 0, false);
            areaCounts(search(client, wideZone, json("{\"origin\":" + endpoint(wide) + ",\"radius\":1000}")), "work_limit", 0, 0, false);
            // Prove the cap is checked before the native zone allocates its token list.
            var oversized = new Zone() {
                @Override public int getTokenCount() { return 4097; }
                @Override public List<Token> getAllTokens() { throw new AssertionError("Oversized token list allocated"); }
            };
            oversized.setGrid(new SquareGrid());
            oversized.getGrid().setSize(50);
            oversized.setUnitsPerCell(2.5);
            areaCounts(GSON.toJsonTree(NativeDistances.findTokens(client, campaign, oversized, rectangle)).getAsJsonObject(),
                    "work_limit", 0, 0, false);

            for (String invalid : List.of("{}", "null", "{\"x\":0}", "{\"x\":0,\"y\":1,\"cellX\":2}",
                    "{\"x\":1000001,\"y\":0}", "{\"x\":0.5,\"y\":0}", "{\"x\":\"0\",\"y\":0}", endpoint(noGridToken))) {
                rejects(() -> distance(client, square, invalid, point(0, 0), null), IllegalArgumentException.class);
            }
            rejects(() -> distance(client, square, point(0, 0), point(0, 0), "wrong"), IllegalArgumentException.class);
            for (String invalid : List.of("{\"origin\":{\"x\":0,\"y\":0},\"radius\":-1}",
                    "{\"origin\":{\"x\":0,\"y\":0},\"radius\":1,\"limit\":51}",
                    "{\"origin\":{\"x\":0,\"y\":0},\"radius\":1,\"visible\":\"true\"}",
                    "{\"rectangle\":{\"x\":0,\"y\":0,\"width\":0,\"height\":1}}",
                    "{\"rectangle\":{\"x\":0,\"y\":0,\"width\":1,\"height\":1},\"metric\":\"center\"}")) {
                rejects(() -> search(client, square, json(invalid)), IllegalArgumentException.class);
            }
            client.getPlayer().setRole(Player.Role.PLAYER);
            rejects(() -> distance(client, square, endpoint(origin), endpoint(far), "grid"), IllegalStateException.class);
            rejects(() -> search(client, square, rectangle), IllegalStateException.class);
            client.getPlayer().setRole(Player.Role.GM);
            check(baseline.equals(campaign.toDto()) && baselineSelection.equals(NativeAdapter.selection.state()), "distance/search state preservation");
            check(client.getServerPolicy().getMovementMetric() == WalkerMetric.ONE_TWO_ONE, "server policy preserved");
            disconnected(client, square, origin, far);
            check(StageOne.failure.get() == null, "distance queries leave passive runtime responsive");
        });
    }

    private static JsonObject json(String value) { return JsonParser.parseString(value).getAsJsonObject(); }

    private static String endpoint(Token token) { return "{\"tokenId\":\"" + token.getId() + "\"}"; }

    private static String point(int x, int y) { return "{\"x\":" + x + ",\"y\":" + y + "}"; }

    private static String cell(int x, int y) { return "{\"cellX\":" + x + ",\"cellY\":" + y + "}"; }

    private static JsonObject mapQuery(Zone zone) {
        var result = new JsonObject();
        result.addProperty("mapId", zone.getId().toString());
        return result;
    }

    private static JsonObject distanceQuery(Zone zone, String from, String to, String metric) {
        var result = mapQuery(zone);
        result.add("from", JsonParser.parseString(from));
        result.add("to", JsonParser.parseString(to));
        if (metric != null) result.addProperty("metric", metric);
        return result;
    }

    private static JsonObject distance(MapToolClient client, Zone zone, String from, String to, String metric) {
        return GSON.toJsonTree(NativeAdapter.execute(client, "get_distance", distanceQuery(zone, from, to, metric))).getAsJsonObject();
    }

    private static JsonObject search(MapToolClient client, Zone zone, JsonObject parameters) {
        var query = parameters.deepCopy();
        query.addProperty("mapId", zone.getId().toString());
        var result = GSON.toJsonTree(NativeAdapter.execute(client, "find_tokens_in_area", query)).getAsJsonObject();
        check(!result.toString().contains("must not be exposed"), "area excludes unrelated token data");
        return result;
    }

    private static void measured(JsonObject result, Double cells, double distance) {
        equal(result, "status", "available");
        if (cells == null) equal(result, "cells", "null");
        else equal(result, "cells", cells.toString());
        check(Math.abs(result.get("distance").getAsDouble() - distance) < 1e-9, "distance expected " + distance + ", got " + result);
    }

    private static void unavailable(JsonObject result, String status) {
        equal(result, "status", status);
        equal(result, "cells", "null");
        equal(result, "distance", "null");
    }

    private static void areaCounts(JsonObject result, String status, int matched, int unavailable, boolean truncated) {
        equal(result, "status", status);
        equal(result, "matched", Integer.toString(matched));
        equal(result, "unavailable", Integer.toString(unavailable));
        equal(result, "truncated", Boolean.toString(truncated));
        check(result.getAsJsonArray("tokens").size() <= matched, "bounded matches");
    }

    private static void ids(JsonObject result, List<String> ids) {
        var actual = result.getAsJsonArray("tokens").asList().stream()
                .map(item -> item.getAsJsonObject().get("tokenId").getAsString()).toList();
        check(actual.equals(ids), "expected ordered token IDs " + ids + ", got " + actual);
    }

    private static void disconnected(MapToolClient client, Zone zone, Token origin, Token far) {
        try {
            var output = new java.io.StringWriter();
            var protocol = NativeAdapter.class.getDeclaredField("protocol");
            protocol.setAccessible(true);
            protocol.set(null, new java.io.PrintWriter(output));
            var respond = NativeAdapter.class.getDeclaredMethod("respond", MapToolClient.class, String.class);
            respond.setAccessible(true);
            for (String operation : List.of("get_distance", "find_tokens_in_area")) {
                var parameters = operation.equals("get_distance") ? distanceQuery(zone, endpoint(origin), endpoint(far), null)
                        : mapQuery(zone);
                if (operation.equals("find_tokens_in_area")) {
                    parameters.add("origin", json(endpoint(origin)));
                    parameters.addProperty("radius", 100);
                }
                respond.invoke(null, client, GSON.toJson(Map.of("id", operation, "operation", operation, "parameters", parameters)));
            }
            check(output.toString().lines().map(line -> JsonParser.parseString(line).getAsJsonObject())
                    .filter(response -> !response.get("success").getAsBoolean()
                            && response.getAsJsonObject("error").get("code").getAsString().equals("state_unavailable"))
                    .count() == 2, "IPC rejects disconnected distance and area queries");
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }
}
