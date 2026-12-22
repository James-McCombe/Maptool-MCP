// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import com.google.protobuf.ByteString;
import com.google.protobuf.CodedOutputStream;
import java.awt.EventQueue;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.walker.astar.PathPreview;
import net.rptools.maptool.model.CellPoint;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.TokenDto;
import net.rptools.maptool.server.proto.WalkerMetricDto;
import net.rptools.maptool.server.proto.ZoneDto;

/** Internal single-token movement proof using a trusted, socket-free vanilla fixture. */
final class NativeTokenMovement {
    private static final String MOVE = "move_token";
    private static final int MAX_CELL = 2048;
    private static final int MAX_PATH_CELLS = 256;
    private static final int MAX_MAP_TOKENS = 128;
    private static final int MAX_TOKEN_BYTES = 1_048_576;
    private static final int MAX_MAP_BYTES = 16 * MAX_TOKEN_BYTES;

    private final MapToolClient client;
    private final GUID mapId, tokenId;
    private final PathPreview.Cell goal;
    private final Consumer<Message> capture;
    private final BiFunction<NativePathSnapshot, Long, PathPreview.Result> compute;

    // Each operation object belongs to one coordinator request. The authoritative map is retained
    // only to compare the two planning reads. Approval and verification carry the full token DTO.
    private ZoneDto initialZone;
    private int planningReads;
    private TokenDto checkedBefore, checkedAfter;
    private NativeMutationRefresh.Scope checkedScope;

    private NativeTokenMovement(MapToolClient client, GUID mapId, GUID tokenId, int goalX, int goalY,
                                Consumer<Message> capture,
                                BiFunction<NativePathSnapshot, Long, PathPreview.Result> compute) {
        this.client = Objects.requireNonNull(client);
        this.mapId = Objects.requireNonNull(mapId);
        this.tokenId = Objects.requireNonNull(tokenId);
        this.goal = new PathPreview.Cell(coordinate(goalX), coordinate(goalY));
        this.capture = Objects.requireNonNull(capture);
        this.compute = Objects.requireNonNull(compute);
    }

    static NativeMutation.Operation operation(MapToolClient client, GUID mapId, GUID tokenId,
                                              int goalX, int goalY, boolean knownVanillaSyntheticSingleWriter,
                                              Consumer<Message> capture) {
        return operation(client, mapId, tokenId, goalX, goalY, knownVanillaSyntheticSingleWriter,
                capture, NativePathSnapshot::compute);
    }

    // The trusted fixture owner explicitly establishes the absence of movement hooks and other
    // writers. Neither a GM role nor the passive library registry establishes those conditions.
    static NativeMutation.Operation operation(MapToolClient client, GUID mapId, GUID tokenId,
                                              int goalX, int goalY, boolean knownVanillaSyntheticSingleWriter,
                                              Consumer<Message> capture,
                                              BiFunction<NativePathSnapshot, Long, PathPreview.Result> compute) {
        if (!knownVanillaSyntheticSingleWriter)
            throw new IllegalArgumentException("Vanilla synthetic single-writer context required");
        var movement = new NativeTokenMovement(client, mapId, tokenId, goalX, goalY, capture, compute);
        return new NativeMutation.Operation(MOVE, tokenId.toString(), movement::observe,
                movement::plan, movement::dispatch, movement::eligible);
    }

    private boolean eligible(NativeMutationRefresh.Scope scope) {
        if (scope == null || !mapId.toString().equals(scope.mapId()) || scope.policyEpoch() <= 0
                || scope.serverPolicy() == null) return false;
        // PointerTool applies server and initiative movement locks to non-GMs. A stable GM
        // scope is still eligible, but any policy change invalidates the coordinator's approval.
        return scope.serverPolicy().getUsingAstarPathfinding()
                && scope.equals(NativeMutationRefresh.scope(client, mapId));
    }

    private Zone currentZone() {
        require(EventQueue.isDispatchThread() && NativeAdapter.pathPreviewAvailable(client),
                "Native GM session unavailable");
        var zone = client.getCampaign().getZone(mapId);
        require(zone != null, "Movement map unavailable");
        return zone;
    }

