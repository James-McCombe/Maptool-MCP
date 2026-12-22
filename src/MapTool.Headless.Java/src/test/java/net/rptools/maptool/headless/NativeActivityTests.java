// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.*;
import java.awt.EventQueue;
import java.util.*;
import net.rptools.maptool.client.ClientMessageHandler;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.proto.*;

/** Synthetic inbound DTOs and queries against the native model and its activity history. */
final class NativeActivityTests {
    private final MapToolClient client;
    private final ClientMessageHandler handler;
    private final Zone zone = new Zone();
    private final Token first = new Token();
    private final Token second = new Token();
    private final String mapId = zone.getId().toString();
    private final String tokenId = first.getId().toString();
    private final Gson gson = new Gson();

    private NativeActivityTests(MapToolClient client) {
        this.client = client;
        handler = new ClientMessageHandler(client);
    }

    static void run(MapToolClient client) throws Exception {
        var test = new NativeActivityTests(client);
        EventQueue.invokeAndWait(test::exercise);
    }

    private void exercise() {
        client.getPlayer().setRole(Player.Role.GM);
        zone.setName("Activity property fixture");
        zone.setGrid(new SquareGrid());
        zone.setBackgroundPaint(new DrawableColorPaint(0));
        first.setName("Goblin Cook");
        first.setProperty("Health", "14");
        first.setProperty("Status", "ready");
        first.setProperty("Private", "UNREQUESTED_VALUE");
        first.setProperty("Nullable", null);
        second.setName("Other token");
        receive(Message.newBuilder().setPutZoneMsg(PutZoneMsg.newBuilder()
                .setZone(zone.toDto())));

        String start = cursor(page("{}"));
        put(first.toDto(), false);
        put(second.toDto(), false);
        String baseline = cursor(page("{}"));
        for (int i = 0; i < 9; i++) {
            switch (i) {
                case 3 -> set("Health", "11");
                case 7 -> set("Status", "tired");
                default -> set("Private", "UNREQUESTED_VALUE");
            }
        }
        var all = page(baseline, "{}");
        check(events(all).size() == 9, "nine notifications retained");
        var changed = page(baseline, "{propertyChangesOnly:true,properties:['Health','Status']}");
        check(events(changed).size() == 2, "only two notifications have actual changes");
        check(change(event(changed, 0), "Health").getAsJsonObject("previous").get("value").getAsString().equals("14"),
                "health before");
        check(change(event(changed, 1), "Status").getAsJsonObject("current").get("value").getAsString().equals("tired"),
                "status after");
        check(!all.toString().contains("UNREQUESTED_VALUE") && !all.toString().contains("propertyChanges\""),
                "default excludes values");
        check(!changed.toString().contains("UNREQUESTED_VALUE"), "selected detail excludes other values");
        var wrongCase = page(baseline, "{propertyChangesOnly:true,properties:['health']}");
        check(event(wrongCase, 0).getAsJsonArray("propertyChanges").isEmpty()
                && names(event(wrongCase, 0)).equals(List.of("Health")), "exact stored names for projection");

        var one = page(baseline, "{propertyChangesOnly:true,limit:1}");
        check(events(one).size() == 1 && one.get("hasMore").getAsBoolean(), "filtered first forward page");
        var two = page(cursor(one), "{propertyChangesOnly:true,limit:1}");
        check(events(two).size() == 1 && !two.get("hasMore").getAsBoolean()
                && cursor(two).equals(cursor(all)), "filtered second page advances through trailing no-ops");
        check(page(baseline, "{propertyChangesOnly:true,limit:1}").equals(one), "independent reader");
        var latest = page("{propertyChangesOnly:true,limit:1}");
        check(latest.get("gapReason").getAsString().equals("initial_truncated")
                && event(latest, 0).equals(event(two, 0)), "latest matching initial page");
        check(events(page(start, "{types:['token_added'],tokenId:'" + tokenId + "'}")).size() == 1,
                "type and token filters compose");
        var zero = page(start, "{types:['initiative_updated']}");
        check(events(zero).isEmpty() && cursor(zero).equals(cursor(all)), "zero matches advance");

        String detailStart = cursor(all);
        set("Nullable", "");
        set("Absent", "");
        reset("Absent");
        reset("Nullable");
        reset("NeverStored");
        var states = page(detailStart, "{properties:['Nullable','Absent']}");
        side(change(event(states, 0), "Nullable"), "previous", "null", null);
        side(change(event(states, 0), "Nullable"), "current", "value", "");
        side(change(event(states, 1), "Absent"), "previous", "absent", null);
        side(change(event(states, 2), "Absent"), "previous", "value", "");
        side(change(event(states, 2), "Absent"), "current", "absent", null);
        side(change(event(states, 3), "Nullable"), "current", "absent", null);
        check(comparison(event(states, 4)).equals("unchanged"), "absent reset no-op");

        String beforeMove = cursor(states);
        var replacement = actual().toDto().toBuilder().setX(30).setY(60)
                .putProperties("Health", "9").putProperties("Private", "NEW_PRIVATE").build();
        put(replacement, false);
        put(replacement.toBuilder().putProperties("Status", "alert").build(), true);
        var updates = page(beforeMove, "{properties:['Health','Status'],propertyChangesOnly:true}");
        check(events(updates).size() == 2 && event(updates, 0).get("type").getAsString().equals("token_moved")
                && event(updates, 0).get("x").getAsInt() == 30 && event(updates, 0).get("fromX").getAsInt() == 0,
                "put combines movement and property changes");
        check(names(event(updates, 0)).equals(List.of("Health", "Private"))
                && event(updates, 0).getAsJsonArray("propertyChanges").size() == 1
                && !updates.toString().contains("NEW_PRIVATE"), "replacement projection");
        side(change(event(updates, 1), "Status"), "current", "value", "alert");
        check(actual().getProperty("Health").equals("9") && actual().getProperty("Status").equals("alert")
                && actual().getProperty("Private").equals("NEW_PRIVATE"), "native replacements applied");
        String caseStart = cursor(updates);
        set("hEALTH", "8");
        var spelling = event(page(caseStart, "{properties:['Health','hEALTH']}"), 0);
        String stored = actual().getPropertyNamesRaw().stream().filter(n -> n.equalsIgnoreCase("Health")).findFirst().orElseThrow();
        check(names(spelling).contains(stored) && actual().getProperty("Health").equals("8"), "native stored spelling observed");
        side(change(spelling, stored), "current", "value", "8");

        String initStart = cursor(page("{}"));
        initiative(0);
        initiative(1);
        var previous = page(initStart, "{types:['initiative_updated'],tokenId:'" + tokenId + "'}");
        check(events(previous).size() == 2
                && event(previous, 1).get("previousTokenId").getAsString().equals(tokenId)
                && event(previous, 1).get("tokenId").getAsString().equals(second.getId().toString()),
                "initiative token filter includes previous actor");
        check(events(page(initStart, "{propertyChangesOnly:true}")).isEmpty(), "initiative has no property comparison");

        largeProperties();
        nonStringProperties();
        bounds();
        gapsAndAuthorization(start);
    }

