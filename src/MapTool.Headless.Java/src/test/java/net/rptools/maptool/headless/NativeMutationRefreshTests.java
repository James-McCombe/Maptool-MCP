// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.UnknownFieldSet;
import com.google.protobuf.ByteString;
import java.awt.EventQueue;
import java.lang.reflect.Proxy;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.ServerCommand;
import net.rptools.maptool.server.proto.*;

/** Exercises the actual event queue and serialized refresh gate through an inert transport. */
final class NativeMutationRefreshTests {
    static void run() throws Exception {
        var client = new Fixture();
        MapTool.initializeStageOne(client);
        NativeGameData.receiveHandshake(ConnectionSuccessfulMsg.newBuilder()
                .setServerPolicyDto(client.getServerPolicy().toDto()).build());
        var mapId = onEdt(() -> {
            client.getPlayer().setRole(Player.Role.GM);
            client.addPlayer(client.getPlayer());
            var campaign = new Campaign();
            var target = map(campaign, "Target");
            map(campaign, "Other");
            NativeEvents.enqueue(client, Message.newBuilder().setSetCampaignMsg(
                    SetCampaignMsg.newBuilder().setCampaign(campaign.toDto())).build());
            return target.getId();
        });
        onEdt(() -> {
            NativeAdapter.selection.switchTo(client.getCampaign().getZone(mapId));
            return null;
        });

        // The raw response carries an unknown field that the native model does not retain.
        // Verify that the barrier returns the original message, not a fabricated or reserialized DTO.
        var oldCursor = onEdt(() -> NativeActivity.cursor(client.getCampaign(), client.getCampaign().getZone(mapId)));
        var raw = onEdt(() -> dto(client, mapId).toBuilder().setName("Fresh")
                .setUnknownFields(UnknownFieldSet.newBuilder().addField(10000,
                        UnknownFieldSet.Field.newBuilder().addVarint(7).build()).build()).build());
        var read = onEdt(() -> {
            var pending = request(client, mapId, 1000);
            check(NativeEvents.synchronizing(), "map refresh reserves shared gate");
            rejects(() -> request(client, mapId, 1000));
            return pending;
        });
        var applied = read.thenApply(snapshot -> {
            check(EventQueue.isDispatchThread(), "refresh completion uses the model thread");
            check(!NativeEvents.synchronizing(), "gate cleared before completion");
            check(NativeAdapter.selection.currentZone() == client.getCampaign().getZone(mapId),
                    "selection reconciled before completion");
            check(snapshot.zone().equals(raw) && snapshot.activityCursorReset(), "original DTO and cursor reset");
            check(!NativeActivity.cursor(client.getCampaign(), client.getCampaign().getZone(mapId)).equals(oldCursor),
                    "activity history reset before completion");
            return snapshot;
        });
        receive(client, raw);
        check(result(applied).zone().getName().equals("Fresh"), "authoritative read returned");
        check(client.reads.get() == 1, "overlapping request transmitted nothing");

        // Existing passive reconciliation must share exactly the same slot.
        var missingToken = UpdateTokenPropertyMsg.newBuilder().setZoneGuid(mapId.toString())
                .setTokenGuid(new GUID().toString()).setProperty(TokenUpdateDto.setXY)
                .addValues(TokenPropertyValueDto.newBuilder().setIntValue(1))
                .addValues(TokenPropertyValueDto.newBuilder().setIntValue(2));
        NativeEvents.enqueue(client, Message.newBuilder().setUpdateTokenPropertyMsg(missingToken).build());
        onEdt(() -> {
            check(NativeEvents.synchronizing(), "passive reconciliation occupies the gate");
            rejects(() -> request(client, mapId, 1000));
            check(client.reads.get() == 2, "passive reconciliation uses one read");
            return null;
        });
        receive(client, raw);
        drained();

        var cancelled = onEdt(() -> {
            var pending = request(client, mapId, 1000);
            NativeMutationRefresh.cancel(pending);
            rejects(() -> request(client, mapId, 1000));
            return pending;
        });
        check(cancelled.isCancelled(), "caller cancelled before response");
        receive(client, raw);
        drained();
        check(cancelled.isCancelled(), "late reply cannot replace cancellation");

        var timedOut = onEdt(() -> request(client, mapId, 30));
        check(!rejected(timedOut).activityCursorReset(), "timeout did not yet reset cursor");
        onEdt(() -> {
            check(NativeEvents.synchronizing(), "timed-out read retained for draining");
            rejects(() -> request(client, mapId, 1000));
            return null;
        });
        receive(client, raw);
        drained();
        check(!rejected(timedOut).activityCursorReset(), "late reset cannot retroactively alter timeout result");

        var priorFrame = onEdt(() -> {
            // Enqueue before issuing GetZone while still in this EDT task. Its application
            // then occurs during the new pending read, despite having been received earlier.
            receive(client, raw.toBuilder().setName("Unsolicited").build());
            return request(client, mapId, 1000);
        });
        check(rejected(priorFrame).activityCursorReset(), "unsolicited replacement reports cursor reset");
        onEdt(() -> {
            check(NativeEvents.synchronizing(), "already-queued replacement does not satisfy read");
            return null;
        });
        receive(client, raw);
        drained();

        var changed = onEdt(() -> {
            var pending = request(client, mapId, 1000);
            var campaign = client.getCampaign();
            campaign.setInitiativePanelButtonsDisabled(!campaign.isInitiativePanelButtonsDisabled());
            return pending;
        });
        receive(client, raw);
        rejected(changed);
        drained();

        var unrelated = onEdt(() -> request(client, mapId, 1000));
        var other = onEdt(() -> client.getCampaign().getZones().stream()
                .filter(zone -> !zone.getId().equals(mapId)).findFirst().orElseThrow().toDto());
        receive(client, other);
        onEdt(() -> {
            check(!unrelated.isDone(), "other map cannot fulfill pending refresh");
            return null;
        });
        receive(client, raw);
        result(unrelated);
        drained();

        var lostRole = onEdt(() -> {
            var pending = request(client, mapId, 1000);
            client.getPlayer().setRole(Player.Role.PLAYER);
            return pending;
        });
        receive(client, raw);
        rejected(lostRole);
        drained();
        onEdt(() -> {
            rejects(() -> request(client, mapId, 1000));
            client.getPlayer().setRole(Player.Role.GM);
            return null;
        });

        policyPresenceAndApproval(client, mapId, raw);

        // Terminal by design. The first response cannot be trusted if another same-map
        // replacement has already arrived but remains queued for the model thread.
        var ambiguous = onEdt(() -> {
            var pending = request(client, mapId, 1000);
            receive(client, raw);
            receive(client, raw.toBuilder().setName("Concurrent replacement").build());
            return pending;
        });
        check(rejected(ambiguous).activityCursorReset(), "ambiguous applied replacement records cursor reset");
        onEdt(() -> {
            check(StageOne.failure.get() != null, "ambiguous responses invalidate session");
            rejects(() -> request(client, mapId, 1000));
            return null;
        });
        System.out.println("PASS native authoritative map refresh, reconciliation, lifecycle and ambiguity");
    }

