// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.ByteString;
import com.google.protobuf.StringValue;
import com.google.protobuf.UnknownFieldSet;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.server.proto.InitiativeListDto;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.ServerPolicyDto;
import net.rptools.maptool.server.proto.TokenDto;
import net.rptools.maptool.server.proto.TokenInitiativeDto;
import net.rptools.maptool.server.proto.UpdateInitiativeMsg;
import net.rptools.maptool.server.proto.ZoneDto;

/** Synthetic tests of the operation-specific raw DTO and protocol envelope. */
final class NativeInitiativeAdvanceTests {
    static void run() throws Exception {
        nativeTransitions();
        preservationAndWire();
        malformedSnapshots();
        parityFixture();
    }

    private static void nativeTransitions() {
        // MapTool computes the round and index independently from the baseline.
        for (int[] row : new int[][] {
                {2, -1, -1, 1, 0},
                {2, 5, -1, 5, 0},
                {2, -1, 0, 1, 1},
                {2, -4, -3, 1, 0},
                {2, 0, 0, 0, 1},
                {3, 4, 1, 4, 2},
                {3, 4, 2, 5, 0},
                {1, 7, 0, 8, 0},
                {1, -1, 0, 1, 0},
                {0, -1, -1, -1, -1},
                {2, Integer.MAX_VALUE, 0, Integer.MAX_VALUE, 1},
                {1, Integer.MAX_VALUE, 0, Integer.MIN_VALUE, 0}
        }) {
            var mapId = new GUID();
            var before = list(mapId, row[0], row[1], row[2]);
            var zone = zone(before);
            var operation = NativeInitiativeAdvance.operation(mapId, true, message -> {
                throw new AssertionError("Proposal must not dispatch");
            });
            var expected = before.toBuilder().setRound(row[3]).setCurrent(row[4]).build();
            check(operation.observe().apply(zone).equals(before.toByteString()), "raw baseline");
            check(operation.propose().apply(zone).join().equals(expected.toByteString()),
                    "transition from round " + row[1] + ", index " + row[2] + ", count " + row[0]);
            check(zone.getInitiative().equals(before), "proposal preserves source");
        }
    }

    private static void preservationAndWire() throws Exception {
        var mapId = new GUID();
        var tokenId = new GUID().toString();
        var secondId = new GUID().toString();
        var before = InitiativeListDto.newBuilder()
                .setZoneId(mapId.toString()).setRound(4).setCurrent(0).setHideNpc(true)
                .addTokens(TokenInitiativeDto.newBuilder().setTokenId(tokenId).setHolding(true)
                        .setState(StringValue.of("12 + Dex / ☃")))
                .addTokens(TokenInitiativeDto.newBuilder().setTokenId(tokenId).setHolding(true)
                        .setState(StringValue.of("")))
                .addTokens(TokenInitiativeDto.newBuilder().setTokenId(secondId)).build();
        var originalZone = zone(before);
        var zone = originalZone.toBuilder()
                .setUnknownFields(unknown(10001, 91))
                .setTokens(0, originalZone.getTokens(0).toBuilder()
                        .setUnknownFields(unknown(10002, 92)))
                .build();
        var captured = new ArrayList<Message>();
        var operation = NativeInitiativeAdvance.operation(mapId, true, captured::add);
        var expected = before.toBuilder().setCurrent(1).build();
        var baseline = operation.observe().apply(zone);
        var proposed = operation.propose().apply(zone).join();
        check(baseline.equals(before.toByteString()), "all baseline fields preserved");
        check(proposed.equals(expected.toByteString()), "duplicate held occurrence is next");
        check(captured.isEmpty(), "observation and proposal are inert");

        var proposal = proposal(operation, mapId, baseline, proposed);
        operation.dispatch().accept(proposal);
        check(captured.size() == 1, "exactly one envelope");
        var expectedMessage = Message.newBuilder()
                .setUpdateInitiativeMsg(UpdateInitiativeMsg.newBuilder().setList(expected)).build();
        check(captured.getFirst().toByteString().equals(expectedMessage.toByteString()), "exact full update envelope");
        var wire = Message.parseFrom(captured.getFirst().toByteString()).getUpdateInitiativeMsg();
        check(!wire.hasOwnerPermission(), "campaign owner permission omitted");
        check(wire.getList().equals(expected), "NPC visibility, holds and string presence retained");

        // A changed field or stale occurrence cannot be smuggled into the approved transition.
        rejected(() -> operation.dispatch().accept(proposal(operation, mapId, baseline,
                expected.toBuilder().setHideNpc(false).build().toByteString())));
        rejected(() -> operation.dispatch().accept(proposal(operation, mapId, baseline,
                expected.toBuilder().setCurrent(2).build().toByteString())));
        rejected(() -> operation.dispatch().accept(proposal(operation, mapId, baseline,
                ByteString.copyFrom(new byte[]{(byte) 0xff}))));
        rejected(() -> operation.dispatch().accept(proposal(operation, new GUID(), baseline, proposed)));
        rejected(() -> operation.dispatch().accept(proposal(operation, mapId, baseline, baseline)));
        check(captured.size() == 1, "invalid wire proposals cannot dispatch");
    }