    private void largeProperties() {
        var original = actual().toDto();
        String large = jsonText(1024 * 1024);
        String changedLarge = large.substring(0, large.length() - 1) + "\n";
        var builder = original.toBuilder().clearProperties()
                .putProperties("Inventory", jsonText(4210))
                .putProperties("Features", jsonText(4386))
                .putProperties("Actor", jsonText(12215))
                .putProperties("SceneData", jsonText(120 * 1024))
                .putProperties("LargeData", large)
                .putProperties("TempHP", "0");
        for (int i = 0; i < 35; i++) builder.putProperties("Field" + i, "fixture");
        var fixture = builder.build();
        put(fixture, false);
        check(actual().getPropertyNamesRaw().size() == 41, "large fixture stored name count");
        String moveStart = cursor(page("{}"));
        var moved = fixture.toBuilder().setX(fixture.getX() + 50).build();
        put(moved, false);
        var movement = event(page(moveStart, "{}"), 0);
        check(movement.get("type").getAsString().equals("token_moved")
                && comparison(movement).equals("unchanged") && names(movement).isEmpty()
                && events(page(moveStart, "{propertyChangesOnly:true}")).isEmpty(),
                "identical large properties on serialized movement are unchanged");

        String editStart = cursor(page("{}"));
        builder = moved.toBuilder().putProperties("TempHP", "1");
        for (int i = 0; i < 25; i++) builder.putProperties("Default" + i, "");
        var edited = builder.build();
        put(edited, true);
        put(edited, true);
        var edits = page(editStart, "{propertyChangesOnly:true,properties:['TempHP','Default0']}");
        check(events(edits).size() == 1 && comparison(event(edits, 0)).equals("changed")
                && names(event(edits, 0)).size() == 26, "editor materialized defaults and small property change");
        side(change(event(edits, 0), "TempHP"), "previous", "value", "0");
        side(change(event(edits, 0), "TempHP"), "current", "value", "1");
        side(change(event(edits, 0), "Default0"), "previous", "absent", null);
        side(change(event(edits, 0), "Default0"), "current", "null", null);

        String largeStart = cursor(page("{}"));
        var changed = edited.toBuilder().putProperties("LargeData", changedLarge).build();
        put(changed, true);
        var compact = event(page(largeStart, "{propertyChangesOnly:true}"), 0);
        check(comparison(compact).equals("changed") && names(compact).equals(List.of("LargeData"))
                && !compact.has("propertyChanges"), "large same-length last-character change has compact name");
        var detail = event(page(largeStart, "{properties:['LargeData']}"), 0);
        side(change(detail, "LargeData"), "previous", "omitted", null);
        side(change(detail, "LargeData"), "current", "omitted", null);

        var parameters = new JsonObject();
        parameters.addProperty("mapId", mapId);
        parameters.addProperty("tokenId", tokenId);
        var namesOnly = gson.toJsonTree(NativeAdapter.execute(client, "get_token_details", parameters)).getAsJsonObject();
        check(namesOnly.getAsJsonArray("propertyNames").size() == 66
                && namesOnly.getAsJsonObject("properties").size() == 0,
                "token details exposes stored names without raw property values");
        var requested = new JsonArray();
        requested.add("LargeData");
        parameters.add("properties", requested);
        var selected = gson.toJsonTree(NativeAdapter.execute(client, "get_token_details", parameters)).getAsJsonObject();
        var selectedValues = selected.getAsJsonObject("properties");
        check(selectedValues.keySet().equals(Set.of("LargeData"))
                && selectedValues.get("LargeData").getAsString().equals(changedLarge),
                "token details returns complete selected large value including trailing whitespace");

        // Reserve actual ordinary lengths even at the comparison key-count limit.
        // This string includes non-ASCII characters and supplementary code points.
        String unicode = "{\"payload\":\"" + "\u00E9\uD83D\uDE00".repeat(48 * 1024) + "\"} \t";
        String changedUnicode = unicode.substring(0, unicode.length() - 1) + "\n";
        builder = original.toBuilder().clearProperties().putProperties("ALarge", unicode)
                .putProperties("ZZTail", "old");
        for (int i = 0; i < 510; i++) builder.putProperties("ZField" + i, "x");
        var dense = builder.build();
        put(dense, false);
        String denseStart = cursor(page("{}"));
        var denseMoved = dense.toBuilder().setX(dense.getX() + 50).build();
        put(denseMoved, false);
        put(denseMoved.toBuilder().putProperties("ALarge", changedUnicode)
                .putProperties("ZZTail", "new").build(), true);
        var denseEvents = page(denseStart, "{properties:['ALarge','ZZTail']}");
        check(actual().getPropertyNamesRaw().size() == 512
                && comparison(event(denseEvents, 0)).equals("unchanged")
                && names(event(denseEvents, 0)).isEmpty()
                && comparison(event(denseEvents, 1)).equals("changed")
                && names(event(denseEvents, 1)).equals(List.of("ALarge", "ZZTail")),
                "large first property and ordinary tail compare at maximum key count");
        side(change(event(denseEvents, 1), "ALarge"), "previous", "omitted", null);
        side(change(event(denseEvents, 1), "ALarge"), "current", "omitted", null);
        side(change(event(denseEvents, 1), "ZZTail"), "current", "value", "new");
        requested = new JsonArray();
        requested.add("ALarge");
        parameters.add("properties", requested);
        selected = gson.toJsonTree(NativeAdapter.execute(client, "get_token_details", parameters)).getAsJsonObject();
        check(selected.getAsJsonObject("properties").get("ALarge").getAsString().equals(changedUnicode),
                "selected unicode property preserved through serialized edit and detail query");

        // Two equal-length MiB values consume more than their available combined
        // allowance when another shared key still needs an ordinary comparison.
        var budget = original.toBuilder().clearProperties().putProperties("ALarge", large)
                .putProperties("BLarge", large).putProperties("ZSmall", "old")
                .putProperties("ZBoundary", "a".repeat(4096)).build();
        put(budget, false);
        String before = cursor(page("{}"));
        put(budget.toBuilder().putProperties("ALarge", changedLarge)
                .putProperties("BLarge", changedLarge).putProperties("ZSmall", "new")
                .putProperties("ZBoundary", "a".repeat(4095) + "b").build(), false);
        var exhausted = event(page(before, "{properties:['ALarge','BLarge','ZSmall']}"), 0);
        check(comparison(exhausted).equals("incomplete")
                && names(exhausted).equals(List.of("ALarge", "ZBoundary", "ZSmall")),
                "budget reserves later ordinary comparisons through 4096 units");
        side(change(exhausted, "ALarge"), "current", "omitted", null);
        side(change(exhausted, "ZSmall"), "previous", "value", "old");
        side(change(exhausted, "ZSmall"), "current", "value", "new");

        int maximumWork = 512 * 4096;
        String boundary = jsonText(maximumWork);
        set("Setter", boundary);
        String setterStart = cursor(page("{}"));
        set("Setter", boundary.substring(0, boundary.length() - 1) + "\n");
        var setter = event(page(setterStart, "{properties:['Setter']}"), 0);
        check(comparison(setter).equals("changed") && names(setter).equals(List.of("Setter")),
                "single comparison at exact work boundary");
        side(change(setter, "Setter"), "current", "omitted", null);
        String tooLarge = boundary + " ";
        set("Setter", tooLarge);
        var sameInstance = new HashMap<String, Object>();
        NativePropertyChanges.compare(actual(), actual()).addTo(sameInstance);
        check(sameInstance.get("propertyComparison").equals("unchanged"), "identity needs no comparison work");
        setterStart = cursor(page("{}"));
        set("Setter", tooLarge.substring(0, tooLarge.length() - 1) + "\n");
        setter = event(page(setterStart, "{propertyChangesOnly:true}"), 0);
        check(comparison(setter).equals("incomplete") && names(setter).isEmpty(),
                "single comparison above work boundary");
        setterStart = cursor(page("{}"));
        String nameBoundary = "N".repeat(256);
        set(nameBoundary, "accepted");
        set(nameBoundary + "X", "applied");
        var nameEvents = page(setterStart, "{propertyChangesOnly:true}");
        check(comparison(event(nameEvents, 0)).equals("changed")
                && names(event(nameEvents, 0)).equals(List.of(nameBoundary))
                && comparison(event(nameEvents, 1)).equals("incomplete")
                && names(event(nameEvents, 1)).isEmpty()
                && actual().getProperty(nameBoundary + "X").equals("applied"),
                "name limit remains independent of property comparison work");
        put(original, false);
    }

