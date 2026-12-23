// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.ByteString;
import java.awt.EventQueue;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import javax.swing.Timer;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.server.proto.ZoneDto;

/** One session's approval and verification state. All transitions occur on the EDT. */
final class NativeMutation {
    // The adapter process owns one native session. Never replace a closed or frozen coordinator
    // while that process is running, even if a second caller requests the same client.
    private record Production(MapToolClient client, NativeMutation coordinator) {}
    private static Production production;

    private final UUID sessionId = UUID.randomUUID();
    private final Source source;
    private final int approvalMillis;
    private final int readMillis;
    private final int planningMillis;
    private final int verificationMillis;
    private final int retryMillis;
    private Pending pending;
    private Result lastResult;
    private boolean closed;
    private boolean frozen;

    // Operation-specific code
    // must supply a lossless comparison of all relevant inputs and the complete proposed state.
    // Proposal work starts on the EDT, may complete asynchronously, and must ensure any live
    // inputs used by the worker are still valid before successfully completing its future.
    record Operation(String name, String target, Function<ZoneDto, ByteString> observe,
                     Function<ZoneDto, CompletableFuture<ByteString>> propose, Consumer<Proposal> dispatch,
                     Predicate<NativeMutationRefresh.Scope> eligible) {
        Operation {
            if (name == null || name.isBlank() || target == null || target.isBlank())
                throw new IllegalArgumentException("Explicit operation and target required");
            Objects.requireNonNull(observe);
            Objects.requireNonNull(propose);
            Objects.requireNonNull(dispatch);
            Objects.requireNonNull(eligible);
        }

        @Override public String toString() { return "Native mutation operation"; }
    }

    record Proposal(UUID id, UUID sessionId, NativeMutationRefresh.Scope scope, String operation,
                    String target, ByteString expected, ByteString proposed, long expiresAtEpochMillis) {
        @Override public String toString() { return "Native mutation proposal"; }
    }

    // This value may only be supplied by a trusted host's independent human approval path.
    record Approval(Proposal proposal, boolean approved) {
        @Override public String toString() { return "Native mutation approval"; }
    }

    enum Outcome { UNSENT, VERIFIED, UNCERTAIN }

    enum Reason {
        DENIED, REJECTED_APPROVAL, CANCELLED, EXPIRED, STALE, NO_CHANGE, REFRESH_FAILED,
        PROPOSAL_TIMEOUT, DISPATCH_FAILED, VERIFICATION_TIMEOUT, VERIFICATION_MISMATCH, CLOSED, VERIFIED
    }

    record Result(Outcome outcome, Reason reason, Proposal proposal, boolean activityCursorReset) {}
    record Preparation(CompletableFuture<Proposal> proposal, CompletableFuture<Result> completion) {}

    interface Source {
        NativeMutationRefresh.Scope scope(GUID mapId);
        CompletableFuture<NativeMutationRefresh.Snapshot> refresh(GUID mapId, int timeoutMillis);
        void cancel(CompletableFuture<NativeMutationRefresh.Snapshot> request);
        default boolean resetCursor(CompletableFuture<NativeMutationRefresh.Snapshot> request) { return false; }
    }

    private enum Phase { BASELINE, AWAITING_APPROVAL, RECHECK, VERIFYING }

    private static final class Pending {
        final GUID mapId;
        final Operation operation;
        NativeMutationRefresh.Scope scope;
        final CompletableFuture<Proposal> preparation = new CompletableFuture<>();
        final CompletableFuture<Result> completion = new CompletableFuture<>();
        Phase phase = Phase.BASELINE;
        Proposal proposal;
        CompletableFuture<NativeMutationRefresh.Snapshot> refresh;
        CompletableFuture<ByteString> planning;
        Timer timer;
        long deadline;
        boolean activityCursorReset;

        Pending(GUID mapId, Operation operation) {
            this.mapId = mapId;
            this.operation = operation;
        }
    }

