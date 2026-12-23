// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.ZoneDto;

/** Private control-channel adapter for an explicitly attested vanilla GM session. */
final class NativeMutationIpc {
    private static final Set<String> OPERATIONS = Set.of(
            "prepare_mutation", "approve_mutation", "cancel_mutation");
    private static final int MAX_CAMPAIGN_MAPS = 128;
    private static final int MAX_CAMPAIGN_TOKENS = 4096;
    private static final int MAX_MAP_BYTES = 16 * 1024 * 1024;
    private static final int MAX_INITIATIVE_BYTES = 1024 * 1024;
    private static final int MAX_INITIATIVE_ENTRIES = 1024;

    private final MapToolClient client;
    private final Campaign campaign;
    private final long generation;
    private final GUID mapId;
    private final String playerName;
    private final List<String> roster;
    private final NativeMutation coordinator;
    private boolean retired;
    private Work active;
    private Work last;

    private static final class Work {
        final UUID key;
        NativeMutation.Preparation preparation;
        NativeMutation.Proposal proposal;
        NativeMutation.Result result;
        boolean grantConsumed;

        Work(UUID key) { this.key = key; }
    }

    private NativeMutationIpc(MapToolClient client, Campaign campaign, GUID mapId) {
        this.client = client;
        this.campaign = campaign;
        this.generation = StageOne.campaignGeneration();
        this.mapId = mapId;
        this.playerName = client.getPlayer().getName();
        this.roster = roster(client);
        this.coordinator = NativeMutation.forClient(client);
    }

    static boolean handles(String operation) { return OPERATIONS.contains(operation); }

    static NativeMutationIpc activate(MapToolClient client, Configuration config) {
        requireEdt();
        config.requireMutationMode();
        if (config.mutationScope() == null) return null;
        String[] scope = config.mutationScope().split(":");
        try {
            var campaign = client.getCampaign();
            if (!guid(scope[0]).equals(campaign.getId())) return null;
            var ipc = new NativeMutationIpc(client, campaign, guid(scope[1]));
            if (ipc.scopeValid()) return ipc;
            ipc.close();
        } catch (RuntimeException | LinkageError ignored) {
            // The observer remains usable with invalid or unavailable mutation scope.
        }
        return null;
    }

    private static void requireEdt() {
        if (!EventQueue.isDispatchThread()) throw new IllegalStateException("Model thread required");
    }

    private static GUID guid(String value) {
        if (value == null || !value.matches("[0-9A-F]{32}"))
            throw new IllegalArgumentException("Canonical native GUID required");
        return GUID.valueOf(value);
    }

    private static UUID uuid(JsonObject parameters, String name) {
        String value = NativeAdapter.requireString(parameters, name);
        UUID parsed = UUID.fromString(value);
        if (!parsed.toString().equals(value) || parsed.equals(new UUID(0, 0)))
            throw new IllegalArgumentException("Canonical UUID required");
        return parsed;
    }

    private static void keys(JsonObject parameters, String... expected) {
        if (!parameters.keySet().equals(Set.of(expected)))
            throw new IllegalArgumentException("Unexpected mutation fields");
    }

    private static int coordinate(JsonObject parameters, String name) {
        var value = parameters.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
            throw new IllegalArgumentException("Integer cell coordinate required");
        int parsed = value.getAsBigDecimal().intValueExact();
        if (Math.abs((long) parsed) > 2048) throw new IllegalArgumentException("Cell outside bounds");
        return parsed;
    }

    private static List<String> roster(MapToolClient client) {
        return client.getPlayerList().stream().map(player -> player.getName() + "\0" + player.getRole())
                .sorted().toList();
    }

    private boolean scopeValid() {
        if (retired || !NativeAdapter.pathPreviewAvailable(client) || !StageOne.passiveRuntimeReady()
                || !NativeEvents.mutationPolicyAvailable() || StageOne.campaignGeneration() != generation
                || client.getCampaign() != campaign || !NativeAddOns.isUnchangedEmptyHandshake()
                || !playerName.equals(client.getPlayer().getName())
                || !roster.equals(roster(client)) || roster.isEmpty() || roster.size() > 2
                || roster.stream().distinct().count() != roster.size()
                || client.getPlayerList().stream().anyMatch(player -> !player.isGM())
                || campaign.getZones().size() > MAX_CAMPAIGN_MAPS
                || !campaign.getMacroButtonPropertiesArray().isEmpty()
                || !campaign.getGmMacroButtonPropertiesArray().isEmpty()) return false;
        var target = campaign.getZone(mapId);
        if (target == null || target.hasFog()) return false;
        int tokens = 0;
        for (var zone : campaign.getZones()) {
            tokens += zone.getAllTokens().size();
            if (tokens > MAX_CAMPAIGN_TOKENS) return false;
            for (var token : zone.getAllTokens()) {
                if (token.getName() == null || token.getName().regionMatches(true, 0, "Lib:", 0, 4)
                        || !token.getMacroPropertiesMap(false).isEmpty()) return false;
            }
        }
        return true;
    }