    private static String jsonText(int length) {
        String prefix = "{\"items\":[";
        String item = "{\"id\":\"fixture\",\"count\":1,\"tags\":[\"synthetic\"]},";
        String tail = "{\"padding\":\"";
        String suffix = "\"}]} ";
        int payloadLength = length - prefix.length() - tail.length() - suffix.length();
        return prefix + item.repeat(payloadLength / item.length()) + tail
                + "x".repeat(payloadLength % item.length()) + suffix;
    }

    private static void nonStringProperties() {
        // Raw local properties can be objects. Never evaluate them to compare or retain values.
        var opaque = new Object() {
            @Override public boolean equals(Object other) { throw new AssertionError("object comparison"); }
            @Override public int hashCode() { throw new AssertionError("object hashing"); }
            @Override public String toString() { throw new AssertionError("object conversion"); }
        };
        var before = new Token();
        var after = new Token();
        before.setProperty("Opaque", opaque);
        after.setProperty("Opaque", opaque);
        var fields = new HashMap<String, Object>();
        NativePropertyChanges.compare(before, after).addTo(fields);
        check("unchanged".equals(fields.get("propertyComparison")), "shared object identity");
        after.setProperty("Opaque", new Object());
        NativePropertyChanges.compare(before, after).addTo(fields);
        check("incomplete".equals(fields.get("propertyComparison"))
                && List.of().equals(fields.get("changedProperties")), "opaque comparison stays unknown");
        after.resetProperty("Opaque");
        NativePropertyChanges.compare(before, after).addTo(fields);
        check(List.of(Map.of("name", "Opaque", "previous", Map.of("state", "omitted"),
                "current", Map.of("state", "absent"))).equals(fields.get("propertyChanges")),
                "known removal retains no object");
    }