    static NativeMutation forClient(MapToolClient client) {
        requireEdt();
        Objects.requireNonNull(client);
        if (production == null) production = new Production(client, new NativeMutation(client));
        if (production.client() != client) throw new IllegalStateException("Native mutation session already bound");
        return production.coordinator();
    }

    private NativeMutation(MapToolClient client) {
        this(new Source() {
            public NativeMutationRefresh.Scope scope(GUID mapId) {
                return NativeMutationRefresh.scope(client, mapId);
            }

            public CompletableFuture<NativeMutationRefresh.Snapshot> refresh(GUID mapId, int timeoutMillis) {
                return NativeMutationRefresh.request(client, mapId, timeoutMillis);
            }

            public void cancel(CompletableFuture<NativeMutationRefresh.Snapshot> request) {
                NativeMutationRefresh.cancel(request);
            }
            public boolean resetCursor(CompletableFuture<NativeMutationRefresh.Snapshot> request) {
                return NativeEvents.mutationRefreshResetCursor(request);
            }
        }, Duration.ofMinutes(2), Duration.ofSeconds(5), Duration.ofSeconds(10), Duration.ofMillis(200));
    }

    // Package-private synthetic source/clock windows for isolated tests, never registered as IPC.
    NativeMutation(Source source, Duration approvalWindow, Duration readTimeout,
                   Duration verificationWindow, Duration retryInterval) {
        this(source, approvalWindow, readTimeout, verificationWindow, retryInterval, Duration.ofSeconds(6));
    }

    NativeMutation(Source source, Duration approvalWindow, Duration readTimeout,
                   Duration verificationWindow, Duration retryInterval, Duration planningTimeout) {
        this.source = Objects.requireNonNull(source);
        approvalMillis = milliseconds(approvalWindow);
        readMillis = milliseconds(readTimeout);
        planningMillis = milliseconds(planningTimeout);
        verificationMillis = milliseconds(verificationWindow);
        retryMillis = milliseconds(retryInterval);
    }

    private static int milliseconds(Duration duration) {
        int value = Math.toIntExact(duration.toMillis());
        if (value <= 0) throw new IllegalArgumentException("Positive timeout required");
        return value;
    }

    private static void requireEdt() {
        if (!EventQueue.isDispatchThread()) throw new IllegalStateException("Mutation requires EDT");
    }

    private static long deadline(int milliseconds) {
        return System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(milliseconds);
    }

    private static int remaining(Pending item) {
        return remaining(item.deadline);
    }

    private static int remaining(long deadline) {
        long nanoseconds = deadline - System.nanoTime();
        if (nanoseconds <= 0) return 0;
        return (int) Math.max(1, TimeUnit.NANOSECONDS.toMillis(nanoseconds));
    }

    CompletableFuture<Proposal> prepare(GUID mapId, Operation operation) {
        return prepareWithOutcome(mapId, operation).proposal();
    }

    Preparation prepareWithOutcome(GUID mapId, Operation operation) {
        requireEdt();
        if (closed || frozen || pending != null)
            return new Preparation(CompletableFuture.failedFuture(new IllegalStateException("Mutation unavailable")),
                    CompletableFuture.completedFuture(new Result(Outcome.UNSENT,
                            closed || frozen ? Reason.CLOSED : Reason.REJECTED_APPROVAL, null, false)));
        Objects.requireNonNull(mapId);
        Objects.requireNonNull(operation);
        Pending item = new Pending(mapId, operation);
        pending = item;
        try {
            item.scope = captureScope(item);
        } catch (RuntimeException | LinkageError error) {
            finish(item, Outcome.UNSENT, Reason.STALE);
        }
        if (active(item, Phase.BASELINE)) read(item, readMillis);
        return new Preparation(item.preparation.copy(), item.completion.copy());
    }

    UUID sessionId() { return sessionId; }

    boolean activityCursorReset(Proposal proposal) {
        requireEdt();
        return pending != null && proposal.equals(pending.proposal) && pending.activityCursorReset;
    }