    void observeScope() {
        requireEdt();
        if (!retired) {
            boolean valid;
            try {
                valid = scopeValid();
            } catch (RuntimeException | LinkageError failure) {
                valid = false;
            }
            if (!valid) {
                close();
                NativeAdapter.event("mutation_session_invalidated", Map.of("reason", "scope_lost"));
            }
        }
    }

    void close() {
        requireEdt();
        retired = true;
        coordinator.close();
    }

    private boolean eligible(NativeMutationRefresh.Scope scope) {
        return scopeValid() && scope.campaignGeneration() == generation
                && scope.campaignId().equals(campaign.getId().toString())
                && scope.playerName().equals(playerName)
                && scope.mapId().equals(mapId.toString());
    }

    private void dispatch(Message message) {
        // Send only the operation's validated native envelope. This deliberately avoids the
        // local model update performed by ServerCommandClientImpl and any desktop callbacks.
        if (!scopeValid()) throw new IllegalStateException("Mutation scope unavailable");
        if (!message.hasUpdateInitiativeMsg() && !message.hasPutTokenMsg())
            throw new IllegalArgumentException("Unsupported mutation envelope");
        client.getConnection().sendMessage(message);
    }

    private NativeMutation.Operation operation(JsonObject parameters) {
        String name = NativeAdapter.requireString(parameters, "operation");
        if (!mapId.equals(guid(NativeAdapter.requireString(parameters, "mapId"))))
            throw new IllegalArgumentException("Map outside mutation scope");
        NativeMutation.Operation nativeOperation;
        switch (name) {
            case "advance_initiative" -> {
                keys(parameters, "requestKey", "operation", "mapId");
                nativeOperation = NativeInitiativeAdvance.operation(mapId, true, this::dispatch);
            }
            case "move_token" -> {
                keys(parameters, "requestKey", "operation", "mapId", "tokenId", "to");
                var token = guid(NativeAdapter.requireString(parameters, "tokenId"));
                var to = parameters.getAsJsonObject("to");
                keys(to, "x", "y");
                nativeOperation = NativeTokenMovement.operation(client, mapId, token,
                        coordinate(to, "x"), coordinate(to, "y"), true, this::dispatch);
            }
            default -> throw new IllegalArgumentException("Unknown mutation operation");
        }
        return new NativeMutation.Operation(nativeOperation.name(), nativeOperation.target(),
                zone -> nativeOperation.observe().apply(bounded(zone)),
                zone -> nativeOperation.propose().apply(bounded(zone)), nativeOperation.dispatch(),
                scope -> eligible(scope) && nativeOperation.eligible().test(scope));
    }

    private ZoneDto bounded(ZoneDto zone) {
        if (!scopeValid() || !mapId.toString().equals(zone.getId()) || zone.getHasFog()
                || zone.getSerializedSize() > MAX_MAP_BYTES
                || zone.getInitiative().getTokensCount() > MAX_INITIATIVE_ENTRIES
                || zone.getInitiative().getSerializedSize() > MAX_INITIATIVE_BYTES)
            throw new IllegalStateException("Mutation snapshot outside supported scope");
        return zone;
    }

    void respond(String operation, JsonObject parameters, Consumer<Object> reply) {
        requireEdt();
        UUID key = uuid(parameters, "requestKey");
        switch (operation) {
            case "prepare_mutation" -> prepare(key, parameters, reply);
            case "approve_mutation" -> approve(key, parameters, reply);
            case "cancel_mutation" -> cancel(key, parameters, reply);
            default -> throw new IllegalArgumentException("Unknown mutation control request");
        }
    }