    private TokenDto observedToken(ZoneDto raw) {
        require(mapId.toString().equals(raw.getId()), "Movement map mismatch");
        require(raw.getTokensCount() <= MAX_MAP_TOKENS, "Movement map exceeds token limit");
        var matches = raw.getTokensList().stream()
                .filter(token -> tokenId.toString().equals(token.getId())).toList();
        require(matches.size() == 1, "Movement target absent or ambiguous");
        var token = currentZone().getToken(tokenId);
        var expected = matches.getFirst();
        require(expected.getSerializedSize() >= 0 && expected.getSerializedSize() <= MAX_TOKEN_BYTES,
                "Movement token exceeds snapshot limit");
        // Do not derive the write from the reconstructed native cache. Refuse the operation if
        // normalization through Token.fromDto lost or changed any part of the full incoming DTO.
        require(token != null && expected.equals(token.toDto()), "Native token differs from authoritative DTO");
        return expected;
    }

    private ByteString observe(ZoneDto raw) {
        return tokenBytes(observedToken(raw));
    }

    private PathPreview.Cell validatePlanningInputs(ZoneDto raw, Zone live, TokenDto token) {
        require(raw.getSerializedSize() >= 0 && raw.getSerializedSize() <= MAX_MAP_BYTES,
                "Movement map exceeds snapshot limit");
        require(!raw.getHasFog() && !live.hasFog(), "Movement requires a map without fog");
        require(live.getGrid() != null && live.getGrid().getClass() == SquareGrid.class,
                "Square grid required");
        require(raw.hasGrid() && raw.getGrid().equals(live.getGrid().toDto())
                        && Double.compare(raw.getUnitsPerCell(), live.getUnitsPerCell()) == 0
                        && raw.getAStarRounding().name().equals(live.getAStarRounding().name()),
                "Native grid differs from authoritative DTO");
        var start = NativeMoveToken.validate(token, live.getGrid());
        try {
            var catalog = (SquareGrid) live.getGrid().clone();
            var footprint = live.getToken(tokenId).getFootprint(catalog);
            require(footprint != null && footprint.getOccupiedCells(new CellPoint(0, 0))
                    .equals(Set.of(new CellPoint(0, 0))), "Single-cell footprint required");
        } catch (CloneNotSupportedException failure) {
            throw new IllegalStateException("Unsupported movement footprint", failure);
        }
        return start;
    }

    private CompletableFuture<ByteString> plan(ZoneDto raw) {
        var scope = NativeMutationRefresh.scope(client, mapId);
        require(eligible(scope), "Movement policy unavailable");
        require(++planningReads <= 2, "Movement operation already used");
        if (planningReads == 1) initialZone = raw;
        else {
            var baseline = initialZone;
            initialZone = null;
            require(raw.equals(baseline), "Authoritative movement map changed during approval");
        }
        var live = currentZone();
        var token = observedToken(raw);
        var start = validatePlanningInputs(raw, live, token);
        // An exact no-op has no movement history to update.
        if (start.equals(goal)) return CompletableFuture.completedFuture(tokenBytes(token));

        var id = "movement-mutation-" + UUID.randomUUID();
        var parameters = new JsonObject();
        parameters.addProperty("mapId", mapId.toString());
        parameters.addProperty("tokenId", tokenId.toString());
        var to = new JsonObject();
        to.addProperty("cellX", goal.x());
        to.addProperty("cellY", goal.y());
        parameters.add("to", to);
        parameters.addProperty("includeDetails", true);

        var result = new CompletableFuture<ByteString>();
        result.whenComplete((value, failure) -> {
            if (result.isCancelled()) {
                var cancel = new JsonObject();
                cancel.addProperty("requestId", id);
                NativePathPreview.cancel(cancel);
            }
        });
        NativePathPreview.start(client, id, parameters, response -> {
            if (result.isDone()) return;
            try {
                require(currentZone() == live && eligible(scope) && token.equals(observedToken(raw)),
                        "Movement inputs changed during preview");
                require(start.equals(validatePlanningInputs(raw, live, token)), "Movement anchor changed");
                var cells = route(response, id, scope, raw, start);
                var moved = NativeMoveToken.moved(token, live.getGrid(), cells);
                require(moved.getSerializedSize() <= MAX_TOKEN_BYTES, "Moved token exceeds snapshot limit");
                if (planningReads == 2) {
                    checkedScope = scope;
                    checkedBefore = token;
                    checkedAfter = moved;
                }
                result.complete(tokenBytes(moved));
            } catch (RuntimeException | LinkageError failure) {
                result.completeExceptionally(failure);
            }
        }, compute);
        return result;
    }