    CompletableFuture<Result> approve(Approval approval) {
        requireEdt();
        Pending item = pending;
        if (item == null || item.phase != Phase.AWAITING_APPROVAL || approval == null
                || !item.proposal.equals(approval.proposal())) {
            return CompletableFuture.completedFuture(new Result(Outcome.UNSENT, Reason.REJECTED_APPROVAL,
                    null, false));
        }
        if (remaining(item) == 0) {
            finish(item, Outcome.UNSENT, Reason.EXPIRED);
        } else if (!approval.approved()) {
            finish(item, Outcome.UNSENT, Reason.DENIED);
        } else {
            item.phase = Phase.RECHECK; // consume the approval before beginning any new work
            stopTimer(item);
            read(item, Math.min(readMillis, remaining(item)));
        }
        return item.completion.copy();
    }

    void cancel() {
        requireEdt();
        // Once dispatch may have occurred, keep verifying independently of the caller lifetime.
        if (pending != null && pending.phase != Phase.VERIFYING)
            finish(pending, Outcome.UNSENT, Reason.CANCELLED);
    }

    void close() {
        requireEdt();
        closed = true;
        if (pending != null) {
            boolean sent = pending.phase == Phase.VERIFYING;
            finish(pending, sent ? Outcome.UNCERTAIN : Outcome.UNSENT, Reason.CLOSED);
        }
    }

    boolean frozen() {
        requireEdt();
        return frozen;
    }

    Result lastResult() {
        requireEdt();
        return lastResult;
    }

    private NativeMutationRefresh.Scope captureScope(Pending item) {
        var scope = Objects.requireNonNull(source.scope(item.mapId));
        if (scope.campaignGeneration() <= 0 || scope.campaignId() == null || scope.campaignId().isBlank()
                || scope.playerName() == null || scope.playerName().isBlank() || scope.serverPolicy() == null
                || !item.mapId.toString().equals(scope.mapId()) || !item.operation.eligible().test(scope)) {
            throw new IllegalStateException("Mutation scope unavailable");
        }
        return scope;
    }

    private boolean sameScope(Pending item) {
        return item.scope.equals(captureScope(item));
    }

    private boolean active(Pending item, Phase phase) {
        return pending == item && item.phase == phase;
    }

    private void read(Pending item, int timeoutMillis) {
        if (pending != item) return;
        if (timeoutMillis <= 0) {
            finish(item, item.phase == Phase.VERIFYING ? Outcome.UNCERTAIN : Outcome.UNSENT,
                    item.phase == Phase.VERIFYING ? Reason.VERIFICATION_TIMEOUT : Reason.EXPIRED);
            return;
        }
        try {
            var request = Objects.requireNonNull(source.refresh(item.mapId, timeoutMillis));
            if (pending != item) {
                cancelRead(request);
                return;
            }
            item.refresh = request;
            request.whenComplete((snapshot, failure) -> {
                Runnable completion = () -> refreshed(item, request, snapshot, failure);
                if (EventQueue.isDispatchThread()) completion.run();
                else EventQueue.invokeLater(completion);
            });
        } catch (RuntimeException | LinkageError failure) {
            finish(item, item.phase == Phase.VERIFYING ? Outcome.UNCERTAIN : Outcome.UNSENT,
                    Reason.REFRESH_FAILED);
        }
    }

    private void refreshed(Pending item, CompletableFuture<NativeMutationRefresh.Snapshot> request,
                           NativeMutationRefresh.Snapshot snapshot, Throwable failure) {
        if (pending != item || item.refresh != request) return; // late completion from cancelled work
        item.refresh = null;
        if (failure != null || snapshot == null) {
            if (failure instanceof NativeMutationRefresh.Rejected rejected)
                item.activityCursorReset |= rejected.activityCursorReset();
            finish(item, item.phase == Phase.VERIFYING ? Outcome.UNCERTAIN : Outcome.UNSENT,
                    Reason.REFRESH_FAILED);
            return;
        }
        item.activityCursorReset |= snapshot.activityCursorReset();
        try {
            if (!sameScope(item) || !item.mapId.toString().equals(snapshot.zone().getId())) {
                finish(item, item.phase == Phase.VERIFYING ? Outcome.UNCERTAIN : Outcome.UNSENT, Reason.STALE);
                return;
            }
            if (pending != item) return;
            switch (item.phase) {
                case BASELINE, RECHECK -> plan(item, snapshot.zone());
                case VERIFYING -> verify(item, snapshot.zone());
                default -> throw new IllegalStateException("Unexpected refresh phase");
            }
        } catch (RuntimeException | LinkageError failureDuringValidation) {
            finish(item, item.phase == Phase.VERIFYING ? Outcome.UNCERTAIN : Outcome.UNSENT, Reason.STALE);
        }
    }

