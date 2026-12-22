// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.util.*;
import net.rptools.maptool.model.*;

/** Bounded observations of applied encounter events, owned by the native EDT. */
final class NativeActivity {
    private static final int CAPACITY = 128;
    private static final int MAX_NAME_LENGTH = 256;
    private static final Set<String> TYPES = Set.of(
            "token_added", "token_removed", "token_moved", "token_updated", "initiative_updated");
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
        return history.events.tip();
    }

    record TokenObservation(String tokenId, String name, int x, int y) {
        static TokenObservation capture(Token token) {
            return new TokenObservation(token.getId().toString(), compactName(token), token.getX(), token.getY());
        }
    }

    static void token(Campaign campaign, Zone zone, String type, TokenObservation token, TokenObservation prior, NativePropertyChanges properties) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("tokenId", token.tokenId());
        fields.put("name", token.name());
        fields.put("x", token.x());
        fields.put("y", token.y());
        if (type.equals("token_moved")) {
            fields.put("fromX", prior.x());
            fields.put("fromY", prior.y());
        }
        if (properties != null) properties.addTo(fields);
        fields.put("type", type);
        history(campaign, zone).events.append(fields);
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
        fields.put("type", "initiative_updated");
        history(campaign, zone).events.append(fields);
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

        var types = strings(parameters, "types", TYPES.size(), 256);
        if (types != null && !TYPES.containsAll(types))
            throw new IllegalArgumentException("Invalid activity types");
        var properties = strings(parameters, "properties", 16, 256);
        String tokenId = parameters.has("tokenId") ? NativeAdapter.requireString(parameters, "tokenId") : null;
        if (tokenId != null && tokenId.isBlank()) throw new IllegalArgumentException("Invalid tokenId");
        boolean propertyChangesOnly = false;
        if (parameters.has("propertyChangesOnly")) {
            var value = parameters.get("propertyChangesOnly");
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean())
                throw new IllegalArgumentException("Invalid propertyChangesOnly");
            propertyChangesOnly = value.getAsBoolean();
        }
        final boolean changesOnly = propertyChangesOnly;
        String after = parameters.has("after") ? NativeAdapter.requireString(parameters, "after") : null;

        var page = history(campaign, zone).events.read(after, limit, event ->
                (types == null || types.contains(event.get("type")))
                        && (tokenId == null || tokenId.equals(event.get("tokenId")) || tokenId.equals(event.get("previousTokenId")))
                        && (!changesOnly || event.containsKey("propertyComparison")
                            && !"unchanged".equals(event.get("propertyComparison"))));
        var events = page.events().stream().map(event -> project(event, properties)).toList();
        return response(campaign, zone, page.nextCursor(), page.hasMore(), page.gapReason(), events);
    }

    private static Set<String> strings(JsonObject parameters, String key, int maxCount, int maxLength) {
        if (!parameters.has(key)) return null;
        var value = parameters.get(key);
        if (!value.isJsonArray() || value.getAsJsonArray().size() == 0 || value.getAsJsonArray().size() > maxCount)
            throw new IllegalArgumentException("Invalid " + key);
        var result = new HashSet<String>();
        for (var entry : value.getAsJsonArray()) {
            if (!entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isString())
                throw new IllegalArgumentException("Invalid " + key);
            String name = entry.getAsString();
            if (name.length() > maxLength || name.isBlank() || !result.add(name))
                throw new IllegalArgumentException("Invalid " + key);
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> project(Map<String, Object> event, Set<String> properties) {
        if (!event.containsKey("propertyChanges")) return event;
        var result = new LinkedHashMap<>(event);
        if (properties == null) {
            result.remove("propertyChanges");
        } else {
            var changes = (List<Map<String, Object>>) event.get("propertyChanges");
            result.put("propertyChanges", changes.stream()
                    .filter(change -> properties.contains(change.get("name"))).toList());
        }
        return result;
    }

    private static Map<String, Object> response(Campaign campaign, Zone zone, String nextCursor,
                                                boolean hasMore, String gapReason, List<Map<String, Object>> events) {
        return Map.of("campaignId", campaign.getId().toString(), "mapId", zone.getId().toString(),
                "nextCursor", nextCursor, "hasMore", hasMore, "gap", !gapReason.equals("none"),
                "gapReason", gapReason, "events", events);
    }

    private static final class History {
        final Zone zone;
        final NativeHistory events = new NativeHistory(CAPACITY);

        History(Zone zone) {
            this.zone = zone;
        }
    }
}