    private List<PathPreview.Cell> route(Map<String, Object> response, String id,
                                         NativeMutationRefresh.Scope scope, ZoneDto raw, PathPreview.Cell start) {
        require(id.equals(response.get("id")) && Boolean.TRUE.equals(response.get("success")),
                "Native movement preview unavailable");
        require(response.get("result") instanceof Map<?, ?>, "Malformed movement preview");
        var details = (Map<?, ?>) response.get("result");
        var policy = scope.serverPolicy();
        require("success".equals(details.get("status")) && "available".equals(details.get("detailsStatus"))
                        && scope.campaignId().equals(details.get("campaignId"))
                        && mapId.toString().equals(details.get("mapId"))
                        && tokenId.toString().equals(details.get("tokenId"))
                        && policy.getMovementMetric().name().equals(details.get("gridMetric"))
                        && raw.getAStarRounding().name().equals(details.get("rounding"))
                        && Double.valueOf(raw.getUnitsPerCell()).equals(details.get("unitsPerCell"))
                        && Boolean.valueOf(policy.getVblBlocksMove()).equals(details.get("vblBlocksMovement"))
                        && goal.equals(cell(details.get("to"))) && start.equals(cell(details.get("start"))),
                "Incomplete or stale movement preview");
        require(details.get("distance") instanceof Double distance && Double.isFinite(distance) && distance >= 0,
                "Malformed movement distance");
        require(details.get("cells") instanceof List<?>, "Missing movement cells");
        var projected = (List<?>) details.get("cells");
        require(projected.size() >= 2 && projected.size() <= MAX_PATH_CELLS
                        && Integer.valueOf(projected.size() - 1).equals(details.get("stepCount")),
                "Incomplete movement path");
        var cells = new ArrayList<PathPreview.Cell>();
        for (var point : projected) {
            var next = cell(point);
            if (!cells.isEmpty() && policy.getMovementMetric() == WalkerMetricDto.NO_DIAGONALS) {
                var previous = cells.getLast();
                require(previous.x() == next.x() || previous.y() == next.y(), "Disallowed diagonal movement");
            }
            cells.add(next);
        }
        require(start.equals(cells.getFirst()) && goal.equals(cells.getLast()), "Movement path endpoints changed");
        // The wire helper also validates each step, uniqueness, and coordinate conversions.
        return List.copyOf(cells);
    }

    private static PathPreview.Cell cell(Object value) {
        require(value instanceof Map<?, ?>, "Malformed movement cell");
        var cell = (Map<?, ?>) value;
        require(cell.keySet().equals(Set.of("cellX", "cellY"))
                && cell.get("cellX") instanceof Integer && cell.get("cellY") instanceof Integer,
                "Malformed movement cell");
        return new PathPreview.Cell(coordinate((int) cell.get("cellX")), coordinate((int) cell.get("cellY")));
    }

    private static int coordinate(int value) {
        require(value >= -MAX_CELL && value <= MAX_CELL, "Movement cell out of bounds");
        return value;
    }

    private static ByteString tokenBytes(TokenDto token) {
        // Protobuf maps are unordered. Compare their full values across refreshes without
        // requiring the server and the client to choose the same insertion/serialization order.
        var bytes = new byte[token.getSerializedSize()];
        var output = CodedOutputStream.newInstance(bytes);
        output.useDeterministicSerialization();
        try {
            token.writeTo(output);
            output.checkNoSpaceLeft();
        } catch (IOException failure) {
            throw new IllegalStateException("Unable to encode movement token", failure);
        }
        return ByteString.copyFrom(bytes);
    }

    private void dispatch(NativeMutation.Proposal proposal) {
        var before = checkedBefore;
        var after = checkedAfter;
        var scope = checkedScope;
        checkedBefore = null;
        checkedAfter = null;
        checkedScope = null;
        require(planningReads == 2 && before != null && after != null && scope != null
                        && MOVE.equals(proposal.operation()) && tokenId.toString().equals(proposal.target())
                        && scope.equals(proposal.scope()) && eligible(scope)
                        && !before.equals(after) && tokenBytes(before).equals(proposal.expected())
                        && tokenBytes(after).equals(proposal.proposed()), "Invalid movement proposal");
        capture.accept(NativeMoveToken.envelope(mapId.toString(), after));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }
}
