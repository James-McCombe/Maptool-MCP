// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.BoolValue;
import com.google.protobuf.StringValue;
import java.util.ArrayList;
import java.util.List;
import net.rptools.maptool.model.TextMessage;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.InitiativeListDto;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.MessageMsg;
import net.rptools.maptool.server.proto.PutTokenMsg;
import net.rptools.maptool.server.proto.TokenDto;
import net.rptools.maptool.server.proto.TokenInitiativeDto;
import net.rptools.maptool.server.proto.UpdateInitiativeMsg;
import net.rptools.maptool.server.proto.UpdateTokenPropertyMsg;
import net.rptools.maptool.server.proto.ZoneDto;

/** Pure synthetic turn projections and recipient checks. */
final class Pf2eTurnsTests {
    private Pf2eTurnsTests() {}

    static void run() {
        var builder = InitiativeListDto.newBuilder().setZoneId("synthetic-zone").setRound(2).setCurrent(0);
        for (int i = 0; i < 5; i++)
            builder.addTokens(TokenInitiativeDto.newBuilder().setTokenId("actor-" + i));
        var start = builder.build();
        var current = start;
        for (int turn = 1; turn <= 10; turn++) {
            current = Pf2eTurns.advance(current);
            check(current.equals(start.toBuilder().setCurrent(turn % 5).setRound(2 + turn / 5).build()),
                    "only initiative index and round change");
        }
        for (var invalid : List.of(current, start.toBuilder().removeTokens(4).build(),
                start.toBuilder().setCurrent(-1).build(), start.toBuilder().setCurrent(5).build())) {
            try { Pf2eTurns.advance(invalid); throw new AssertionError("out-of-scope initiative accepted"); }
            catch (IllegalStateException rejected) { /* expected */ }
        }

        var player = new TextMessage(TextMessage.Channel.NOTGM, null, "fixture", "test", null);
        var gm = new TextMessage(TextMessage.Channel.GM, null, "fixture", "test", null);
        check(Pf2eTurns.matchesRecipient(0, "fixture", player)
                && Pf2eTurns.matchesRecipient(1, "fixture", gm), "both reviewed channels");
        check(!Pf2eTurns.matchesRecipient(0, "fixture", gm)
                && !Pf2eTurns.matchesRecipient(1, "fixture", player)
                && !Pf2eTurns.matchesRecipient(2, "fixture", gm)
                && !Pf2eTurns.matchesRecipient(1, "other", gm)
                && !Pf2eTurns.matchesRecipient(1, "fixture",
                    new TextMessage(TextMessage.Channel.GM, "other", "fixture", "test", null))
                && !Pf2eTurns.matchesRecipient(1, "fixture",
                    new TextMessage(TextMessage.Channel.GM, null, "fixture", "test", List.of("extra")))
                && !Pf2eTurns.matchesChat(1, 1, "fixture", gm), "wrong recipient, order or chat rejected");
        capture(start, player, gm);
        receiver(start);
        nativePutProjection();

        var token = TokenDto.newBuilder().setId("actor").setName("shared").setX(7);
        var map = ZoneDto.newBuilder().setId("first").addTokens(token);
        var campaign = CampaignDto.newBuilder().addZones(map).addZones(map.setId("second"));
        var untouched = campaign.getZones(0);
        var edit = Pf2eTurns.zone(campaign, "second");
        Pf2eTurns.token(edit, "actor").setX(8);
        check(campaign.getZones(0).equals(untouched) && campaign.getZones(1).getTokens(0).getX() == 8,
                "zone projection preserves the other copy");
    }

    private static void nativePutProjection() {
        var sent = TokenDto.newBuilder().setId("synthetic").setX(5).setLastX(3)
                .putProperties("unchanged", "value").build();
        var empty = StringValue.of("");
        var decoded = sent.toBuilder().setNotes(empty).setGmNotes(empty).setGmName(empty).build();
        check(Pf2eGameplayReceiver.matchesNativeProjection(sent, decoded)
                && Pf2eGameplayReceiver.matchesNativeProjection(decoded, decoded),
                "packed and already-decoded token wrappers");
        var note = StringValue.of("synthetic note");
        var partial = sent.toBuilder().setGmNotes(note).build();
        check(Pf2eGameplayReceiver.matchesNativeProjection(partial, decoded.toBuilder().setGmNotes(note).build())
                && !Pf2eGameplayReceiver.matchesNativeProjection(partial, decoded)
                && !Pf2eGameplayReceiver.matchesNativeProjection(decoded, sent),
                "nonempty notes and existing wrappers must survive");
        for (var invalid : List.of(decoded.toBuilder().clearNotes(), decoded.toBuilder().clearGmNotes(),
                decoded.toBuilder().clearGmName(), decoded.toBuilder().setGmName(note),
                decoded.toBuilder().setNotes(note), decoded.toBuilder().setLabel(empty),
                decoded.toBuilder().clearProperties(), decoded.toBuilder().setX(6), decoded.toBuilder().setLastX(4))) {
            check(!Pf2eGameplayReceiver.matchesNativeProjection(sent, invalid.build()),
                    "unreviewed token difference failed closed");
        }
    }

