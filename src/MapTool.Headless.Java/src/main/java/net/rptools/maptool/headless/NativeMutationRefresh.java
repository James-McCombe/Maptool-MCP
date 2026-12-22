// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.server.proto.ServerPolicyDto;
import net.rptools.maptool.server.proto.ZoneDto;

/** Internal read barrier. GetZone has no response identifier or compare-and-swap guarantee. */
final class NativeMutationRefresh {
    private static final int MAX_TIMEOUT_MS = 15_000;
    private static final long DRAIN_NS = TimeUnit.MILLISECONDS.toNanos(MAX_TIMEOUT_MS);

    record Snapshot(ZoneDto zone, boolean activityCursorReset) {
        @Override public String toString() { return "Native map refresh snapshot"; }
    }

    record Scope(String campaignId, long campaignGeneration, String mapId, String playerName,
                 ServerPolicyDto serverPolicy, boolean initiativePanelButtonsDisabled,
                 boolean initiativeOwnerPermissions, boolean initiativeMovementLock, long policyEpoch) {
        @Override public String toString() { return "Native mutation scope"; }
    }

    static final class Rejected extends IllegalStateException {
        private final boolean activityCursorReset;

        Rejected(String reason, boolean activityCursorReset) {
            super(reason);
            this.activityCursorReset = activityCursorReset;
        }

        boolean activityCursorReset() { return activityCursorReset; }
    }

    private NativeMutationRefresh() {}

    private static void requireModelThread() {
        if (!EventQueue.isDispatchThread()) throw new IllegalStateException("Native model thread required");
    }

    static Scope scope(MapToolClient client, GUID mapId) {
        return scope(client, mapId, () -> NativeAdapter.pathPreviewAvailable(client));
    }

    // The health seam allows a disconnected synthetic transport to exercise the same barrier.
    static Scope scope(MapToolClient client, GUID mapId, BooleanSupplier healthy) {
        requireModelThread();
        Objects.requireNonNull(mapId);
        if (StageOne.failure.get() != null || StageOne.stopping.getCount() == 0
                || !healthy.getAsBoolean() || !client.getPlayer().isGM()
                || StageOne.campaignGeneration() <= 0)
            throw new IllegalStateException("Native GM session unavailable");
        var campaign = client.getCampaign();
        if (campaign == null || campaign.getZone(mapId) == null)
            throw new IllegalArgumentException("Unknown map");
        var policy = NativeDistances.serverPolicy(client);
        if (policy == null || !NativeEvents.mutationPolicyAvailable())
            throw new IllegalStateException("Native mutation policy unavailable");
        return new Scope(campaign.getId().toString(), StageOne.campaignGeneration(), mapId.toString(),
                client.getPlayer().getName(), policy.toDto(), campaign.isInitiativePanelButtonsDisabled(),
                campaign.isInitiativeOwnerPermissions(), campaign.isInitiativeMovementLock(),
                NativeEvents.mutationPolicyEpoch());
    }

    static CompletableFuture<Snapshot> request(MapToolClient client, GUID mapId, int timeoutMillis) {
        return request(client, mapId, timeoutMillis, () -> NativeAdapter.pathPreviewAvailable(client));
    }

    static CompletableFuture<Snapshot> request(MapToolClient client, GUID mapId, int timeoutMillis,
                                                BooleanSupplier healthy) {
        requireModelThread();
        if (timeoutMillis <= 0 || timeoutMillis > MAX_TIMEOUT_MS)
            throw new IllegalArgumentException("Invalid native refresh deadline");
        if (NativeEvents.synchronizing()) throw new IllegalStateException("Map reconciliation pending");
        var scope = scope(client, mapId, healthy);
        var pending = new Pending(client, mapId, scope, healthy, timeoutMillis);
        NativeEvents.startMutationRefresh(pending);
        return pending.result;
    }

    static void cancel(CompletableFuture<Snapshot> request) {
        requireModelThread();
        NativeEvents.cancelMutationRefresh(Objects.requireNonNull(request));
    }

    static final class Pending {
        final MapToolClient client;
        final GUID mapId;
        final Campaign campaign;
        final Zone originalZone;
        final Scope scope;
        final BooleanSupplier healthy;
        final CompletableFuture<Snapshot> result = new CompletableFuture<>();
        final AtomicLong latestCandidate = new AtomicLong();
        final long deadline;
        long sentAfter;
        boolean activityCursorReset;
        private String invalidReason;

        Pending(MapToolClient client, GUID mapId, Scope scope, BooleanSupplier healthy, int timeoutMillis) {
            this.client = client;
            this.mapId = mapId;
            this.scope = scope;
            this.healthy = healthy;
            campaign = client.getCampaign();
            originalZone = campaign.getZone(mapId);
            deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        }

        void checkScope(MapToolClient incomingClient, Zone expectedZone) {
            if (result.isDone() || invalidReason != null) return;
            try {
                if (incomingClient != client || client.getCampaign() != campaign
                        || campaign.getZone(mapId) != expectedZone
                        || !scope.equals(NativeMutationRefresh.scope(client, mapId, healthy)))
                    invalidate("Native refresh scope changed");
            } catch (RuntimeException | LinkageError error) {
                invalidate("Native refresh scope unavailable");
            }
        }

        void invalidate(String reason) {
            if (invalidReason == null) invalidReason = reason;
        }

        void publishFailure() {
            if (invalidReason != null) result.completeExceptionally(new Rejected(invalidReason, activityCursorReset));
        }

        void publish(ZoneDto raw) {
            if (System.nanoTime() - deadline >= 0) invalidate("Native map refresh timed out");
            publishFailure();
            result.complete(new Snapshot(raw, activityCursorReset));
        }

        boolean poll() {
            checkScope(client, originalZone);
            var now = System.nanoTime();
            if (now - deadline >= 0) invalidate("Native map refresh timed out");
            publishFailure();
            // Even cancelled/expired reads can still arrive. Hold the gate for a bounded drain
            // period, then require session termination instead of risking a miscorrelated read.
            return now - deadline >= DRAIN_NS || StageOne.failure.get() != null
                    || StageOne.stopping.getCount() == 0;
        }
    }
}