    private void plan(Pending item, ZoneDto zone) {
        Phase phase = item.phase;
        if (phase == Phase.RECHECK && remaining(item) == 0) {
            finish(item, Outcome.UNSENT, Reason.EXPIRED);
            return;
        }
        ByteString expected = Objects.requireNonNull(item.operation.observe().apply(zone));
        if (!active(item, phase)) return;
        if (expected.isEmpty() || (phase == Phase.RECHECK && !item.proposal.expected().equals(expected))) {
            finish(item, Outcome.UNSENT, Reason.STALE);
            return;
        }
        long planningDeadline = deadline(planningMillis);
        int planWindow = phase == Phase.RECHECK ? Math.min(planningMillis, remaining(item)) : planningMillis;
        if (planWindow == 0) {
            finish(item, Outcome.UNSENT, Reason.EXPIRED);
            return;
        }
        Reason timeoutReason = phase == Phase.RECHECK && item.deadline <= planningDeadline
                ? Reason.EXPIRED : Reason.PROPOSAL_TIMEOUT;
        schedule(item, planWindow, () -> finish(item, Outcome.UNSENT, timeoutReason));
        var request = Objects.requireNonNull(item.operation.propose().apply(zone));
        if (!active(item, phase)) {
            cancelPlan(request);
            return;
        }
        item.planning = request;
        request.whenComplete((proposed, failure) -> {
            Runnable completion = () -> planned(item, phase, request, planningDeadline, expected, proposed, failure);
            if (EventQueue.isDispatchThread()) completion.run();
            else EventQueue.invokeLater(completion);
        });
    }

    private void planned(Pending item, Phase phase, CompletableFuture<ByteString> request,
                         long planningDeadline, ByteString expected, ByteString proposed, Throwable failure) {
        if (!active(item, phase) || item.planning != request) return;
        item.planning = null;
        stopTimer(item);
        try {
            if (phase == Phase.RECHECK && remaining(item) == 0) {
                finish(item, Outcome.UNSENT, Reason.EXPIRED);
            } else if (remaining(planningDeadline) == 0) {
                finish(item, Outcome.UNSENT, Reason.PROPOSAL_TIMEOUT);
            } else if (failure != null || proposed == null || proposed.isEmpty() || !sameScope(item)) {
                finish(item, Outcome.UNSENT, Reason.STALE);
            } else if (active(item, phase)) {
                if (phase == Phase.RECHECK && remaining(item) == 0) finish(item, Outcome.UNSENT, Reason.EXPIRED);
                else if (remaining(planningDeadline) == 0) finish(item, Outcome.UNSENT, Reason.PROPOSAL_TIMEOUT);
                else if (phase == Phase.BASELINE) propose(item, expected, proposed);
                else if (!item.proposal.proposed().equals(proposed)) finish(item, Outcome.UNSENT, Reason.STALE);
                else dispatch(item);
            }
        } catch (RuntimeException | LinkageError failureDuringValidation) {
            finish(item, item.phase == Phase.VERIFYING ? Outcome.UNCERTAIN : Outcome.UNSENT, Reason.STALE);
        }
    }

