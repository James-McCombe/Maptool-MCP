// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.util.*;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.TextMessage.Channel;
import net.rptools.maptool.server.proto.TextMessageDto;

/** Received chat visible to the authenticated GM, scoped to the current campaign on the EDT. */
final class NativeChat {
    private static final int CAPACITY = 128;
    private static final int MAX_METADATA_LENGTH = 256;
    private static final int MAX_MESSAGE_LENGTH = 2048;
    private static final Set<Integer> CHANNELS = Set.of(
            Channel.ALL, Channel.SAY, Channel.GM, Channel.WHISPER, Channel.GMME, Channel.NOTME);

    private static Campaign campaign;
    private static String username;
    private static NativeHistory history;

    private NativeChat() {}

    static void clear() {
        campaign = null;
        username = null;
        history = null;
    }

    private static NativeHistory history(Campaign currentCampaign, String authenticatedUsername) {
        if (history == null || campaign != currentCampaign || !Objects.equals(username, authenticatedUsername)) {
            campaign = currentCampaign;
            username = authenticatedUsername;
            history = new NativeHistory(CAPACITY);
        }
        return history;
    }

    private static boolean validMetadata(String text) {
        if (text.length() > MAX_METADATA_LENGTH) return false;
        boolean nonWhitespace = false;
        for (int index = 0; index < text.length(); index++) {
            char character = text.charAt(index);
            // Preserve exact identity spelling, but exclude control and bidi overrides.
            if (Character.isISOControl(character) || character == '\u061c'
                    || character >= '\u200e' && character <= '\u200f'
                    || character >= '\u202a' && character <= '\u202e'
                    || character >= '\u2066' && character <= '\u2069') {
                return false;
            }
            if (!Character.isWhitespace(character) && !Character.isSpaceChar(character)) nonWhitespace = true;
        }
        return nonWhitespace;
    }

    // The sender field is supplied by the peer. Apply native audience filtering
    // conservatively without assuming that metadata authenticates the sender.
    static void append(Campaign currentCampaign, String authenticatedUsername, TextMessageDto message) {
        var currentHistory = history(currentCampaign, authenticatedUsername);
        int channel = message.getChannel();
        String source = message.getSource();
        if (!CHANNELS.contains(channel) || !validMetadata(source)) return;
        String target = message.hasTarget() ? message.getTarget().getValue() : null;
        if (channel == Channel.WHISPER) {
            if (target == null || !validMetadata(target) || !authenticatedUsername.equalsIgnoreCase(target)) return;
        } else if (target != null) {
            return;
        }
        if (channel == Channel.NOTME && authenticatedUsername.equalsIgnoreCase(source)) return;

        String body = message.getMessage();
        boolean truncated = body.length() > MAX_MESSAGE_LENGTH;
        if (truncated) {
            int end = MAX_MESSAGE_LENGTH;
            if (Character.isHighSurrogate(body.charAt(end - 1)) && Character.isLowSurrogate(body.charAt(end))) end--;
            body = body.substring(0, end);
        }
        var fields = new LinkedHashMap<String, Object>();
        fields.put("channel", channel);
        fields.put("source", source);
        if (target != null) fields.put("target", target);
        fields.put("message", body);
        fields.put("truncated", truncated);
        currentHistory.append(fields);
    }

    static Map<String, Object> recent(Campaign currentCampaign, String authenticatedUsername, JsonObject parameters) {
        int limit = 10;
        if (parameters.has("limit")) {
            var value = parameters.get("limit");
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()
                    || !value.getAsString().matches("[0-9]+"))
                throw new IllegalArgumentException("Invalid chat limit");
            limit = Integer.parseInt(value.getAsString());
            if (limit < 1 || limit > 50) throw new IllegalArgumentException("Invalid chat limit");
        }

        Set<Integer> channels = requestedChannels(parameters);
        String source = parameters.has("source") ? NativeAdapter.requireString(parameters, "source") : null;
        if (source != null && !validMetadata(source)) throw new IllegalArgumentException("Invalid chat source");
        String after = parameters.has("after") ? NativeAdapter.requireString(parameters, "after") : null;
        var page = history(currentCampaign, authenticatedUsername).read(after, limit, event ->
                (channels == null || channels.contains(event.get("channel")))
                        && (source == null || source.equals(event.get("source"))));
        return Map.of("campaignId", currentCampaign.getId().toString(), "nextCursor", page.nextCursor(),
                "hasMore", page.hasMore(), "gap", !page.gapReason().equals("none"),
                "gapReason", page.gapReason(), "messages", page.events());
    }

    private static Set<Integer> requestedChannels(JsonObject parameters) {
        if (!parameters.has("channels")) return null;
        var value = parameters.get("channels");
        if (!value.isJsonArray() || value.getAsJsonArray().size() == 0 || value.getAsJsonArray().size() > CHANNELS.size())
            throw new IllegalArgumentException("Invalid chat channels");
        var result = new HashSet<Integer>();
        for (var entry : value.getAsJsonArray()) {
            if (!entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isNumber()
                    || !entry.getAsString().matches("[0-9]+"))
                throw new IllegalArgumentException("Invalid chat channels");
            int channel = Integer.parseInt(entry.getAsString());
            if (!CHANNELS.contains(channel) || !result.add(channel))
                throw new IllegalArgumentException("Invalid chat channels");
        }
        return result;
    }
}