    private static void receiver(InitiativeListDto start) {
        var put = Message.newBuilder().setPutTokenMsg(PutTokenMsg.newBuilder()).build();
        var delta = Message.newBuilder().setUpdateTokenPropertyMsg(UpdateTokenPropertyMsg.newBuilder()).build();
        var list = Message.newBuilder().setUpdateInitiativeMsg(UpdateInitiativeMsg.newBuilder().setList(start)).build();
        var capture = new Pf2eGameplayEncoder.Capture();
        var decoded = capture.verify(list, () -> capture.sendMessage(null, list.toByteArray()));
        check(decoded != list && decoded.equals(list), "receiver gets freshly decoded stock envelope");
        Pf2eGameplayReceiver.checkList(decoded, start);
        reject(() -> Pf2eGameplayReceiver.checkList(decoded, Pf2eTurns.advance(start)));
        reject(() -> Pf2eGameplayReceiver.checkList(Message.newBuilder().setUpdateInitiativeMsg(
                UpdateInitiativeMsg.newBuilder().setList(start).setOwnerPermission(BoolValue.of(false))).build(), start));
        var frames = new ArrayList<Message>();
        int count = 0;
        for (int step = 0; step < 20; step++) {
            frames.clear();
            if (step % 2 == 0) frames.add(put);
            else {
                for (int i = 0; i < (step % 10 == 1 ? 15 : 9); i++) frames.add(delta);
                frames.add(decoded);
            }
            Pf2eGameplayReceiver.checkOrder(step, frames);
            count += frames.size();
        }
        check(count == 122, "all non-fog state frames accounted for");
        reject(() -> Pf2eGameplayReceiver.checkOrder(20, List.of(put)));
        reject(() -> Pf2eGameplayReceiver.checkOrder(0, List.of(put, put)));
        reject(() -> Pf2eGameplayReceiver.checkOrder(1, frames));
        frames.set(0, Message.newBuilder().setMessageMsg(MessageMsg.newBuilder()).build());
        reject(() -> Pf2eGameplayReceiver.checkOrder(19, frames));
        frames.set(0, decoded);
        frames.set(frames.size() - 1, delta);
        reject(() -> Pf2eGameplayReceiver.checkOrder(19, frames));
    }

    private static void capture(InitiativeListDto start, TextMessage player, TextMessage gm) {
        int[] cumulative = {0, 1, 19, 23, 35, 36, 48, 49, 61, 62, 74};
        for (int i = 0; i < cumulative.length; i++) {
            check(Pf2eGameplayEncoder.expectedCount(i) == cumulative[i]
                    && Pf2eGameplayEncoder.expectedCount(i + 10) == cumulative[i] + 74, "ordered frame counts");
        }
        reject(() -> Pf2eGameplayEncoder.expectedCount(21));
        var frame = Message.newBuilder().setUpdateInitiativeMsg(UpdateInitiativeMsg.newBuilder().setList(start)).build();
        var bytes = frame.toByteArray();
        var capture = new Pf2eGameplayEncoder.Capture();
        check(!capture.isAlive(), "no gameplay transport");
        for (int i = 0; i < 148; i++) capture.verify(frame, () -> capture.sendMessage(null, bytes));
        reject(() -> capture.verify(frame, () -> capture.sendMessage(null, bytes)));
        var missing = new Pf2eGameplayEncoder.Capture();
        reject(() -> missing.verify(frame, () -> {}));
        reject(() -> missing.verify(frame, () -> missing.sendMessage(null, bytes)));
        var duplicate = new Pf2eGameplayEncoder.Capture();
        reject(() -> duplicate.verify(frame, () -> {
            duplicate.sendMessage(null, bytes);
            duplicate.sendMessage(null, bytes);
        }));
        var wrong = frame.toBuilder().setUpdateInitiativeMsg(UpdateInitiativeMsg.newBuilder()
                .setList(start.toBuilder().setZoneId("synthetic-else"))).build();
        rejectFrame(frame, null, wrong.toByteArray());
        rejectFrame(frame, "other", bytes);
        rejectFrame(frame, null, new byte[0]);
        var players = Message.newBuilder().setMessageMsg(MessageMsg.newBuilder().setMessage(player.toDto())).build();
        var gms = Message.newBuilder().setMessageMsg(MessageMsg.newBuilder().setMessage(gm.toDto())).build();
        rejectFrame(players, null, gms.toByteArray());
        rejectFrame(players, null, bytes);
        var oversized = Message.newBuilder().setMessageMsg(MessageMsg.newBuilder()
                .setMessage(player.toDto().toBuilder().setMessage("x".repeat(4096)))).build();
        rejectFrame(oversized, null, oversized.toByteArray());
    }

    private static void rejectFrame(Message expected, Object channel, byte[] bytes) {
        var capture = new Pf2eGameplayEncoder.Capture();
        reject(() -> capture.verify(expected, () -> capture.sendMessage(channel, bytes)));
    }

    private static void reject(Runnable action) {
        try { action.run(); throw new AssertionError("invalid gameplay frame accepted"); }
        catch (IllegalStateException rejected) { /* expected */ }
    }

    private static void check(boolean pass, String reason) {
        if (!pass) throw new AssertionError(reason);
    }
}