    private void bounds() {
        String before = cursor(page("{}"));
        set("Oversized", "a".repeat(513));
        set("Uncertain", "b".repeat(4097));
        set("Uncertain", "c".repeat(4097));
        var oversized = page(before, "{properties:['Oversized','Uncertain'],propertyChangesOnly:true}");
        side(change(event(oversized, 0), "Oversized"), "current", "omitted", null);
        check(comparison(event(oversized, 2)).equals("changed") && names(event(oversized, 2)).equals(List.of("Uncertain")),
                "same length oversized strings compare exactly within work budget");
        side(change(event(oversized, 2), "Uncertain"), "previous", "omitted", null);
        side(change(event(oversized, 2), "Uncertain"), "current", "omitted", null);
        String longPrevious = cursor(oversized);
        set("Oversized", "short");
        var shortened = event(page(longPrevious, "{properties:['Oversized']}"), 0);
        side(change(shortened, "Oversized"), "previous", "omitted", null);
        side(change(shortened, "Oversized"), "current", "value", "short");
        String budget = cursor(page("{}"));
        var replacement = actual().toDto().toBuilder();
        var requests = new ArrayList<String>();
        for (int i = 0; i < 10; i++) {
            String name = "Budget" + i;
            requests.add(name);
            replacement.putProperties(name, "\uD83D\uDE00".repeat(256));
        }
        put(replacement.build(), false);
        var budgetEvent = event(page(budget, "{properties:" + gson.toJson(requests) + "}"), 0);
        int retained = names(budgetEvent).stream().mapToInt(String::length).sum();
        int omitted = 0;
        for (var detail : budgetEvent.getAsJsonArray("propertyChanges")) {
            var current = detail.getAsJsonObject().getAsJsonObject("current");
            if (current.has("value")) {
                int length = current.get("value").getAsString().length();
                check(length == 512, "whole value at exact UTF-16 side cap");
                retained += length;
            } else {
                check(current.get("state").getAsString().equals("omitted"), "budget omission");
                omitted++;
            }
        }
        check(omitted > 0 && retained <= 4096, "event UTF-16 retention budget");
        String many = cursor(page("{}"));
        replacement = actual().toDto().toBuilder();
        for (int i = 0; i < 33; i++) replacement.putProperties("Extra" + i, "added");
        put(replacement.build(), true);
        var manyEvent = event(page(many, "{propertyChangesOnly:true}"), 0);
        check(comparison(manyEvent).equals("incomplete") && names(manyEvent).size() == 32, "changed-name bound");
        String enormous = cursor(page("{}"));
        replacement = actual().toDto().toBuilder();
        for (int i = 0; i < 513; i++) replacement.putProperties("Mass" + i, "stored");
        put(replacement.build(), false);
        set("Mass1", "applied");
        var unknown = page(enormous, "{propertyChangesOnly:true}");
        check(events(unknown).size() == 2 && comparison(event(unknown, 0)).equals("incomplete")
                && names(event(unknown, 0)).isEmpty() && comparison(event(unknown, 1)).equals("incomplete")
                && actual().getProperty("Mass1").equals("applied"), "raw-name limit does not block native updates");
    }

