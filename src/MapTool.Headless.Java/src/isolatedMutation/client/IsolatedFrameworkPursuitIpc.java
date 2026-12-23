// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import com.google.protobuf.ByteString;
import java.awt.EventQueue;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.walker.astar.PathPreview;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.server.ServerCommand;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.ZoneDto;

import static net.rptools.maptool.headless.FrameworkPursuitFixture.*;
import static net.rptools.maptool.headless.IsolatedDatastoreClient.onEdt;
import static net.rptools.maptool.headless.VanillaFixture.*;

/** Isolated writer. Every grant covers one exact turn phase and its fixed local handlers. */
final class IsolatedFrameworkPursuitIpc extends MapToolClient
        implements NativeMutationIpc.Fixture, NativeTokenDeltas.Fixture, NativeRehearsalClient {
    private enum Phase { NEW, PREPARED, INITIALIZED, REGISTERED, RETIRED }
    private final CombinedInitialization initialization;
    private volatile Phase phase = Phase.NEW;
    private static final GUID MAP = GUID.valueOf(MAP_ID);
    private final IsolatedFrameworkPursuitTransport wire;
    private final FrameworkPursuitCallbacks callbacks;
    private final LinkedRefreshSource linkedSource;
    private ZoneDto baseline;
    private CampaignDto linkedBaseline;
    private RestrictedFixture.Timeline restrictedTimeline;
    private int completed;
    private Attempt attempt;

    IsolatedFrameworkPursuitIpc(LocalPlayer player, IsolatedFrameworkPursuitTransport wire) {
        super(player, wire);
        this.wire = wire;
        callbacks = new FrameworkPursuitCallbacks(this, wire::wireWrites, wire.linked(), wire.restricted());
        linkedSource = wire.linked() ? new LinkedRefreshSource(this, wire) : null;
        initialization = wire.combined() ? new CombinedInitialization(this, wire) : null;
        if (isCombined()) callbacks.combinedData(initialization);
    }

    static int launch(Configuration config, LocalPlayer player, Connection transport) throws Exception {
        IsolatedNetworkGuard.requireMode("client");
        require(IsolatedPreferencesFactory.isActive() && transport instanceof IsolatedFrameworkPursuitTransport
                && IsolatedFixtureTransport.WRITER.equals(player.getName()), "Restricted pursuit writer required");
        var client = new IsolatedFrameworkPursuitIpc(player, (IsolatedFrameworkPursuitTransport) transport);
        return NativeAdapter.launch(config, transport, client);
    }

    @Override public ServerCommand getServerCommand() { return callbacks; }

    boolean isCombined() { return initialization != null; }
    boolean isLinked() { return linkedSource != null; }
    boolean isRestricted() { return wire.restricted(); }
    NativeMutation linkedCoordinator() {
        require(isLinked() && combinedValid(), "Linked mutation source unavailable");
        return linkedSource.coordinator();
    }
    boolean linkedZone(Zone zone) {
        return isLinked() && zone != null && getCampaign().getZone(zone.getId()) == zone
                && LinkedFixture.MAP_IDS.contains(zone.getId().toString());
    }
    boolean ownsCombined(CombinedInitialization gate) { return gate != null && gate == initialization; }
    int combinedCalls() { return callbacks.combinedCalls(); }

    @Override public NativeFixtureClient.Rehearsal rehearsal() {
        return isCombined() ? initialization.rehearsal() : null;
    }
    @Override public void beforeWrite(String type, String namespace, String property) {
        require(isCombined(), "No datastore grant");
        initialization.beforeWrite(type, namespace, property);
    }
    @Override public void afterWrite() {
        require(isCombined(), "No datastore grant");
        initialization.afterWrite();
    }
    @Override public void cancelPendingWrite() {
        if (isCombined()) initialization.cancelPendingWrite();
    }

    // Private supervisor controls on the isolated adapter's stdin, before normal readiness.
    // No MCP tool or caller-supplied library, actor or script enters this channel.
    void startCombined(BlockingQueue<String> requests, Consumer<Object> respond) throws Exception {
        prepareCombined();
        String first = control(requests, "combined_initialize");
        initializeCombined();
        respond.accept(Map.of("id", first, "success", true, "result", Map.of("phase", "initialized")));
        String second = control(requests, "combined_confirm");
        require(!first.equals(second), "Reused supervisor request");
        confirmCombined();
        respond.accept(Map.of("id", second, "success", true, "result", Map.of("phase", "registered")));
    }

    // Shutdown has closed admission but has not yet cleared the native model.
    // Read the writer's actual datastore again, independently of transport counters.
    void verifyCombinedCompletion() throws Exception {
        onEdt(() -> {
            require(phase == Phase.REGISTERED && completed == wire.operationCount() && wire.clean()
                    && wire.verified() == frameAfter(completed) && wire.wireWrites() == frameAfter(completed)
                    && wire.dataWrites() == wire.expectedDataWrites() && !wire.dataArmed() && initialization.completed(),
                    "Incomplete combined writer");
            callbacks.checkCombined(completed);
            assertLocal(frameAfter(completed));
            return null;
        });
        initialization.verifyData(wire.expectedDataWrites());
    }

    private String control(BlockingQueue<String> requests, String operation) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        while (System.nanoTime() < deadline && wire.clean() && wire.isAlive() && StageOne.stopping.getCount() != 0) {
            String line = requests.poll(200, TimeUnit.MILLISECONDS);
            if (line == null) continue;
            // Match the entire compact request emitted by NativeAdapterProcess, including empty parameters.
            String prefix = "{\"id\":\"";
            String suffix = "\",\"operation\":\"" + operation + "\",\"parameters\":{}}";
            require(line.length() == prefix.length() + 32 + suffix.length() && line.startsWith(prefix)
                    && line.endsWith(suffix) && requests.isEmpty(), "Unexpected supervisor control");
            String id = line.substring(prefix.length(), prefix.length() + 32);
            require(id.matches("[a-f0-9]{32}"), "Invalid supervisor request");
            return id;
        }
        throw new IllegalStateException("Missing supervisor control");
    }

    private boolean healthy() {
        return EventQueue.isDispatchThread() && isCombined() && wire.clean() && wire.isAlive()
                && getConnection().isAlive() && getState() == State.Connected && getPlayer().isGM()
                && getPlayerList().size() == 2 && getPlayerList().stream().allMatch(p -> p.isGM())
                && StageOne.stopping.getCount() != 0 && StageOne.passiveRuntimeReady()
                && StageOne.campaignGeneration() == 1 && NativeEvents.mutationPolicyAvailable()
                && wire.wireDataVerified() && wire.wireAddOnsVerified() && "ready".equals(NativeGameData.status());
    }

    void prepareCombined() throws Exception {
        require(!EventQueue.isDispatchThread() && isCombined() && phase == Phase.NEW, "Unexpected combined preparation");
        // Until each transition finishes the writer is ineligible for further work.
        phase = Phase.RETIRED;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!onEdt(this::healthy)) {
            require(wire.clean() && StageOne.stopping.getCount() != 0 && System.nanoTime() < deadline,
                    "Combined import unavailable");
            Thread.sleep(25);
        }
        onEdt(() -> {
            var imported = wire.initialCampaign();
            if (isLinked()) {
                linkedBaseline = wire.linkedBaseline();
                if (isRestricted()) restrictedTimeline = RestrictedFixture.timeline(linkedBaseline);
                baseline = LinkedFixture.zone(linkedBaseline, MAP_ID);
                LinkedFixture.assertCampaign(linkedBaseline, imported);
            } else {
                baseline = ChaseFixture.baselineFor(imported.getZones(0));
                assertCampaign(imported, baseline);
            }
            assertLocal(0);
            NativeContext.switchMap(getCampaign().getZone(MAP));
            return null;
        });
        initialization.verifyData(0);
        var read = onEdt(() -> isLinked() ? linkedSource.refresh(MAP, 5_000, this::healthy)
                : NativeMutationRefresh.request(this, MAP, 5_000, this::healthy)).get(8, TimeUnit.SECONDS);
        require(read.activityCursorReset(), "Unverified combined import");
        assertZone(baseline, read.zone());
        initialization.prepare();
        onEdt(() -> {
            assertLocal(0);
            if (isLinked()) require(groupMatches(linkedBaseline), "Linked startup group differs");
            wire.milestone("initReady", baseline, combinedCalls());
            return null;
        });
        phase = Phase.PREPARED;
    }

    void initializeCombined() throws Exception {
        require(!EventQueue.isDispatchThread() && phase == Phase.PREPARED, "Unexpected initialization");
        phase = Phase.RETIRED;
        onEdt(() -> {
            assertLocal(0);
            wire.armData();
            return null;
        });
        initialization.initialize();
        onEdt(() -> {
            assertLocal(0);
            callbacks.bindCombined(initialization.registered());
            wire.milestone("initialized", baseline, combinedCalls());
            return null;
        });
        phase = Phase.INITIALIZED;
    }

    void confirmCombined() throws Exception {
        require(!EventQueue.isDispatchThread() && phase == Phase.INITIALIZED, "Unexpected host confirmation");
        phase = Phase.RETIRED;
        onEdt(() -> {
            assertLocal(0);
            wire.confirmData();
            initialization.requireRetained();
            callbacks.checkCombined(0);
            wire.milestone("registered", baseline, combinedCalls());
            phase = Phase.REGISTERED;
            return null;
        });
    }

    boolean combinedValid() {
        if (!EventQueue.isDispatchThread() || phase != Phase.REGISTERED) return false;
        try {
            initialization.requireRetained();
            return true;
        } catch (RuntimeException | LinkageError lost) {
            phase = Phase.RETIRED;
            return false;
        }
    }

    private void checkCombined(int step) {
        require(combinedValid(), "Combined registration changed");
        callbacks.checkCombined(step);
    }

    // Only the socket-disabled scripted peer can exercise the first pair without MCP.
    void combinedExercise(int step) {
        require(IsolatedCombinedTests.offlinePeer(wire) && step == completed && step < (isRestricted() ? RestrictedFixture.OPERATION_COUNT : 2),
                "Scripted combined peer required");
        checkCombined(step);
        var before = zoneAt(frameAfter(step));
        assertZone(before, getCampaign().getZone(MAP).toDto());
        if (isLinked()) {
            assertLocal(frameAfter(step));
            require(groupMatches(linkedCampaignAt(frameAfter(step))),
                    "Linked test baseline group differs");
        }
        callbacks.execute(baseline, step, before, zoneAt(frameAfter(step + 1)));
        checkCombined(++completed);
    }

    CompletableFuture<NativeMutationRefresh.Snapshot> linkedReadForTest() {
        require(isLinked() && IsolatedCombinedTests.offlinePeer(wire) && wire.clean(), "Scripted linked peer required");
        return linkedSource.refresh(MAP, 5_000, this::healthy);
    }

    void cancelLinkedReadForTest(CompletableFuture<NativeMutationRefresh.Snapshot> request) {
        require(isLinked() && IsolatedCombinedTests.offlinePeer(wire), "Scripted linked peer required");
        linkedSource.cancel(request);
    }

    @Override public GUID fixtureMap() {
        if (isCombined()) checkCombined(0);
        else baseline = ChaseFixture.baselineFor(getCampaign().getZone(MAP).toDto());
        assertLocal(0);
        return MAP;
    }

    @Override public boolean localLibrary(Zone zone) { return callbacks.localLibrary(zone); }
    @Override public void cleanup() { phase = Phase.RETIRED; callbacks.uninstall(); }
    @Override public Map<String, Object> evidence() { return callbacks.evidence(attempt.step); }
    @Override public void verified() {
        if (isCombined()) checkCombined(completed + 1);
        completed++;
    }

    private int frameAfter(int step) {
        return isRestricted() ? RestrictedFixture.framesAfterStep(step) : isLinked() ? LinkedFixture.framesAfterStep(step) : framesAfterStep(step);
    }

    private CampaignDto linkedCampaignAt(int frame) {
        return isRestricted() ? restrictedTimeline.campaign(frame) : LinkedFixture.expectedCampaign(linkedBaseline, frame);
    }

    private ZoneDto zoneAt(int frame) {
        return isLinked() ? LinkedFixture.zone(linkedCampaignAt(frame), MAP_ID)
                : expectedZone(baseline, frame);
    }

    private void assertLocal(int frame) {
        if (isLinked()) LinkedFixture.assertCampaign(linkedCampaignAt(frame), getCampaign().toDto());
        else assertCampaign(getCampaign().toDto(), zoneAt(frame));
    }

    private boolean groupMatches(CampaignDto expected) {
        var group = linkedSource.latest();
        for (String id : LinkedFixture.MAP_IDS)
            if (!IsolatedEncounterTransport.sameZone(group.get(id), LinkedFixture.zone(expected, id))) return false;
        return true;
    }

    private void assertObservedGroup(ZoneDto raw) {
        var group = linkedSource.latest();
        require(raw.equals(group.get(MAP_ID)), "Linked primary snapshot differs from read group");
        var live = getCampaign().toDto();
        require(live.getZonesCount() == LinkedFixture.MAP_IDS.size()
                && live.toBuilder().clearZones().build().equals(linkedBaseline.toBuilder().clearZones().build()),
                "Linked campaign fields changed");
        for (String id : LinkedFixture.MAP_IDS)
            assertZone(group.get(id), LinkedFixture.zone(live, id));
    }

    @Override public NativeMutation.Operation operation(String name, GUID actor, int x, int y) {
        var work = new Attempt(completed);
        attempt = work;
        return new NativeMutation.Operation(name, actor == null ? MAP_ID : actor.toString(),
                work::observe, work::plan, work::dispatch,
                scope -> work == attempt && completed == work.step && work.allowed(name, actor, x, y)
                        && CAMPAIGN_ID.equals(scope.campaignId()) && MAP_ID.equals(scope.mapId())
                        && !scope.initiativePanelButtonsDisabled() && scope.serverPolicy().getUsingAstarPathfinding()
                        && !scope.serverPolicy().getVblBlocksMove()
                        && (!isRestricted() || RestrictedFog.validPolicy(getServerPolicy()))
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
            turn = step < wire.operationCount() ? ChaseFixture.turn(step / 2) : null;
            firstFrame = frameAfter(step);
            lastFrame = turn == null ? firstFrame : frameAfter(step + 1);
            before = zoneAt(firstFrame);
            after = zoneAt(lastFrame);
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
            if (isLinked()) return observeLinked(raw);
            assertZone(raw, getCampaign().getZone(MAP).toDto());
            if (!dispatched) {
                require(wire.wireWrites() == firstFrame, "Unexpected prior pursuit writes");
                assertZone(before, raw);
                // Let the transport verify the pristine one-map import on its first read.
                if (isCombined()) checkCombined(step);
                else if (!callbacks.installed()) {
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
            if (isCombined()) checkCombined(step + 1);
            assertZone(after, raw);
            require(wire.wireWrites() == lastFrame && wire.verified() == lastFrame,
                    "Incomplete pursuit frame sequence");
            return target(after);
        }

        private ByteString observeLinked(ZoneDto raw) {
            assertObservedGroup(raw);
            if (!dispatched) {
                require(wire.wireWrites() == firstFrame
                        && groupMatches(linkedCampaignAt(firstFrame)),
                        "Linked baseline group differs");
                assertLocal(firstFrame);
                checkCombined(step);
                return target(before);
            }
            checkCombined(step + 1);
            var finalCampaign = linkedCampaignAt(lastFrame);
            if (groupMatches(finalCampaign)) {
                assertLocal(lastFrame);
                require(wire.wireWrites() == lastFrame && wire.verified() == lastFrame,
                        "Incomplete linked operation sequence");
                return target(after);
            }
            // The transport independently accepts only ordered, non-regressing
            // projections of dispatched frames for each map. A mixed read group
            // can be an incomplete prefix, even if the primary map is already final.
            require(wire.verified() == firstFrame, "Linked read group diverged after verification");
            var observed = linkedSource.latest();
            for (String id : LinkedFixture.MAP_IDS) {
                boolean known = false;
                for (int frame = firstFrame; frame <= lastFrame; frame++) {
                    if (IsolatedEncounterTransport.sameZone(observed.get(id),
                            LinkedFixture.zone(linkedCampaignAt(frame), id))) {
                        known = true;
                        break;
                    }
                }
                require(known, "Unexpected linked snapshot");
            }
            return target(before);
        }

        CompletableFuture<ByteString> plan(ZoneDto raw) {
            require(++plans <= 2, "Repeated pursuit plan");
            assertZone(before, raw);
            if (isLinked()) assertLocal(firstFrame);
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
                    if (isLinked()) assertLocal(firstFrame);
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
            if (isCombined()) checkCombined(step);
            if (isLinked()) {
                assertLocal(firstFrame);
                require(groupMatches(linkedCampaignAt(firstFrame)),
                        "Linked approval snapshot changed");
            }
            dispatched = true;
            callbacks.execute(baseline, step, before, after);
            require(wire.wireWrites() == lastFrame, "Incomplete pursuit dispatch");
        }
    }
}
