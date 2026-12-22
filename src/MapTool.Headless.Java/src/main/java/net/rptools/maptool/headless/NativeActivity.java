// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;
import net.rptools.maptool.model.*;

/** Bounded observations of applied encounter events, owned by the native EDT. */
final class NativeActivity {
    private static final int CAPACITY = 128;
    private static final int MAX_NAME_LENGTH = 256;
    private static final Pattern CURSOR = Pattern.compile(
            "([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}):(0|[1-9][0-9]*)");
    private static final Map<GUID, History> histories = new HashMap<>();
    private static Campaign campaign;

    private NativeActivity() {}

    static void clear() {
        histories.clear();
        campaign = null;
    }

    static void forgetMap(GUID id) {
        histories.remove(id);
    }

    private static History history(Campaign currentCampaign, Zone zone) {
        if (campaign != currentCampaign) {
            clear();
            campaign = currentCampaign;
        }
        // Object identity matters even if a replacement DTO has the same ID.
        var history = histories.get(zone.getId());
        if (history == null || history.zone != zone) {
            history = new History(zone);
            histories.put(zone.getId(), history);
        }
        return history;
    }

    static String cursor(Campaign campaign, Zone zone) {
        var history = history(campaign, zone);
        return history.cursor(history.sequence);
    }

    record TokenObservation(String tokenId, String name, int x, int y) {
        static TokenObservation capture(Token token) {
            return new TokenObservation(token.getId().toString(), compactName(token), token.getX(), token.getY());
        }
    }

    static void token(Campaign campaign, Zone zone, String type, TokenObservation token, TokenObservation prior) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("tokenId", token.tokenId());
        fields.put("name", token.name());
        fields.put("x", token.x());
        fields.put("y", token.y());
        if (type.equals("token_moved")) {
            fields.put("fromX", prior.x());
            fields.put("fromY", prior.y());
        }
        history(campaign, zone).append(type, fields);
    }

    record InitiativeObservation(int round, int current, GUID tokenId) {
        static InitiativeObservation capture(InitiativeList list) {
            int current = list.getCurrent();
            // The token or current entry can be absent during ordinary synchronization.
            var entry = current >= 0 && current < list.getSize() ? list.getTokenInitiative(current) : null;
            return new InitiativeObservation(list.getRound(), current, entry == null ? null : entry.getId());
        }
    }

    static void initiative(Campaign campaign, Zone zone, InitiativeObservation prior) {
        var current = InitiativeObservation.capture(zone.getInitiativeList());
        var fields = new LinkedHashMap<String, Object>();
        fields.put("round", current.round());
        fields.put("current", current.current());
        fields.put("previousRound", prior.round());
        fields.put("previousCurrent", prior.current());
        fields.put("turnChanged", !prior.equals(current));
        if (prior.tokenId() != null) fields.put("previousTokenId", prior.tokenId().toString());
        if (current.tokenId() != null) {
            fields.put("tokenId", current.tokenId().toString());
            var token = zone.getToken(current.tokenId());
            if (token != null) fields.put("name", compactName(token));
        }
        history(campaign, zone).append("initiative_updated", fields);
    }

    private static String compactName(Token token) {
        String name = Objects.toString(token.getName(), "");
        return name.codePointCount(0, name.length()) > MAX_NAME_LENGTH
                ? name.substring(0, name.offsetByCodePoints(0, MAX_NAME_LENGTH)) : name;
    }

    static Map<String, Object> recent(Campaign campaign, Zone zone, JsonObject parameters) {
        int limit = 25;
        if (parameters.has("limit")) {
            var value = parameters.get("limit");
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()
                    || !value.getAsString().matches("[0-9]+"))
                throw new IllegalArgumentException("Invalid activity limit");
            limit = Integer.parseInt(value.getAsString());
            if (limit < 1 || limit > 50) throw new IllegalArgumentException("Invalid activity limit");
        }

        var history = history(campaign, zone);
        long tip = history.sequence;
        long oldest = tip - history.events.size() + 1;
        long first;
        String gapReason = "none";
        if (!parameters.has("after")) {
            first = Math.max(oldest, tip - limit + 1);
            if (first > 1) gapReason = "initial_truncated";
        } else {
            String after = NativeAdapter.requireString(parameters, "after");
            if (after.length() > 200) throw new IllegalArgumentException("Invalid activity cursor");
            var matcher = CURSOR.matcher(after);
            if (!matcher.matches()) throw new IllegalArgumentException("Invalid activity cursor");
            long sequence = Long.parseLong(matcher.group(2));
            if (!history.scope.equals(UUID.fromString(matcher.group(1))))
                return response(campaign, zone, history.cursor(tip), false, "cursor_reset", List.of());
            if (sequence > tip) throw new IllegalArgumentException("Future activity cursor");
            if (sequence < oldest - 1) gapReason = "history_expired";
            first = Math.max(oldest, sequence + 1);
        }

        var events = history.events.stream().skip(first - oldest).limit(limit).toList();
        long last = events.isEmpty() ? tip : first + events.size() - 1;
        return response(campaign, zone, history.cursor(last), last < tip, gapReason, events);
    }

    private static Map<String, Object> response(Campaign campaign, Zone zone, String nextCursor,
                                                boolean hasMore, String gapReason, List<Map<String, Object>> events) {
        return Map.of("campaignId", campaign.getId().toString(), "mapId", zone.getId().toString(),
                "nextCursor", nextCursor, "hasMore", hasMore, "gap", !gapReason.equals("none"),
                "gapReason", gapReason, "events", events);
    }

    private static final class History {
        final Zone zone;
        final UUID scope = UUID.randomUUID();
        final Deque<Map<String, Object>> events = new ArrayDeque<>();
        long sequence;

        History(Zone zone) {
            this.zone = zone;
        }

        String cursor(long sequence) {
            return scope + ":" + sequence;
        }

        void append(String type, Map<String, Object> fields) {
            fields.put("type", type);
            fields.put("sequence", ++sequence);
            fields.put("observedAt", Instant.now().toString());
            if (events.size() == CAPACITY) events.removeFirst();
            events.addLast(Map.copyOf(fields));
        }
    }
}