    private static void policyPresenceAndApproval(Fixture client, GUID mapId, ZoneDto raw) throws Exception {
        var policy = onEdt(() -> client.getServerPolicy().toDto());
        var properties = onEdt(() -> client.getCampaign().getCampaignProperties().toDto());
        NativeEvents.enqueue(client, Message.newBuilder().setSetServerPolicyMsg(SetServerPolicyMsg.getDefaultInstance()).build());
        onEdt(() -> {
            rejects(() -> request(client, mapId, 1000));
            return null;
        });
        policy(client, policy);
        NativeEvents.enqueue(client, Message.newBuilder().setUpdateCampaignMsg(UpdateCampaignMsg.getDefaultInstance()).build());
        onEdt(() -> {
            rejects(() -> request(client, mapId, 1000));
            return null;
        });
        NativeEvents.enqueue(client, Message.newBuilder().setUpdateCampaignMsg(
                UpdateCampaignMsg.newBuilder().setProperties(properties)).build());

        // The production coordinator uses the same raw refresh gate. Simulate only its
        // session-ready boundary with an inert connection and do not invoke any write.
        var ready = NativeAdapter.class.getDeclaredField("ready");
        ready.setAccessible(true);
        ready.set(null, true);
        // As in NativePathPreviewTests, the opened bit represents the synthetic lifecycle
        // only. The Connection proxy cannot create a socket or transmit a native message.
        var opened = client.getConnection().getClass().getDeclaredField("opened");
        opened.setAccessible(true);
        opened.setBoolean(client.getConnection(), true);
        onEdt(() -> {
            check(StageOne.failure.get() == null && StageOne.stopping.getCount() != 0,
                    "policy-message fixture session remains healthy: " + StageOne.failure.get());
            check(client.getConnection().isAlive() && client.getState() == MapToolClient.State.Connected,
                    "inert transport reports connected");
            check(client.getPlayer().isGM() && client.getPlayerList().stream().anyMatch(p ->
                    p.isGM() && p.getName().equals(client.getPlayer().getName())), "fixture GM roster synchronized");
            check(NativeEvents.mutationPolicyAvailable(), "present policy and campaign properties restored");
            check(NativeAdapter.pathPreviewAvailable(client), "production native health guard satisfied");
            NativeMutationRefresh.scope(client, mapId);
            return null;
        });
        var writes = new AtomicInteger();
        var coordinator = onEdt(() -> NativeMutation.forClient(client));
        var operation = new NativeMutation.Operation("synthetic operation", "synthetic target",
                zone -> ByteString.copyFromUtf8(zone.getName()),
                zone -> CompletableFuture.completedFuture(ByteString.copyFromUtf8("Proposed")),
                proposal -> writes.incrementAndGet(), ignored -> true);
        var preparation = onEdt(() -> coordinator.prepare(mapId, operation));
        receive(client, raw);
        var proposal = result(preparation);
        check(proposal.scope().serverPolicy().equals(policy), "proposal captures current policy");

        policy(client, policy.toBuilder().setIsMovementLocked(!policy.getIsMovementLocked()).build());
        policy(client, policy);
        var current = onEdt(() -> NativeMutationRefresh.scope(client, mapId));
        check(current.serverPolicy().equals(proposal.scope().serverPolicy())
                && current.policyEpoch() > proposal.scope().policyEpoch(), "policy ABA produces a new scope epoch");
        var approval = onEdt(() -> coordinator.approve(new NativeMutation.Approval(proposal, true)));
        // Recheck may still perform a read, but it must not dispatch using the old scope.
        if (!approval.isDone()) receive(client, raw);
        var outcome = result(approval);
        check(outcome.outcome() == NativeMutation.Outcome.UNSENT && writes.get() == 0,
                "production coordinator rejected approval after restored policy");
        check(outcome.activityCursorReset(), "coordinator records native history reset");
        onEdt(() -> {
            coordinator.close();
            return null;
        });
        ready.set(null, false);
        opened.setBoolean(client.getConnection(), false);
    }