    private static void malformedSnapshots() {
        var mapId = new GUID();
        var before = list(mapId, 2, 1, 0);
        var zone = zone(before);
        var operation = NativeInitiativeAdvance.operation(mapId, true, message -> {
            throw new AssertionError("Invalid snapshots must not dispatch");
        });
        for (var malformed : List.of(
                zone.toBuilder().setId(new GUID().toString()).build(),
                zone.toBuilder().clearInitiative().build(),
                zone.toBuilder().setInitiative(before.toBuilder().setZoneId(new GUID().toString())).build(),
                zone.toBuilder().setInitiative(before.toBuilder().setCurrent(2)).build(),
                zone.toBuilder().setInitiative(before.toBuilder().setCurrent(Integer.MAX_VALUE)).build(),
                zone.toBuilder().setInitiative(before.toBuilder().setTokens(1,
                        TokenInitiativeDto.newBuilder().setTokenId(new GUID().toString()))).build(),
                zone.toBuilder().setInitiative(before.toBuilder().setTokens(1,
                        TokenInitiativeDto.newBuilder().setTokenId(""))).build(),
                zone.toBuilder().setInitiative(before.toBuilder().setTokens(1,
                        TokenInitiativeDto.newBuilder().setTokenId("invalid-guid")))
                        .setTokens(1, TokenDto.newBuilder().setId("invalid-guid")).build(),
                zone.toBuilder().setInitiative(before.toBuilder().setUnknownFields(unknown(10003, 93))).build(),
                zone.toBuilder().setInitiative(before.toBuilder().setTokens(1,
                        before.getTokens(1).toBuilder().setUnknownFields(unknown(10004, 94)))).build(),
                zone.toBuilder().setInitiative(before.toBuilder().setTokens(1,
                        before.getTokens(1).toBuilder().setState(StringValue.newBuilder().setValue("12")
                                .setUnknownFields(unknown(10005, 95))))).build(),
                zone.toBuilder().addTokens(zone.getTokens(0)).build())) {
            rejected(() -> operation.observe().apply(malformed));
            rejected(() -> operation.propose().apply(malformed).join());
        }
        rejected(() -> NativeInitiativeAdvance.operation(mapId, false, message -> {
            throw new AssertionError("Unproven framework cannot dispatch");
        }));
    }

    private static void parityFixture() throws Exception {
        var fixturePath = System.getProperty("maptool.initiativeParityFixture");
        check(fixturePath != null && !fixturePath.isBlank(), "cross-language fixture path supplied by launcher");
        var fixture = Path.of(fixturePath);
        var lines = Files.readAllLines(fixture).stream().filter(line -> !line.isBlank()).toList();
        check(lines.size() == 3, "three cross-language wire records");
        var decoder = Base64.getDecoder();
        var before = InitiativeListDto.parseFrom(decoder.decode(lines.get(0)));
        var expected = ByteString.copyFrom(decoder.decode(lines.get(1)));
        var expectedEnvelope = ByteString.copyFrom(decoder.decode(lines.get(2)));
        var mapId = GUID.valueOf(before.getZoneId());
        var captured = new ArrayList<Message>();
        var operation = NativeInitiativeAdvance.operation(mapId, true, captured::add);
        var raw = zone(before);
        var baseline = operation.observe().apply(raw);
        var proposed = operation.propose().apply(raw).join();
        check(baseline.equals(ByteString.copyFrom(decoder.decode(lines.get(0)))), "parity baseline");
        check(proposed.equals(expected), "parity proposal");
        operation.dispatch().accept(proposal(operation, mapId, baseline, proposed));
        check(captured.size() == 1 && captured.getFirst().toByteString().equals(expectedEnvelope),
                "parity exact encoded message");
    }

    private static NativeMutation.Proposal proposal(NativeMutation.Operation operation, GUID mapId,
                                                     ByteString baseline, ByteString proposed) {
        var scope = new NativeMutationRefresh.Scope(new GUID().toString(), 1, mapId.toString(), "Synthetic GM",
                ServerPolicyDto.getDefaultInstance(), false, false, false, 1);
        return new NativeMutation.Proposal(UUID.randomUUID(), UUID.randomUUID(), scope, operation.name(),
                operation.target(), baseline, proposed, Long.MAX_VALUE);
    }

    private static InitiativeListDto list(GUID mapId, int count, int round, int current) {
        var result = InitiativeListDto.newBuilder().setZoneId(mapId.toString()).setRound(round).setCurrent(current);
        for (int index = 0; index < count; index++)
            result.addTokens(TokenInitiativeDto.newBuilder().setTokenId(new GUID().toString()));
        return result.build();
    }

    private static ZoneDto zone(InitiativeListDto list) {
        var result = ZoneDto.newBuilder().setId(list.getZoneId()).setInitiative(list);
        list.getTokensList().stream().map(TokenInitiativeDto::getTokenId).distinct()
                .map(id -> TokenDto.newBuilder().setId(id).build()).forEach(result::addTokens);
        return result.build();
    }

    private static UnknownFieldSet unknown(int number, long value) {
        return UnknownFieldSet.newBuilder()
                .addField(number, UnknownFieldSet.Field.newBuilder().addVarint(value).build()).build();
    }

    private static void rejected(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Invalid initiative accepted");
        } catch (IllegalArgumentException | IllegalStateException expected) {
            // The mutation coordinator classifies the validation failure as unsent.
        }
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }
}
