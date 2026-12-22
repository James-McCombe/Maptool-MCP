// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.InvalidProtocolBufferException;
import java.util.HashSet;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.InvalidGUIDException;
import net.rptools.maptool.server.proto.InitiativeListDto;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.UpdateInitiativeMsg;
import net.rptools.maptool.server.proto.ZoneDto;

/** Internal proof of Next on a trusted, known vanilla synthetic fixture. */
final class NativeInitiativeAdvance {
    private static final String NEXT = "advance_initiative";

    private NativeInitiativeAdvance() {}

    // The fixture owner must explicitly establish vanilla context. The passive library registry
    // cannot establish the absence of initiative veto/commit hooks. Only tests supply a capture.
    static NativeMutation.Operation operation(GUID mapId, boolean knownVanillaSynthetic,
                                              Consumer<Message> capture) {
        if (!knownVanillaSynthetic) throw new IllegalArgumentException("Vanilla synthetic context required");
        String target = Objects.requireNonNull(mapId).toString();
        Objects.requireNonNull(capture);
        return new NativeMutation.Operation(NEXT, target,
                zone -> validatedList(target, zone).toByteString(),
                zone -> CompletableFuture.completedFuture(advance(validatedList(target, zone)).toByteString()),
                proposal -> dispatch(target, proposal, capture),
                scope -> eligible(target, scope));
    }

    private static boolean eligible(String target, NativeMutationRefresh.Scope scope) {
        // The coordinator captures a native GM scope with explicit campaign/server policy;
        // the Initiative panel can disable Next even for a GM.
        return scope != null && target.equals(scope.mapId()) && scope.serverPolicy() != null
                && scope.policyEpoch() > 0 && !scope.initiativePanelButtonsDisabled();
    }

    private static InitiativeListDto validatedList(String target, ZoneDto zone) {
        if (!target.equals(zone.getId()) || !zone.hasInitiative())
            throw new IllegalArgumentException("Initiative map unavailable");
        var list = zone.getInitiative();
        validateList(target, list);
        var members = new HashSet<String>();
        for (var token : zone.getTokensList()) {
            if (!canonicalGuid(token.getId()) || !members.add(token.getId()))
                throw new IllegalArgumentException("Ambiguous map token membership");
        }
        for (var entry : list.getTokensList()) {
            if (!members.contains(entry.getTokenId()))
                throw new IllegalArgumentException("Initiative token unavailable on map");
        }
        return list;
    }

    private static boolean canonicalGuid(String id) {
        try {
            return GUID.valueOf(id).toString().equals(id);
        } catch (InvalidGUIDException invalid) {
            return false;
        }
    }

    private static void validateList(String target, InitiativeListDto list) {
        if (!target.equals(list.getZoneId()))
            throw new IllegalArgumentException("Initiative list map mismatch");
        if (list.getTokensCount() != 0 && list.getCurrent() >= list.getTokensCount())
            throw new IllegalArgumentException("Invalid initiative current index");

        // The pinned server uses InitiativeList.fromDto/toDto, which canonicalizes GUIDs and
        // drops unknown fields. Refuse a lossy update, including unknown fields inside state.
        if (!list.getUnknownFields().asMap().isEmpty())
            throw new IllegalArgumentException("Unsupported initiative list fields");
        for (var entry : list.getTokensList()) {
            if (!canonicalGuid(entry.getTokenId()) || !entry.getUnknownFields().asMap().isEmpty()
                    || !entry.getState().getUnknownFields().asMap().isEmpty())
                throw new IllegalArgumentException("Unsupported initiative entry");
        }
    }

    private static InitiativeListDto advance(InitiativeListDto list) {
        if (list.getTokensCount() == 0) return list;

        // MapTool 1.18.9 InitiativeList.nextInitiative computes both values from the old ones.
        // Its model method also fires macro hooks and updates the server; it is unsuitable here.
        int current = list.getCurrent();
        boolean wrap = current + 1 >= list.getTokensCount();
        int nextCurrent = current < 0 || wrap ? 0 : current + 1;
        int round = list.getRound();
        int nextRound = round < 0 ? 1 : wrap ? round + 1 : round;
        return list.toBuilder().setCurrent(nextCurrent).setRound(nextRound).build();
    }

    private static void dispatch(String target, NativeMutation.Proposal proposal, Consumer<Message> capture) {
        if (!NEXT.equals(proposal.operation()) || !target.equals(proposal.target())
                || !eligible(target, proposal.scope()))
            throw new IllegalArgumentException("Invalid initiative proposal scope");
        try {
            var baseline = InitiativeListDto.parseFrom(proposal.expected());
            validateList(target, baseline);
            var proposed = advance(baseline);
            if (baseline.equals(proposed) || !baseline.toByteString().equals(proposal.expected())
                    || !proposed.toByteString().equals(proposal.proposed()))
                throw new IllegalArgumentException("Invalid initiative advancement");
            // Mirror ServerCommandClientImpl.updateInitiative(list, null) without a real client,
            // local update, or owner-permission change. Emit only the approved full-list message.
            capture.accept(Message.newBuilder().setUpdateInitiativeMsg(
                    UpdateInitiativeMsg.newBuilder().setList(proposed)).build());
        } catch (InvalidProtocolBufferException invalid) {
            throw new IllegalArgumentException("Invalid initiative proposal payload", invalid);
        }
    }
}