    private static void policy(Fixture client, ServerPolicyDto policy) {
        NativeEvents.enqueue(client, Message.newBuilder().setSetServerPolicyMsg(
                SetServerPolicyMsg.newBuilder().setPolicy(policy)).build());
    }

    private static Zone map(Campaign campaign, String name) {
        var zone = new Zone();
        zone.setGrid(new SquareGrid());
        zone.setBackgroundPaint(new DrawableColorPaint(0));
        zone.setName(name);
        campaign.putZone(zone);
        return zone;
    }

    private static ZoneDto dto(Fixture client, GUID id) {
        return client.getCampaign().getZone(id).toDto();
    }

    private static CompletableFuture<NativeMutationRefresh.Snapshot> request(Fixture client, GUID id, int timeout) {
        return NativeMutationRefresh.request(client, id, timeout, () -> true);
    }

    private static void receive(Fixture client, ZoneDto raw) {
        NativeEvents.enqueue(client, Message.newBuilder().setPutZoneMsg(
                PutZoneMsg.newBuilder().setZone(raw)).build());
    }

    private static void drained() throws Exception {
        onEdt(() -> {
            check(!NativeEvents.synchronizing() && StageOne.failure.get() == null, "refresh drained without failure");
            return null;
        });
    }

    private static <T> T onEdt(Callable<T> work) throws Exception {
        var task = new FutureTask<>(work);
        EventQueue.invokeAndWait(task);
        return task.get();
    }

    private static <T> T result(CompletableFuture<T> future) throws Exception {
        return future.get(5, TimeUnit.SECONDS);
    }

    private static NativeMutationRefresh.Rejected rejected(CompletableFuture<?> future) throws Exception {
        try {
            result(future);
            throw new AssertionError("Rejected refresh completed successfully");
        } catch (ExecutionException expected) {
            if (expected.getCause() instanceof NativeMutationRefresh.Rejected failure) return failure;
            throw new AssertionError("Refresh rejection classified", expected);
        }
    }

    private static void rejects(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Invalid refresh accepted");
        } catch (IllegalStateException expected) {}
    }

    private static void check(boolean condition, String failure) {
        if (!condition) throw new AssertionError(failure);
    }

    private static final class Fixture extends MapToolClient {
        final AtomicInteger reads = new AtomicInteger();
        private final ServerCommand commands = (ServerCommand) Proxy.newProxyInstance(
                ServerCommand.class.getClassLoader(), new Class<?>[] {ServerCommand.class},
                (proxy, method, args) -> {
                    if (!method.getName().equals("getZone"))
                        throw new AssertionError("Unexpected fixture command " + method.getName());
                    reads.incrementAndGet();
                    return null;
                });

        Fixture() throws Exception {
            super(new LocalPlayer("mutation-refresh-fixture", "fixture"), inertConnection());
        }

        @Override public ServerCommand getServerCommand() { return commands; }
        @Override public State getState() { return State.Connected; }
    }

    private static Connection inertConnection() {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getId" -> "mutation-refresh-fixture";
                    case "isAlive" -> true;
                    case "getError", "close", "addMessageHandler", "removeMessageHandler",
                            "addDisconnectHandler", "removeDisconnectHandler", "addActivityListener",
                            "removeActivityListener" -> null;
                    default -> throw new AssertionError("Unexpected fixture transport " + method.getName());
                });
    }
}
