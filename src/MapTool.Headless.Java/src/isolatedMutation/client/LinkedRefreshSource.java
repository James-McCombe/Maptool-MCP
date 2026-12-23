// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.server.proto.ZoneDto;

/** Three serial native read barriers; no atomic campaign snapshot is implied. */
final class LinkedRefreshSource implements NativeMutation.Source {
    private final IsolatedFrameworkPursuitIpc client;
    private final IsolatedFrameworkPursuitTransport wire;
    private Group current;
    private Map<String, ZoneDto> latest = Map.of();

    LinkedRefreshSource(IsolatedFrameworkPursuitIpc client, IsolatedFrameworkPursuitTransport wire) {
        require(wire.linked());
        this.client = client;
        this.wire = wire;
    }

    NativeMutation coordinator() {
        return new NativeMutation(this, Duration.ofMinutes(2), Duration.ofSeconds(5),
                Duration.ofSeconds(10), Duration.ofMillis(200));
    }

    @Override public NativeMutationRefresh.Scope scope(GUID mapId) {
        return NativeMutationRefresh.scope(client, mapId);
    }

    @Override public CompletableFuture<NativeMutationRefresh.Snapshot> refresh(GUID mapId, int timeoutMillis) {
        return refresh(mapId, timeoutMillis, () -> NativeAdapter.pathPreviewAvailable(client));
    }

    CompletableFuture<NativeMutationRefresh.Snapshot> refresh(GUID mapId, int timeoutMillis, BooleanSupplier healthy) {
        require(EventQueue.isDispatchThread() && current == null && wire.clean() && wire.canStartLinkedGroup() && healthy.getAsBoolean()
                && VanillaFixture.MAP_ID.equals(mapId.toString()) && timeoutMillis > 0);
        latest = Map.of();
        var group = new Group(NativeMutationRefresh.scope(client, mapId, healthy), timeoutMillis, healthy);
        current = group;
        group.next();
        return group.result;
    }

    Map<String, ZoneDto> latest() {
        require(EventQueue.isDispatchThread() && current == null && latest.size() == wire.linkedReadOrder().size()
                && latest.equals(wire.linkedGroup()));
        return latest;
    }

    @Override public void cancel(CompletableFuture<NativeMutationRefresh.Snapshot> request) {
        require(EventQueue.isDispatchThread());
        var group = current;
        if (group == null || group.result != request) return;
        current = null;
        if (group.pending != null) NativeMutationRefresh.cancel(group.pending);
        // A partial read group cannot become a later baseline.
        wire.reject("linked-read-cancelled");
        request.cancel(false);
    }

    @Override public boolean resetCursor(CompletableFuture<NativeMutationRefresh.Snapshot> request) {
        require(EventQueue.isDispatchThread());
        var group = current;
        return group != null && group.result == request && (group.reset
                || group.pending != null && NativeEvents.mutationRefreshResetCursor(group.pending));
    }

    private final class Group {
        final NativeMutationRefresh.Scope scope;
        final BooleanSupplier healthy;
        final long deadline;
        final CompletableFuture<NativeMutationRefresh.Snapshot> result = new CompletableFuture<>();
        final Map<String, ZoneDto> snapshots = new LinkedHashMap<>();
        CompletableFuture<NativeMutationRefresh.Snapshot> pending;
        int index;
        boolean reset;

        Group(NativeMutationRefresh.Scope scope, int timeoutMillis, BooleanSupplier healthy) {
            this.scope = scope;
            this.healthy = healthy;
            deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        }

        void next() {
            if (current != this) return;
            try {
                require(wire.clean() && healthy.getAsBoolean()
                        && scope.equals(NativeMutationRefresh.scope(client, GUID.valueOf(VanillaFixture.MAP_ID), healthy)));
                long left = deadline - System.nanoTime();
                require(left > 0);
                String id = wire.linkedReadOrder().get(index);
                int wait = (int) Math.max(1, Math.min(15_000, TimeUnit.NANOSECONDS.toMillis(left)));
                var request = NativeMutationRefresh.request(client, GUID.valueOf(id), wait, healthy);
                pending = request;
                request.whenComplete((snapshot, failure) -> {
                    Runnable receive = () -> received(request, id, snapshot, failure);
                    if (EventQueue.isDispatchThread()) receive.run();
                    else EventQueue.invokeLater(receive);
                });
            } catch (RuntimeException | LinkageError failure) {
                fail();
            }
        }

        void received(CompletableFuture<NativeMutationRefresh.Snapshot> request, String id,
                      NativeMutationRefresh.Snapshot snapshot, Throwable failure) {
            if (current != this || pending != request) return;
            pending = null;
            if (failure instanceof NativeMutationRefresh.Rejected rejected) reset |= rejected.activityCursorReset();
            if (failure != null || snapshot == null) {
                fail();
                return;
            }
            reset |= snapshot.activityCursorReset();
            try {
                require(id.equals(snapshot.zone().getId()) && snapshots.putIfAbsent(id, snapshot.zone()) == null
                        && snapshot.activityCursorReset() && wire.clean() && System.nanoTime() < deadline);
                if (++index < wire.linkedReadOrder().size()) {
                    next();
                } else {
                    require(snapshots.equals(wire.linkedGroup()) && id.equals(VanillaFixture.MAP_ID));
                    latest = Map.copyOf(snapshots);
                    current = null;
                    result.complete(new NativeMutationRefresh.Snapshot(snapshot.zone(), reset));
                }
            } catch (RuntimeException | LinkageError rejected) {
                fail();
            }
        }

        void fail() {
            if (current != this) return;
            current = null;
            wire.reject("linked-read-failed");
            result.completeExceptionally(new NativeMutationRefresh.Rejected("Linked map refresh failed", reset));
        }
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("Linked map refresh rejected");
    }
}