    private void prepare(UUID key, JsonObject parameters, Consumer<Object> reply) {
        observeScope();
        if (retired || coordinator.frozen() || active != null
                || last != null && last.key.equals(key))
            throw new IllegalStateException("Mutation unavailable");
        var operation = operation(parameters);
        var work = new Work(key);
        if (NativeEvents.synchronizing()) {
            // A previously cancelled GetZone still owns the uncorrelated read gate until
            // it drains. This is a temporary unsent result, not a revoked mutation session.
            work.result = new NativeMutation.Result(NativeMutation.Outcome.UNSENT,
                    NativeMutation.Reason.REFRESH_FAILED, null, false);
            last = work;
            reply.accept(result(work.result));
            return;
        }
        work.preparation = coordinator.prepareWithOutcome(mapId, operation);
        active = work;
        work.preparation.proposal().whenComplete((proposal, failure) -> {
            if (failure == null) {
                work.proposal = proposal;
                reply.accept(proposal(proposal));
            } else {
                work.preparation.completion().thenAccept(result -> reply.accept(result(result)));
            }
        });
        work.preparation.completion().thenAccept(result -> {
            work.result = result;
            if (active == work) {
                active = null;
                last = work;
            }
        });
    }

    private void approve(UUID key, JsonObject parameters, Consumer<Object> reply) {
        keys(parameters, "requestKey", "id", "sessionId");
        UUID id = uuid(parameters, "id");
        UUID sessionId = uuid(parameters, "sessionId");
        var work = active;
        if (work == null && last != null && last.result != null
                && last.result.outcome() == NativeMutation.Outcome.UNSENT
                && last.result.reason() == NativeMutation.Reason.EXPIRED) {
            // An exact first grant can cross the expiry timer in transit. Preserve the known
            // unsent result without reopening the proposal or allowing the grant to be replayed.
            work = last;
        }
        if (work == null || !work.key.equals(key) || work.proposal == null
                || work.grantConsumed
                || !work.proposal.id().equals(id) || !work.proposal.sessionId().equals(sessionId))
            throw new IllegalStateException("Mutation approval unavailable");
        work.grantConsumed = true;
        observeScope();
        // A scope transition may already have settled the exact work. Return that outcome.
        if (work.result != null) reply.accept(result(work.result));
        else coordinator.approve(new NativeMutation.Approval(work.proposal, true))
                .thenAccept(result -> reply.accept(result(result)));
    }

    private void cancel(UUID key, JsonObject parameters, Consumer<Object> reply) {
        keys(parameters, "requestKey");
        if (active != null && active.key.equals(key)) {
            var work = active;
            coordinator.cancel();
            work.preparation.completion().thenAccept(result -> reply.accept(result(result)));
        } else if (last != null && last.key.equals(key)) {
            reply.accept(result(last.result));
        } else {
            reply.accept(result(new NativeMutation.Result(NativeMutation.Outcome.UNSENT,
                    NativeMutation.Reason.REJECTED_APPROVAL, null, false)));
        }
    }

    private Map<String, Object> proposal(NativeMutation.Proposal proposal) {
        var scope = proposal.scope();
        var projected = new LinkedHashMap<String, Object>();
        projected.put("id", proposal.id().toString());
        projected.put("sessionId", proposal.sessionId().toString());
        projected.put("scope", Map.of("campaignId", scope.campaignId(),
                "campaignGeneration", scope.campaignGeneration(), "mapId", scope.mapId(),
                "playerName", scope.playerName(), "serverPolicy", Base64.getEncoder().encodeToString(scope.serverPolicy().toByteArray()),
                "initiativePanelButtonsDisabled", scope.initiativePanelButtonsDisabled(),
                "initiativeOwnerPermissions", scope.initiativeOwnerPermissions(),
                "initiativeMovementLock", scope.initiativeMovementLock(), "policyEpoch", scope.policyEpoch()));
        projected.put("operation", proposal.operation());
        projected.put("target", proposal.target());
        projected.put("expected", Base64.getEncoder().encodeToString(proposal.expected().toByteArray()));
        projected.put("proposed", Base64.getEncoder().encodeToString(proposal.proposed().toByteArray()));
        projected.put("expiresAtEpochMillis", proposal.expiresAtEpochMillis());
        projected.put("activityCursorReset", coordinator.activityCursorReset(proposal));
        if (proposal.operation().equals("move_token")) {
            var grid = campaign.getZone(mapId).getGrid();
            projected.put("grid", Map.of("size", grid.getSize(), "offsetX", grid.getOffsetX(), "offsetY", grid.getOffsetY()));
        }
        return projected;
    }

    private Map<String, Object> result(NativeMutation.Result result) {
        Objects.requireNonNull(result);
        var projected = new LinkedHashMap<String, Object>();
        projected.put("id", result.proposal() == null ? null : result.proposal().id().toString());
        projected.put("sessionId", coordinator.sessionId().toString());
        projected.put("outcome", result.outcome().name());
        projected.put("reason", result.reason().name());
        projected.put("activityCursorReset", result.activityCursorReset());
        return projected;
    }
}