    private void gapsAndAuthorization(String start) {
        for (int i = 0; i < 128; i++)
            receive(Message.newBuilder().setUpdateTokenPropertyMsg(UpdateTokenPropertyMsg.newBuilder()
                    .setZoneGuid(mapId).setTokenGuid(tokenId).setProperty(TokenUpdateDto.setXY)
                    .addValues(TokenPropertyValueDto.newBuilder().setIntValue(i))
                    .addValues(TokenPropertyValueDto.newBuilder().setIntValue(9))));
        var expired = page(start, "{types:['initiative_updated'],propertyChangesOnly:true}");
        check(expired.get("gapReason").getAsString().equals("history_expired") && events(expired).isEmpty(),
                "expiration despite empty matches");
        check(page("{types:['initiative_updated']}").get("gapReason").getAsString().equals("initial_truncated"),
                "initial expiration despite empty matches");
        check(page(UUID.randomUUID() + ":0", "{propertyChangesOnly:true}").get("gapReason").getAsString().equals("cursor_reset"),
                "reset despite filtering");
        var tooMany = new ArrayList<String>();
        for (int i = 0; i < 17; i++) tooMany.add("Field" + i);
        rejects(() -> page("{properties:" + gson.toJson(tooMany) + "}"), IllegalArgumentException.class);
        rejects(() -> page("{properties:['" + "x".repeat(257) + "']}"), IllegalArgumentException.class);
        for (String bad : List.of("{types:[]}", "{types:['unknown']}", "{types:['token_updated','token_updated']}",
                "{tokenId:''}", "{tokenId:1}", "{propertyChangesOnly:'true'}", "{properties:[]}",
                "{properties:['x','x']}", "{properties:[1]}", "{properties:[' ']}", "{limit:1.5}",
                "{after:'invalid'}", "{after:'" + cursor(expired).split(":")[0] + ":9999'}"))
            rejects(() -> page(bad), IllegalArgumentException.class);
        var campaign = client.getCampaign().toDto();
        var selection = NativeAdapter.selection.state();
        page("{limit:50,properties:['Private','Health']}");
        client.getPlayer().setRole(Player.Role.PLAYER);
        rejects(() -> page("{}"), IllegalStateException.class);
        client.getPlayer().setRole(Player.Role.GM);
        check(campaign.equals(client.getCampaign().toDto()) && selection.equals(NativeAdapter.selection.state()),
                "query and rejection preserve campaign and selection");
        try {
            var output = new java.io.StringWriter();
            var protocol = NativeAdapter.class.getDeclaredField("protocol");
            protocol.setAccessible(true);
            protocol.set(null, new java.io.PrintWriter(output));
            var respond = NativeAdapter.class.getDeclaredMethod("respond", MapToolClient.class, String.class);
            respond.setAccessible(true);
            respond.invoke(null, client, gson.toJson(Map.of("id", "activity", "operation", "get_recent_activity",
                    "parameters", Map.of("mapId", mapId, "propertyChangesOnly", true))));
            var response = JsonParser.parseString(output.toString().strip()).getAsJsonObject();
            check(!response.get("success").getAsBoolean()
                    && response.getAsJsonObject("error").get("code").getAsString().equals("state_unavailable"),
                    "public IPC rejects disconnected activity");
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
        receive(Message.newBuilder().setPutZoneMsg(PutZoneMsg.newBuilder().setZone(zone.toDto())));
        check(page(cursor(expired), "{propertyChangesOnly:true}").get("gapReason").getAsString().equals("cursor_reset"),
                "native map replacement resets filtered history");
    }

    private Token actual() {
        return client.getCampaign().getZone(zone.getId()).getToken(first.getId());
    }

    private void put(TokenDto token, boolean edit) {
        if (edit) receive(Message.newBuilder().setEditTokenMsg(EditTokenMsg.newBuilder().setZoneGuid(mapId).setToken(token)));
        else receive(Message.newBuilder().setPutTokenMsg(PutTokenMsg.newBuilder().setZoneGuid(mapId).setToken(token)));
    }

    private void set(String name, String value) {
        property(TokenUpdateDto.setProperty, name, value);
    }

    private void reset(String name) {
        property(TokenUpdateDto.resetProperty, name);
    }

    private void property(TokenUpdateDto update, String... values) {
        var message = UpdateTokenPropertyMsg.newBuilder().setZoneGuid(mapId).setTokenGuid(tokenId).setProperty(update);
        for (String value : values) message.addValues(TokenPropertyValueDto.newBuilder().setStringValue(value));
        receive(Message.newBuilder().setUpdateTokenPropertyMsg(message));
    }

    private void initiative(int current) {
        receive(Message.newBuilder().setUpdateInitiativeMsg(UpdateInitiativeMsg.newBuilder().setList(
                InitiativeListDto.newBuilder().setZoneId(mapId).setCurrent(current).setRound(1)
                        .addTokens(TokenInitiativeDto.newBuilder().setTokenId(tokenId))
                        .addTokens(TokenInitiativeDto.newBuilder().setTokenId(second.getId().toString())))));
    }

    private void receive(Message.Builder message) {
        // Event delivery always queues onto the EDT. Drain that queued operation
        // before observing the native model, while keeping all queries on the EDT.
        var loop = java.awt.Toolkit.getDefaultToolkit().getSystemEventQueue().createSecondaryLoop();
        handler.handleMessage("fixture", message.build().toByteArray());
        EventQueue.invokeLater(loop::exit);
        check(loop.enter(), "native message queue drained");
        check(StageOne.failure.get() == null, "inbound message applied");
    }

    private JsonObject page(String parameters) {
        return page(null, parameters);
    }

    private JsonObject page(String after, String parameters) {
        var query = JsonParser.parseString(parameters).getAsJsonObject();
        query.addProperty("mapId", mapId);
        if (after != null) query.addProperty("after", after);
        return gson.toJsonTree(NativeAdapter.execute(client, "get_recent_activity", query)).getAsJsonObject();
    }

    private static String cursor(JsonObject page) { return page.get("nextCursor").getAsString(); }
    private static JsonArray events(JsonObject page) { return page.getAsJsonArray("events"); }
    private static JsonObject event(JsonObject page, int index) { return events(page).get(index).getAsJsonObject(); }
    private static String comparison(JsonObject event) { return event.get("propertyComparison").getAsString(); }
    private static List<String> names(JsonObject event) {
        var names = new ArrayList<String>();
        event.getAsJsonArray("changedProperties").forEach(name -> names.add(name.getAsString()));
        return names;
    }
    private static JsonObject change(JsonObject event, String name) {
        for (var detail : event.getAsJsonArray("propertyChanges")) {
            if (detail.getAsJsonObject().get("name").getAsString().equals(name)) return detail.getAsJsonObject();
        }
        throw new AssertionError("Missing change for " + name);
    }
    private static void side(JsonObject detail, String key, String state, String value) {
        var side = detail.getAsJsonObject(key);
        check(side.get("state").getAsString().equals(state), "expected " + key + " state " + state);
        check(value == null ? !side.has("value") : side.get("value").getAsString().equals(value), "expected value side");
    }
    private static void rejects(Runnable action, Class<? extends RuntimeException> expected) {
        try {
            action.run();
        } catch (RuntimeException error) {
            if (expected.isInstance(error)) return;
            throw error;
        }
        throw new AssertionError("Expected " + expected.getSimpleName());
    }
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
