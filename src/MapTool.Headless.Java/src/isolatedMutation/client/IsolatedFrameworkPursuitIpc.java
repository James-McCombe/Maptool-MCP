// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import com.google.protobuf.ByteString;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.walker.astar.PathPreview;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.server.ServerCommand;
import net.rptools.maptool.server.proto.ZoneDto;

import static net.rptools.maptool.headless.FrameworkPursuitFixture.*;
import static net.rptools.maptool.headless.VanillaFixture.*;

/** Isolated writer. Every grant covers one exact turn phase and its fixed local handlers. */
final class IsolatedFrameworkPursuitIpc extends MapToolClient
        implements NativeMutationIpc.Fixture, NativeTokenDeltas.Fixture {
    private static final GUID MAP = GUID.valueOf(MAP_ID);
    private final IsolatedFrameworkPursuitTransport wire;
    private final FrameworkPursuitCallbacks callbacks;
    private ZoneDto baseline;
    private int completed;
    private Attempt attempt;

    private IsolatedFrameworkPursuitIpc(LocalPlayer player, IsolatedFrameworkPursuitTransport wire) {
        super(player, wire);
        this.wire = wire;
        callbacks = new FrameworkPursuitCallbacks(this, wire::wireWrites);
    }

    static int launch(Configuration config, LocalPlayer player, Connection transport) throws Exception {
        IsolatedNetworkGuard.requireMode("client");
        require(IsolatedPreferencesFactory.isActive() && transport instanceof IsolatedFrameworkPursuitTransport
                && IsolatedFixtureTransport.WRITER.equals(player.getName()), "Restricted pursuit writer required");
        var client = new IsolatedFrameworkPursuitIpc(player, (IsolatedFrameworkPursuitTransport) transport);
        return NativeAdapter.launch(config, transport, client);
    }

    @Override public ServerCommand getServerCommand() { return callbacks; }

    @Override public GUID fixtureMap() {
        baseline = ChaseFixture.baselineFor(getCampaign().getZone(MAP).toDto());
        assertCampaign(getCampaign().toDto(), baseline);
        return MAP;
    }

    @Override public boolean localLibrary(Zone zone) { return callbacks.localLibrary(zone); }
    @Override public void cleanup() { callbacks.uninstall(); }
    @Override public Map<String, Object> evidence() { return callbacks.evidence(attempt.step); }
    @Override public void verified() { completed++; }

    @Override public NativeMutation.Operation operation(String name, GUID actor, int x, int y) {
        var work = new Attempt(completed);
        attempt = work;
        return new NativeMutation.Operation(name, actor == null ? MAP_ID : actor.toString(),
                work::observe, work::plan, work::dispatch,
                scope -> work == attempt && completed == work.step && work.allowed(name, actor, x, y)
                        && CAMPAIGN_ID.equals(scope.campaignId()) && MAP_ID.equals(scope.mapId())
                        && !scope.initiativePanelButtonsDisabled() && scope.serverPolicy().getUsingAstarPathfinding()
                        && !scope.serverPolicy().getVblBlocksMove()
                        && scope.serverPolicy().getMovementMetric().name().equals("ONE_TWO_ONE")
                        && NativeContext.currentZone() == getCampaign().getZone(MAP)
                        && NativeContext.selection(NativeContext.currentZone()).getSelectedTokenIds().isEmpty());
    }

    private final class Attempt {
        final int step;
        final boolean move;
        final ChaseFixture.Turn turn;
        final int firstFrame, lastFrame;
        final ZoneDto before, after;
        int plans;
        boolean dispatched;

        Attempt(int step) {
            this.step = step;
            move = step % 2 == 0;
            turn = step < ChaseFixture.OPERATION_COUNT ? ChaseFixture.turn(step / 2) : null;
            firstFrame = framesAfterStep(step);
            lastFrame = turn == null ? firstFrame : framesAfterStep(step + 1);
            before = expectedZone(baseline, firstFrame);
            after = expectedZone(baseline, lastFrame);
        }

        boolean allowed(String name, GUID actor, int x, int y) {
            return turn != null && (move
                    ? name.equals("move_token") && actor != null && turn.tokenId().equals(actor.toString())
                            && x == turn.destination().getX() && y == turn.destination().getY()
                    : name.equals("advance_initiative") && actor == null);
        }

        private ByteString target(ZoneDto checked) {
            return move ? token(checked, turn.tokenId()).toByteString() : checked.getInitiative().toByteString();
        }

        ByteString observe(ZoneDto raw) {
            assertZone(raw, getCampaign().getZone(MAP).toDto());
            if (!dispatched) {
                require(wire.wireWrites() == firstFrame, "Unexpected prior pursuit writes");
                assertZone(before, raw);
                // Let the transport verify the pristine one-map import on its first read.
                if (!callbacks.installed()) {
                    require(step == 0, "Lost synthetic handler registry");
                    assertCampaign(getCampaign().toDto(), baseline);
                    callbacks.install();
                }
                return target(before);
            }
            // The pin can snapshot an earlier queue position. Only the exact prior zone
            // or delta-only prefix permits bounded read retries. Neither verifies Next.
            if (raw.getInitiative().equals(before.getInitiative()) && !move) {
                if (zoneSha256(raw).equals(zoneSha256(before))) assertZone(before, raw);
                else assertZone(expectedZone(baseline, firstFrame + 1), raw);
                return target(before);
            }
            if (move && token(raw, turn.tokenId()).equals(token(before, turn.tokenId()))) {
                assertZone(before, raw);
                return target(before);
            }
            assertZone(after, raw);
            require(wire.wireWrites() == lastFrame && wire.verified() == lastFrame,
                    "Incomplete pursuit frame sequence");
            return target(after);
        }

        CompletableFuture<ByteString> plan(ZoneDto raw) {
            require(++plans <= 2, "Repeated pursuit plan");
            assertZone(before, raw);
            if (!move) return CompletableFuture.completedFuture(target(after));

            // NativePathPreview owns worker cancellation, timeout and stale input checks.
            // Re-run the entire native search after approval without a vanilla mutation grant.
            String id = "framework-pursuit-" + UUID.randomUUID();
            var request = new JsonObject();
            request.addProperty("mapId", MAP_ID);
            request.addProperty("tokenId", turn.tokenId());
            request.addProperty("includeDetails", true);
            var to = new JsonObject();
            to.addProperty("cellX", turn.destination().getX());
            to.addProperty("cellY", turn.destination().getY());
            request.add("to", to);
            var result = new CompletableFuture<ByteString>();
            result.whenComplete((ignored, failure) -> {
                if (result.isCancelled()) {
                    var cancel = new JsonObject();
                    cancel.addProperty("requestId", id);
                    NativePathPreview.cancel(cancel);
                }
            });
            NativePathPreview.start(IsolatedFrameworkPursuitIpc.this, id, request, response -> {
                if (result.isDone()) return;
                try {
                    var details = (Map<?, ?>) response.get("result");
                    var cells = turn.cells().stream().map(p -> Map.of("cellX", p.getX(), "cellY", p.getY())).toList();
                    require(attempt == this && id.equals(response.get("id")) && Boolean.TRUE.equals(response.get("success"))
                            && "success".equals(details.get("status")) && "available".equals(details.get("detailsStatus"))
                            && CAMPAIGN_ID.equals(details.get("campaignId")) && MAP_ID.equals(details.get("mapId"))
                            && turn.tokenId().equals(details.get("tokenId")) && cells.equals(details.get("cells"))
                            && details.get("distance") instanceof Double cost && cost > 0 && cost <= turn.budgetUnits(),
                            "Pursuit preview differs from approved route");
                    var zone = getCampaign().getZone(MAP);
                    assertZone(raw, zone.toDto());
                    var route = turn.cells().stream().map(p -> new PathPreview.Cell(p.getX(), p.getY())).toList();
                    var moved = NativeMoveToken.moved(token(raw, turn.tokenId()), zone.getGrid(), route);
                    require(moved.equals(token(after, turn.tokenId())), "Pursuit movement payload differs");
                    result.complete(target(after));
                } catch (RuntimeException | LinkageError failure) {
                    result.completeExceptionally(failure);
                }
            });
            return result;
        }

        void dispatch(NativeMutation.Proposal proposal) {
            require(!dispatched && attempt == this && plans == 2 && proposal.expected().equals(target(before))
                    && proposal.proposed().equals(target(after)) && firstFrame == wire.wireWrites(),
                    "Pursuit approval drift");
            dispatched = true;
            callbacks.execute(baseline, step, before, after);
            require(wire.wireWrites() == lastFrame, "Incomplete pursuit dispatch");
        }
    }
}