    private void propose(Pending item, ByteString expected, ByteString proposed) {
        if (expected.equals(proposed)) {
            finish(item, Outcome.UNSENT, Reason.NO_CHANGE);
            return;
        }
        item.deadline = deadline(approvalMillis);
        item.proposal = new Proposal(UUID.randomUUID(), sessionId, item.scope, item.operation.name(),
                item.operation.target(), expected, proposed, System.currentTimeMillis() + approvalMillis);
        item.phase = Phase.AWAITING_APPROVAL;
        schedule(item, approvalMillis, () -> finish(item, Outcome.UNSENT, Reason.EXPIRED));
        item.preparation.complete(item.proposal);
    }

    private void dispatch(Pending item) {
        var proposal = item.proposal;
        if (remaining(item) == 0) {
            finish(item, Outcome.UNSENT, Reason.EXPIRED);
            return;
        }

        // Mark possible transmission before invoking any dispatch code, even if that code throws.
        item.phase = Phase.VERIFYING;
        item.deadline = deadline(verificationMillis);
        try {
            item.operation.dispatch().accept(proposal);
        } catch (RuntimeException | LinkageError failure) {
            finish(item, Outcome.UNCERTAIN, Reason.DISPATCH_FAILED);
            return;
        }
        if (pending == item) read(item, Math.min(readMillis, remaining(item)));
    }

    private void verify(Pending item, ZoneDto zone) {
        if (remaining(item) == 0) {
            finish(item, Outcome.UNCERTAIN, Reason.VERIFICATION_TIMEOUT);
            return;
        }
        ByteString observed = Objects.requireNonNull(item.operation.observe().apply(zone));
        if (!active(item, Phase.VERIFYING)) return;
        if (remaining(item) == 0) {
            finish(item, Outcome.UNCERTAIN, Reason.VERIFICATION_TIMEOUT);
        } else if (item.proposal.proposed().equals(observed)) {
            finish(item, Outcome.VERIFIED, Reason.VERIFIED);
        } else if (!item.proposal.expected().equals(observed)) {
            finish(item, Outcome.UNCERTAIN, Reason.VERIFICATION_MISMATCH);
        } else {
            // An older host may snapshot before its queued write is applied. Only repeat reads.
            schedule(item, Math.min(retryMillis, remaining(item)),
                    () -> read(item, Math.min(readMillis, remaining(item))));
        }
    }

    private void schedule(Pending item, int delay, Runnable action) {
        stopTimer(item);
        item.timer = new Timer(Math.max(1, delay), event -> {
            if (pending == item && item.timer == event.getSource()) {
                item.timer = null;
                action.run();
            }
        });
        item.timer.setRepeats(false);
        item.timer.start();
    }

    private static void stopTimer(Pending item) {
        if (item.timer != null) {
            item.timer.stop();
            item.timer = null;
        }
    }

    private void cancelRead(CompletableFuture<NativeMutationRefresh.Snapshot> refresh) {
        // A native read may still be outstanding; the source retains its uncorrelated gate.
        try {
            source.cancel(refresh);
        } catch (RuntimeException | LinkageError ignored) {
            // Read cleanup failure cannot change whether this operation was dispatched.
        }
    }

    private static void cancelPlan(CompletableFuture<ByteString> planning) {
        try {
            planning.cancel(false);
        } catch (RuntimeException | LinkageError ignored) {
            // Retirement is independent of worker cleanup. Late results cannot dispatch.
        }
    }

    private void finish(Pending item, Outcome outcome, Reason reason) {
        if (pending != item) return;
        pending = null;
        if (outcome == Outcome.UNCERTAIN) frozen = true;
        stopTimer(item);
        var refresh = item.refresh;
        item.refresh = null;
        var planning = item.planning;
        item.planning = null;
        if (refresh != null) item.activityCursorReset |= source.resetCursor(refresh);
        Result result = new Result(outcome, reason, item.proposal, item.activityCursorReset);
        lastResult = result;
        if (refresh != null) cancelRead(refresh);
        if (planning != null) cancelPlan(planning);
        item.preparation.completeExceptionally(new IllegalStateException("Mutation " + reason));
        item.completion.complete(result);
    }
}
