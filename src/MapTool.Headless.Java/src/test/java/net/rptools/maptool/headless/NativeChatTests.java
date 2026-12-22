// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.*;
import com.google.protobuf.StringValue;
import java.awt.EventQueue;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.*;
import net.rptools.maptool.client.ClientMessageHandler;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.proto.*;

/** The retained GM audience, scope and diagnostic routing, exercised without a transport. */
final class NativeChatTests {
    private final MapToolClient client;
    private final Campaign campaign;
    private final String username;
    private final Gson gson = new Gson();

    private NativeChatTests(MapToolClient client) {
        this.client = client;
        campaign = client.getCampaign();
        username = client.getPlayer().getName();
    }

    static void run(MapToolClient client, boolean observer) throws Exception {
        var test = new NativeChatTests(client);
        EventQueue.invokeAndWait(() -> test.exercise(observer));
    }

    private void exercise(boolean observer) {
        check(Boolean.getBoolean("maptool.mcpObserver") == observer, "expected observer mode");
        client.getPlayer().setRole(Player.Role.GM);
        NativeChat.clear();
        String start = cursor(page("{}"));
        var inbound = dto(2, "Peer", null, "<b>inert</b><img src='private.example'>");
        NativeChat.append(campaign, username, inbound);
        for (String badMetadata : List.of("\u00A0", "Peer\u0085", "Peer\u0001", "Peer\u061C",
                "Peer\u200F", "Peer\u202E", "Peer\u2069")) {
            append(2, badMetadata, null, "EXCLUDED_BODY");
            append(5, "HiddenSender", badMetadata, "EXCLUDED_BODY");
            var invalidFilter = new JsonObject();
            invalidFilter.addProperty("source", badMetadata);
            rejects(() -> NativeChat.recent(campaign, username, invalidFilter), IllegalArgumentException.class);
        }
        NativeChat.append(campaign, username, inbound);
        append(0, "Peer", null, "general");
        append(1, "Other", null, "say");
        append(5, "Peer", username.toUpperCase(Locale.ROOT), "whisper");
        append(6, "Peer", null, "GM and self");
        append(7, "Peer", null, "except self");

        for (int excluded : List.of(3, 4, 8, 9, -1, 10))
            append(excluded, "HiddenSender", null, "EXCLUDED_BODY");
        append(5, "HiddenSender", "Different", "EXCLUDED_BODY");
        append(5, "HiddenSender", null, "EXCLUDED_BODY");
        append(5, "HiddenSender", "", "EXCLUDED_BODY");
        append(5, "HiddenSender", "x".repeat(257), "EXCLUDED_BODY");
        append(7, username.toUpperCase(Locale.ROOT), null, "EXCLUDED_BODY");
        append(0, "HiddenSender", username, "EXCLUDED_BODY");
        append(2, "HiddenSender", "", "EXCLUDED_BODY");
        append(2, "", null, "EXCLUDED_BODY");
        append(2, " ", null, "EXCLUDED_BODY");
        append(2, "x".repeat(257), null, "EXCLUDED_BODY");
        var all = page(start, "{}");
        check(messages(all).size() == 7 && !all.toString().contains("EXCLUDED_BODY")
                && !all.toString().contains("HiddenSender"), "excluded audience and malformed metadata are absent");
        check(all.get("campaignId").getAsString().equals(campaign.getId().toString()), "campaign scope");
        for (int i = 0; i < 7; i++) {
            var entry = entry(all, i);
            check(entry.get("sequence").getAsLong() == i + 1, "no excluded sequence holes");
            Instant.parse(entry.get("observedAt").getAsString());
            check(!entry.has("transform") && !entry.has("transforms"), "native transforms are omitted");
            check(entry.has("target") == (entry.get("channel").getAsInt() == 5), "target only for retained whispers");
        }
        check(entry(all, 0).get("message").getAsString().equals(inbound.getMessage())
                && entry(all, 1).get("message").equals(entry(all, 0).get("message"))
                && !entry(all, 0).get("truncated").getAsBoolean(), "identical raw messages retained separately as inert data");

        var filter = "{source:'Peer',channels:[2,5],limit:2}";
        var first = page(start, filter);
        check(messages(first).size() == 2 && first.get("hasMore").getAsBoolean(), "first filtered page");
        var next = page(cursor(first), filter);
        check(messages(next).size() == 1 && !next.get("hasMore").getAsBoolean()
                && cursor(next).equals(cursor(all)), "filtered continuation advances over unrelated messages");
        check(page(start, filter).equals(first), "repeat and independent readers");
        check(page("{source:'Peer',channels:[2,5],limit:2}").get("gapReason").getAsString().equals("initial_truncated"),
                "initial matching page truncates");
        var none = page(start, "{source:'peer'}");
        check(messages(none).isEmpty() && cursor(none).equals(cursor(all)), "exact source and zero-match cursor");

        String longStart = cursor(all);
        append(2, "Peer", null, "x".repeat(2048));
        append(2, "Peer", null, "x".repeat(2047) + "\uD83D\uDE00" + "TAIL");
        append(2, "Peer", null, "x".repeat(2046) + "\uD83D\uDE00" + "TAIL");
        var longs = page(longStart, "{}");
        check(entry(longs, 0).get("message").getAsString().length() == 2048
                && !entry(longs, 0).get("truncated").getAsBoolean(), "exact body limit");
        check(entry(longs, 1).get("message").getAsString().equals("x".repeat(2047))
                && entry(longs, 1).get("truncated").getAsBoolean(), "truncation avoids splitting surrogate");
        check(entry(longs, 2).get("message").getAsString().endsWith("\uD83D\uDE00")
                && entry(longs, 2).get("message").getAsString().length() == 2048
                && entry(longs, 2).get("truncated").getAsBoolean(), "entire last surrogate retained");

        for (int i = 0; i < 128; i++) append(2, "Peer", null, "event " + i);
        var expired = page(start, "{source:'Missing'}");
        check(messages(expired).isEmpty() && expired.get("gapReason").getAsString().equals("history_expired"),
                "expired even when no matching messages");
        check(page("{source:'Missing'}").get("gapReason").getAsString().equals("initial_truncated"),
                "initial bounded history despite empty filter");
        int count = 0;
        var retained = page(start, "{limit:50}");
        while (true) {
            count += messages(retained).size();
            check(count <= 128, "bounded retained history");
            if (!retained.get("hasMore").getAsBoolean()) break;
            retained = page(cursor(retained), "{limit:50}");
        }
        check(count == 128 && cursor(expired).equals(cursor(retained)), "complete retained replay");
        check(page(UUID.randomUUID() + ":0", "{source:'Missing'}").get("gapReason").getAsString().equals("cursor_reset"),
                "foreign scoped cursor resets despite filter");
        for (String bad : List.of("{limit:0}", "{limit:51}", "{limit:'10'}", "{limit:1.5}",
                "{channels:[]}", "{channels:[2,2]}", "{channels:[9]}", "{channels:['2']}", "{channels:[2.0]}",
                "{channels:[0,1,2,5,6,7,8]}", "{source:1}", "{source:' '}", "{source:'" + "x".repeat(257) + "'}",
                "{after:true}", "{after:'invalid'}", "{after:'" + cursor(retained).split(":")[0] + ":9999'}"))
            rejects(() -> page(bad), IllegalArgumentException.class);

        String previous = cursor(retained);
        var anotherCampaign = new Campaign();
        var changedCampaign = gson.toJsonTree(NativeChat.recent(anotherCampaign, username, params(previous, "{}"))).getAsJsonObject();
        check(changedCampaign.get("gapReason").getAsString().equals("cursor_reset") && messages(changedCampaign).isEmpty(),
                "campaign object changes reset history");
        NativeChat.append(campaign, username, inbound);
        String oldUser = cursor(page("{}"));
        var changedUser = gson.toJsonTree(NativeChat.recent(campaign, "different", params(oldUser, "{}"))).getAsJsonObject();
        check(changedUser.get("gapReason").getAsString().equals("cursor_reset") && messages(changedUser).isEmpty(),
                "authenticated username change resets history");
        NativeChat.append(campaign, username, inbound);
        String oldScope = cursor(page("{}"));
        NativeChat.clear();
        check(page(oldScope, "{}").get("gapReason").getAsString().equals("cursor_reset"), "explicit session reset");

        routedChecks(observer, inbound);
    }

