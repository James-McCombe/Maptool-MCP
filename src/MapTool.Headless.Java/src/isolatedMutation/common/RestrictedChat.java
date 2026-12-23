// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import net.rptools.maptool.model.TextMessage;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.MessageMsg;

/** Generated fixture messages only. Wire audience and native presentation are separate checks. */
public final class RestrictedChat {
    public static final String WRITER = "mvp2e-writer";

    private RestrictedChat() {}

    public static String chatScript(String actorExpression) {
        return "[h:broadcast('fixture-turn:' + " + actorExpression + ",'not-gm')]"
                + "[h:broadcast('fixture-turn:' + " + actorExpression + ",'gm')]";
    }

    public static List<Message> envelopes(String actor) {
        return List.of(envelope(actor, 0), envelope(actor, 1));
    }

    public static boolean isChat(Message frame) { return frame.hasMessageMsg(); }

    private static Message envelope(String actor, int ordinal) {
        VanillaFixture.require(ChaseFixture.ACTOR_IDS.contains(actor) && (ordinal == 0 || ordinal == 1),
                "Unknown restricted chat actor or ordinal");
        var text = new TextMessage(ordinal == 0 ? TextMessage.Channel.NOTGM : TextMessage.Channel.GM,
                null, WRITER, "fixture-turn:" + actor, null);
        return Message.newBuilder().setMessageMsg(MessageMsg.newBuilder().setMessage(text.toDto())).build();
    }

    public static void verify(TextMessage actual, String actor, int ordinal) {
        VanillaFixture.require(actual != null && actual.getTarget() == null
                && (actual.getTransformHistory() == null || actual.getTransformHistory().isEmpty())
                && envelope(actor, ordinal).getMessageMsg().getMessage().equals(actual.toDto()),
                "Unexpected restricted chat recipient, sender, content or order");
    }

    /** The GM/NOTGM branches of MapTool.addServerMessage, for the two fixed channels only. */
    public static boolean visible(TextMessage message, boolean gm) {
        VanillaFixture.require(message != null && (message.isGM() || message.isNotGm()),
                "Unexpected restricted chat channel");
        return gm ? message.isGM() : message.isNotGm();
    }

    public static Map<String, Object> evidence(Message frame) {
        VanillaFixture.require(frame.hasMessageMsg(), "Unexpected chat evidence command");
        var text = frame.getMessageMsg().getMessage();
        String body = text.getMessage();
        VanillaFixture.require(body.startsWith("fixture-turn:"), "Unexpected chat evidence body");
        int ordinal = text.getChannel() == TextMessage.Channel.NOTGM ? 0 : 1;
        VanillaFixture.require(frame.equals(envelope(body.substring("fixture-turn:".length()), ordinal)),
                "Unexpected chat evidence envelope");
        return Map.of("type", "chat", "audience", ordinal == 0 ? "NOTGM" : "GM",
                "messageSha256", digest(body.getBytes(StandardCharsets.UTF_8)));
    }

    static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Restricted digest unavailable", impossible);
        }
    }
}