    private void routedChecks(boolean observer, TextMessageDto inbound) {
        var before = client.getCampaign().toDto();
        var selection = NativeAdapter.selection.state();
        var handler = new ClientMessageHandler(client);
        try {
            var output = new StringWriter();
            var protocol = NativeAdapter.class.getDeclaredField("protocol");
            protocol.setAccessible(true);
            var ready = NativeAdapter.class.getDeclaredField("ready");
            ready.setAccessible(true);
            var savedProtocol = protocol.get(null);
            boolean savedReady = ready.getBoolean(null);
            try {
                protocol.set(null, new PrintWriter(output));
                receive(handler, inbound);
                check(output.toString().isEmpty() && messages(page("{}")).isEmpty(), "pre-ready inbound chat is neither emitted nor retained");
                rejects(() -> NativeAdapter.execute(client, "get_recent_chat", new JsonObject()), IllegalStateException.class);

                // Enable only the diagnostic readiness flag for this synthetic message.
                // The actual connection remains closed, so retention and queries stay denied.
                check(!client.getConnection().isAlive(), "fixture transport remains offline");
                ready.setBoolean(null, true);
                receive(handler, inbound);
                if (observer) {
                    check(output.toString().isEmpty(), "observer raw chat event suppressed");
                } else {
                    var rawEvent = JsonParser.parseString(output.toString().strip()).getAsJsonObject();
                    check(rawEvent.get("event").getAsString().equals("chat")
                            && rawEvent.getAsJsonObject("data").get("message").getAsString().equals(inbound.getMessage()),
                            "interactive raw chat event preserved");
                }
                check(messages(page("{}")).isEmpty(), "disconnected inbound chat is not retained");
                rejects(() -> NativeAdapter.execute(client, "get_recent_chat", new JsonObject()), IllegalStateException.class);
                client.getPlayer().setRole(Player.Role.PLAYER);
                rejects(() -> NativeAdapter.execute(client, "get_recent_chat", new JsonObject()), IllegalStateException.class);
                client.getPlayer().setRole(Player.Role.GM);

                output.getBuffer().setLength(0);
                var respond = NativeAdapter.class.getDeclaredMethod("respond", MapToolClient.class, String.class);
                respond.setAccessible(true);
                respond.invoke(null, client, gson.toJson(Map.of("id", "chat", "operation", "get_recent_chat",
                        "parameters", Map.of("limit", 10))));
                var response = JsonParser.parseString(output.toString().strip()).getAsJsonObject();
                check(!response.get("success").getAsBoolean()
                        && response.getAsJsonObject("error").get("code").getAsString().equals("state_unavailable"),
                        "public adapter rejects offline chat query");
            } finally {
                ready.setBoolean(null, savedReady);
                protocol.set(null, savedProtocol);
            }
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
        check(before.equals(client.getCampaign().toDto()) && selection.equals(NativeAdapter.selection.state()),
                "chat read and diagnostic routing preserve campaign and selection");
    }

    private static void receive(ClientMessageHandler handler, TextMessageDto text) {
        var loop = java.awt.Toolkit.getDefaultToolkit().getSystemEventQueue().createSecondaryLoop();
        handler.handleMessage("fixture", Message.newBuilder().setMessageMsg(
                MessageMsg.newBuilder().setMessage(text)).build().toByteArray());
        EventQueue.invokeLater(loop::exit);
        check(loop.enter(), "native chat event dispatched");
        check(StageOne.failure.get() == null, "native chat event applied");
    }

    private static TextMessageDto dto(int channel, String source, String target, String message) {
        var text = TextMessageDto.newBuilder().setChannel(channel).setSource(source).setMessage(message)
                .addTransform("UNREQUESTED_TRANSFORM");
        if (target != null) text.setTarget(StringValue.of(target));
        return text.build();
    }

    private void append(int channel, String source, String target, String message) {
        NativeChat.append(campaign, username, dto(channel, source, target, message));
    }

    private JsonObject page(String parameters) { return page(null, parameters); }

    private JsonObject page(String after, String parameters) {
        return gson.toJsonTree(NativeChat.recent(campaign, username, params(after, parameters))).getAsJsonObject();
    }

    private static JsonObject params(String after, String parameters) {
        var result = JsonParser.parseString(parameters).getAsJsonObject();
        if (after != null) result.addProperty("after", after);
        return result;
    }

    private static JsonArray messages(JsonObject page) { return page.getAsJsonArray("messages"); }
    private static JsonObject entry(JsonObject page, int index) { return messages(page).get(index).getAsJsonObject(); }
    private static String cursor(JsonObject page) { return page.get("nextCursor").getAsString(); }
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
