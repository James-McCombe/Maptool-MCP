// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import com.google.protobuf.ByteString;
import java.awt.EventQueue;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.server.proto.ServerPolicyDto;
import net.rptools.maptool.server.proto.ZoneDto;

/** Offline mutation safeguards exercised with inert synthetic values and scripted callbacks. */
public final class NativeMutationTests {
    public static void main(String[] args) {
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(65_000); }
            catch (InterruptedException ignored) { return; }
            Runtime.getRuntime().halt(2);
        });
        int exit = 1;
        try {
            unknownAdapterOperationsDenied();
            coordinatorTests();
            NativeMutationRefreshTests.run();
            System.out.println("PASS offline native mutation authorization, verification and refresh safeguards");
            exit = 0;
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
        } finally {
            System.exit(exit);
        }
    }

    private static void unknownAdapterOperationsDenied() {
        for (String operation : new String[]{"move_token", "advance_initiative", "approve_mutation", "execute_mutation"}) {
            try {
                // The null client ensures no attempted client or transport access can go unnoticed.
                NativeAdapter.execute(null, operation, new JsonObject());
                throw new AssertionError("Untrusted operation accepted: " + operation);
            } catch (IllegalArgumentException expected) {
                check("Unknown operation".equals(expected.getMessage()), "untrusted operation denied by dispatch");
            }
        }
    }

    private static void coordinatorTests() throws Exception {
        successfulDelayedVerification();
        guardChangesDuringBaseline();
        changedScope();
        revertedPolicyStillInvalidatesApproval();
        approvalReplayAndDenied();
        expiredApproval();
        noChange();
        cancellationBeforeAndAfterDispatch();
        reentrantCancellationDuringValidation();
        asynchronousPlanning();
        asynchronousPlanningRejections();
        asynchronousPlanningRetirement();
        ambiguousVerificationFreezesWrites();
        staleAfterDispatch();
        linkageErrorAfterDispatch();
        failedVerificationRead();
        dispatchThrows();
        closeAfterDispatch();
        unchangedBaselineIsBounded();
    }

    private static final ByteString BASELINE = ByteString.copyFromUtf8("before");
    private static final ByteString PROPOSED = ByteString.copyFromUtf8("after");

    private static <T> T onModel(Callable<T> work) throws Exception {
        var task = new FutureTask<>(work);
        EventQueue.invokeAndWait(task);
        return task.get();
    }

    private static <T> T result(CompletableFuture<T> future) throws Exception {
        return future.get(5, TimeUnit.SECONDS);
    }

    private static void rejected(CompletableFuture<?> future) throws Exception {
        try {
            result(future);
            throw new AssertionError("Expected rejected request");
        } catch (java.util.concurrent.ExecutionException expected) {
            check(expected.getCause() != null, "rejection cause");
        }
    }

    private static void successfulDelayedVerification() throws Exception {
        var fixture = new Fixture();
        var pending = fixture.prepare();
        var initial = fixture.read();
        check(!pending.isDone(), "proposal waits for baseline");
        rejected(fixture.prepare());
        fixture.complete(initial, BASELINE, true);
        var proposal = result(pending);
        check(proposal.expected().equals(BASELINE) && proposal.proposed().equals(PROPOSED),
                "proposal binds detached exact state");
        check(fixture.writes.get() == 0, "preparation sends nothing");
        var approved = fixture.approve(proposal, true);
        var preflight = fixture.read();
        check(fixture.writes.get() == 0, "approval requires fresh read");
        fixture.complete(preflight, BASELINE, false);
        var verify = fixture.read();
        check(fixture.writes.get() == 1, "one synthetic dispatch after preflight");
        fixture.complete(verify, BASELINE, false);
        var settled = fixture.read();
        check(!approved.isDone(), "unchanged response does not disprove delayed delivery");
        fixture.complete(settled, PROPOSED, false);
        check(!fixture.complete(settled, PROPOSED, false), "duplicate callback cannot do work twice");
        var verified = result(approved);
        check(verified.outcome() == NativeMutation.Outcome.VERIFIED && verified.activityCursorReset(),
                "authoritative verification retains refresh cursor reset");
        check(fixture.writes.get() == 1 && !fixture.frozen(), "verification permits next operation");
        fixture.close();
    }

    private static void guardChangesDuringBaseline() throws Exception {
        var fixture = new Fixture();
        var pending = fixture.prepare();
        var initial = fixture.read();
        fixture.changePolicy();
        fixture.complete(initial, BASELINE, false);
        rejected(pending);
        check(fixture.last().reason() == NativeMutation.Reason.STALE && fixture.writes.get() == 0,
                "guard changed during initial refresh prevents a proposal");
        fixture.invalidateScope();
        rejected(fixture.prepare());
        check(fixture.reads.isEmpty(), "unknown guard rejects even starting a baseline");
        fixture.close();
    }

    private static void changedScope() throws Exception {
        var fixture = new Fixture();
        var proposal = fixture.proposal();
        var approval = fixture.approve(proposal, true);
        var preflight = fixture.read();
        fixture.invalidateScope();
        fixture.complete(preflight, BASELINE, false);
        check(result(approval).outcome() == NativeMutation.Outcome.UNSENT, "invalid scope before sending");
        check(fixture.writes.get() == 0, "permission loss cannot dispatch");
        fixture.close();

        fixture = new Fixture();
        proposal = fixture.proposal();
        approval = fixture.approve(proposal, true);
        preflight = fixture.read();
        fixture.changePolicy();
        fixture.complete(preflight, BASELINE, false);
        check(result(approval).outcome() == NativeMutation.Outcome.UNSENT && fixture.writes.get() == 0,
                "known policy changed during approval blocks send");
        fixture.close();

        fixture = new Fixture();
        proposal = fixture.proposal();
        approval = fixture.approve(proposal, true);
        fixture.complete(fixture.read(), ByteString.copyFromUtf8("changed"), false);
        check(result(approval).outcome() == NativeMutation.Outcome.UNSENT, "changed expected state blocks send");
        fixture.close();
    }

    private static void approvalReplayAndDenied() throws Exception {
        var fixture = new Fixture();
        var other = new Fixture();
        var proposal = fixture.proposal();
        var foreign = other.proposal();
        check(result(fixture.approve(foreign, true)).reason() == NativeMutation.Reason.REJECTED_APPROVAL,
                "foreign approval rejected");
        var changed = new NativeMutation.Proposal(proposal.id(), proposal.sessionId(), proposal.scope(),
                proposal.operation(), proposal.target(), proposal.expected(), BASELINE, proposal.expiresAtEpochMillis());
        check(result(fixture.approve(changed, true)).reason() == NativeMutation.Reason.REJECTED_APPROVAL,
                "approval containing altered proposed state rejected");
        check(fixture.writes.get() == 0, "approval cannot cross sessions or proposals");
        check(result(fixture.approve(proposal, false)).outcome() == NativeMutation.Outcome.UNSENT,
                "explicit denial settles without dispatch");
        check(result(fixture.approve(proposal, true)).reason() == NativeMutation.Reason.REJECTED_APPROVAL,
                "replayed approval rejected");
        check(fixture.writes.get() == 0, "consumed approval cannot be replayed");
        fixture.close();
        other.close();
    }

    private static void revertedPolicyStillInvalidatesApproval() throws Exception {
        var fixture = new Fixture();
        var proposal = fixture.proposal();
        fixture.changePolicy();
        fixture.restorePolicy();
        var approval = fixture.approve(proposal, true);
        fixture.complete(fixture.read(), BASELINE, false);
        var settled = result(approval);
        check(settled.outcome() == NativeMutation.Outcome.UNSENT
                        && settled.reason() == NativeMutation.Reason.STALE && fixture.writes.get() == 0,
                "policy changed and reverted during approval still invalidates the proposal via policy epoch");
        fixture.close();
    }

    private static void expiredApproval() throws Exception {
        var fixture = new Fixture(Duration.ofMillis(250));
        var proposal = fixture.proposal();
        Thread.sleep(400);
        // Implementations may retire the proposal before receiving the tardy approval.
        try {
            check(result(fixture.approve(proposal, true)).outcome() == NativeMutation.Outcome.UNSENT,
                    "expired approval is unsent");
        } catch (java.util.concurrent.ExecutionException expected) {
            check(expected.getCause() != null, "expired proposal rejected");
        }
        check(fixture.writes.get() == 0 && fixture.reads.isEmpty(), "expired approval cannot start preflight");
        fixture.close();
    }

    private static void noChange() throws Exception {
        var fixture = new Fixture();
        var preparation = fixture.prepare();
        fixture.complete(fixture.read(), PROPOSED, false);
        rejected(preparation);
        check(fixture.last().outcome() == NativeMutation.Outcome.UNSENT
                && fixture.last().reason() == NativeMutation.Reason.NO_CHANGE && fixture.writes.get() == 0,
                "already satisfied request does not produce an approval or dispatch");
        fixture.close();
    }

    private static void cancellationBeforeAndAfterDispatch() throws Exception {
        var fixture = new Fixture();
        var proposal = fixture.proposal();
        var approval = fixture.approve(proposal, true);
        var preflight = fixture.read();
        fixture.cancel();
        fixture.complete(preflight, BASELINE, false);
        check(result(approval).outcome() == NativeMutation.Outcome.UNSENT && fixture.writes.get() == 0,
                "pre-send cancellation rejects late callback");
        fixture.close();

        fixture = new Fixture();
        proposal = fixture.proposal();
        approval = fixture.approve(proposal, true);
        fixture.complete(fixture.read(), BASELINE, false);
        var verification = fixture.read();
        check(approval.cancel(false), "caller cancels its own pending result");
        fixture.cancel();
        rejected(fixture.prepare());
        fixture.complete(verification, PROPOSED, false);
        check(fixture.last().outcome() == NativeMutation.Outcome.VERIFIED && !fixture.frozen(),
                "post-send cancellation preserves authoritative outcome");
        check(fixture.writes.get() == 1, "post-send cancellation never resends");
        fixture.close();
    }

    private static void reentrantCancellationDuringValidation() throws Exception {
        for (boolean close : new boolean[]{false, true}) {
            for (boolean duringObserve : new boolean[]{false, true}) {
                var fixture = new Fixture();
                var proposal = fixture.proposal();
                var approval = fixture.approve(proposal, true);
                var preflight = fixture.read();
                onModel(() -> {
                    Runnable hook = close ? fixture.coordinator::close : fixture.coordinator::cancel;
                    if (duringObserve) fixture.observeHook = hook;
                    else fixture.proposeHook = hook;
                    return null;
                });
                fixture.complete(preflight, BASELINE, false);
                var settled = result(approval);
                check(settled.outcome() == NativeMutation.Outcome.UNSENT
                                && settled.reason() == (close ? NativeMutation.Reason.CLOSED : NativeMutation.Reason.CANCELLED),
                        "reentrant cancellation during preflight must settle the unsent operation");
                check(fixture.writes.get() == 0 && fixture.reads.isEmpty() && !fixture.frozen(),
                        "retired validation cannot continue to dispatch or start verification");
                fixture.close();
            }
        }
    }

    private static void asynchronousPlanning() throws Exception {
        var fixture = new Fixture();
        fixture.deferPlans();
        var preparation = fixture.prepare();
        fixture.complete(fixture.read(), BASELINE, true);
        var firstPlan = fixture.plan();
        check(!preparation.isDone() && fixture.writes.get() == 0,
                "unfinished baseline planning leaves model thread responsive and sends nothing");
        rejected(fixture.prepare());
        check(firstPlan.complete(PROPOSED), "complete initial planning from outside EDT");
        var proposal = result(preparation);
        check(proposal.expected().equals(BASELINE) && proposal.proposed().equals(PROPOSED),
                "baseline binds planned state");

        var approval = fixture.approve(proposal, true);
        fixture.complete(fixture.read(), BASELINE, false);
        var secondPlan = fixture.plan();
        check(!approval.isDone() && fixture.writes.get() == 0 && fixture.reads.isEmpty(),
                "approved operation waits for replanning without blocking EDT");
        check(result(fixture.approve(proposal, true)).reason() == NativeMutation.Reason.REJECTED_APPROVAL,
                "in-flight approval cannot be replayed");
        check(secondPlan.complete(PROPOSED), "complete replanning from outside EDT");
        fixture.complete(fixture.read(), PROPOSED, false);
        var outcome = result(approval);
        check(outcome.outcome() == NativeMutation.Outcome.VERIFIED && outcome.activityCursorReset()
                        && fixture.writes.get() == 1 && !fixture.frozen(),
                "matching replanning dispatches exactly once and retains authoritative proof");
        fixture.close();
    }

    private static void asynchronousPlanningRejections() throws Exception {
        for (boolean rechecking : new boolean[]{false, true}) {
            for (String rejection : new String[]{"stale", "failed", "empty"}) {
                var fixture = new Fixture();
                CompletableFuture<?> waiting;
                if (rechecking) {
                    var proposal = fixture.proposal();
                    fixture.deferPlans();
                    waiting = fixture.approve(proposal, true);
                } else {
                    fixture.deferPlans();
                    waiting = fixture.prepare();
                }
                fixture.complete(fixture.read(), BASELINE, false);
                var plan = fixture.plan();
                switch (rejection) {
                    case "stale" -> {
                        fixture.changePolicy();
                        fixture.restorePolicy();
                        plan.complete(PROPOSED);
                    }
                    case "failed" -> plan.completeExceptionally(new IllegalArgumentException("synthetic planner failure"));
                    default -> plan.complete(ByteString.EMPTY);
                }
                if (rechecking) result(waiting);
                else rejected(waiting);
                check(fixture.last().reason() == NativeMutation.Reason.STALE
                                && fixture.last().outcome() == NativeMutation.Outcome.UNSENT
                                && fixture.writes.get() == 0 && !fixture.frozen(),
                        rejection + " plan cannot prepare or dispatch");
                fixture.close();
            }
        }
        var fixture = new Fixture();
        var proposal = fixture.proposal();
        fixture.deferPlans();
        var approval = fixture.approve(proposal, true);
        fixture.complete(fixture.read(), BASELINE, false);
        fixture.plan().complete(ByteString.copyFromUtf8("different plan"));
        check(result(approval).reason() == NativeMutation.Reason.STALE && fixture.writes.get() == 0,
                "recomputed proposal must exactly match approved bytes");
        fixture.close();
    }

    private static void asynchronousPlanningRetirement() throws Exception {
        for (boolean rechecking : new boolean[]{false, true}) {
            for (boolean close : new boolean[]{false, true}) {
                var fixture = new Fixture();
                CompletableFuture<?> waiting;
                if (rechecking) {
                    var proposal = fixture.proposal();
                    fixture.deferPlans();
                    waiting = fixture.approve(proposal, true);
                } else {
                    fixture.deferPlans();
                    waiting = fixture.prepare();
                }
                fixture.complete(fixture.read(), BASELINE, false);
                var plan = fixture.plan();
                if (close) fixture.close();
                else fixture.cancel();
                check(plan.cancellations.get() == 1, "pending planner cancellation requested on EDT");
                check(plan.complete(PROPOSED), "planner may race cancellation and return successfully");
                if (rechecking) result(waiting);
                else rejected(waiting);
                check(fixture.last().reason() == (close ? NativeMutation.Reason.CLOSED : NativeMutation.Reason.CANCELLED)
                                && fixture.writes.get() == 0 && fixture.reads.isEmpty() && !fixture.frozen(),
                        "late plan completion cannot retire or dispatch a subsequent operation");
                if (!close) {
                    var next = fixture.prepare();
                    fixture.complete(fixture.read(), BASELINE, false);
                    fixture.plan().complete(PROPOSED);
                    check(result(next).proposed().equals(PROPOSED), "retired planner does not prevent new work");
                }
                fixture.close();
            }
        }

        var expiring = new Fixture(Duration.ofMillis(1000), Duration.ofSeconds(3));
        var proposal = expiring.proposal();
        expiring.deferPlans();
        var approval = expiring.approve(proposal, true);
        expiring.complete(expiring.read(), BASELINE, false);
        var plan = expiring.plan();
        check(result(approval).reason() == NativeMutation.Reason.EXPIRED && plan.cancellations.get() == 1,
                "approval expires even while planner is pending");
        check(plan.complete(PROPOSED), "expired planner may still return successfully");
        check(expiring.last().reason() == NativeMutation.Reason.EXPIRED && expiring.writes.get() == 0,
                "expired planner cannot dispatch");
        expiring.close();

        for (boolean rechecking : new boolean[]{false, true}) {
            var fixture = new Fixture(Duration.ofSeconds(5), Duration.ofMillis(250));
            CompletableFuture<?> waiting;
            if (rechecking) {
                var initial = fixture.proposal();
                fixture.deferPlans();
                waiting = fixture.approve(initial, true);
            } else {
                fixture.deferPlans();
                waiting = fixture.prepare();
            }
            fixture.complete(fixture.read(), BASELINE, false);
            var timedOut = fixture.plan();
            if (rechecking) result(waiting);
            else rejected(waiting);
            check(fixture.last().reason() == NativeMutation.Reason.PROPOSAL_TIMEOUT
                            && timedOut.cancellations.get() == 1 && fixture.writes.get() == 0,
                    "unfinished planner must be bounded independently of approval window");
            check(timedOut.complete(PROPOSED), "timed-out plan may still succeed late");
            check(fixture.last().reason() == NativeMutation.Reason.PROPOSAL_TIMEOUT && fixture.reads.isEmpty(),
                    "timed-out planner remains retired");
            fixture.close();
        }

        var fixture = new Fixture();
        proposal = fixture.proposal();
        fixture.deferPlans();
        approval = fixture.approve(proposal, true);
        onModel(() -> {
            fixture.proposeHook = fixture.coordinator::cancel;
            return null;
        });
        fixture.complete(fixture.read(), BASELINE, false);
        plan = fixture.plan();
        check(result(approval).reason() == NativeMutation.Reason.CANCELLED && plan.cancellations.get() == 1,
                "planner returned after reentrant cancellation is also cancelled");
        check(plan.complete(PROPOSED), "reentrantly retired plan can complete");
        check(fixture.last().reason() == NativeMutation.Reason.CANCELLED && fixture.writes.get() == 0,
                "late result after reentrant cancellation never sends");
        fixture.close();

        var racing = new Fixture();
        var authorized = racing.proposal();
        racing.deferPlans();
        var cancelled = racing.approve(authorized, true);
        racing.complete(racing.read(), BASELINE, false);
        var queued = racing.plan();
        var next = onModel(() -> {
            // A worker finishes while the EDT is processing cancellation. Its completion is
            // queued, but the old operation is retired and a second one begins before it runs.
            CompletableFuture.runAsync(() -> queued.complete(PROPOSED)).join();
            racing.coordinator.cancel();
            return racing.coordinator.prepare(racing.mapId, racing.operation);
        });
        check(result(cancelled).reason() == NativeMutation.Reason.CANCELLED && queued.cancellations.get() == 1,
                "cancellation retires even a completed planner with a queued EDT callback");
        racing.complete(racing.read(), BASELINE, false);
        racing.plan().complete(PROPOSED);
        check(result(next).proposed().equals(PROPOSED) && racing.writes.get() == 0,
                "queued old completion cannot affect the next operation");
        racing.close();
    }

    private static void ambiguousVerificationFreezesWrites() throws Exception {
        var fixture = new Fixture();
        var proposal = fixture.proposal();
        var approval = fixture.approve(proposal, true);
        fixture.complete(fixture.read(), BASELINE, false);
        fixture.complete(fixture.read(), ByteString.copyFromUtf8("third-party change"), false);
        check(result(approval).outcome() == NativeMutation.Outcome.UNCERTAIN && fixture.frozen(),
                "unexpected result freezes further writes");
        rejected(fixture.prepare());
        check(fixture.writes.get() == 1, "uncertain operation is never retried");
        fixture.close();
    }

    private static void staleAfterDispatch() throws Exception {
        var fixture = new Fixture();
        var proposal = fixture.proposal();
        var approved = fixture.approve(proposal, true);
        fixture.complete(fixture.read(), BASELINE, false);
        var verify = fixture.read();
        fixture.changePolicy();
        fixture.complete(verify, PROPOSED, false);
        check(result(approved).outcome() == NativeMutation.Outcome.UNCERTAIN && fixture.frozen(),
                "matching proposed data in invalidated scope cannot verify send");
        rejected(fixture.prepare());
        check(fixture.writes.get() == 1, "stale verification cannot lead to repeat dispatch");
        fixture.close();
    }

    private static void linkageErrorAfterDispatch() throws Exception {
        var fixture = new Fixture();
        var proposal = fixture.proposal();
        var approved = fixture.approve(proposal, true);
        fixture.complete(fixture.read(), BASELINE, false);
        var verification = fixture.read();
        onModel(() -> {
            fixture.observeHook = () -> { throw new LinkageError("synthetic validation linkage failure"); };
            return null;
        });
        fixture.complete(verification, PROPOSED, false);
        var settled = result(approved);
        check(settled.outcome() == NativeMutation.Outcome.UNCERTAIN && fixture.frozen(),
                "validation linkage failure after dispatch settles and freezes");
        check(fixture.writes.get() == 1 && fixture.reads.isEmpty(), "linkage failure cannot retry dispatch");
        rejected(fixture.prepare());
        fixture.close();
    }

    private static void failedVerificationRead() throws Exception {
        var fixture = new Fixture();
        var proposal = fixture.proposal();
        var approved = fixture.approve(proposal, true);
        fixture.complete(fixture.read(), BASELINE, false);
        var verify = fixture.read();
        onModel(() -> verify.completeExceptionally(new NativeMutationRefresh.Rejected("synthetic refresh failed", true)));
        var result = result(approved);
        check(result.activityCursorReset(), "failed verification still reports an installed map replacement");
        check(result.outcome() == NativeMutation.Outcome.UNCERTAIN
                && result.reason() == NativeMutation.Reason.REFRESH_FAILED && fixture.frozen(),
                "failed verification read is uncertain");
        fixture.close();
    }

    private static void dispatchThrows() throws Exception {
        var fixture = new Fixture();
        fixture.dispatchFailure = true;
        var proposal = fixture.proposal();
        var approved = fixture.approve(proposal, true);
        fixture.complete(fixture.read(), BASELINE, false);
        var result = result(approved);
        check(result.outcome() == NativeMutation.Outcome.UNCERTAIN
                && result.reason() == NativeMutation.Reason.DISPATCH_FAILED && fixture.frozen(),
                "dispatch failure is uncertain once callback has begun");
        check(fixture.writes.get() == 1 && fixture.reads.isEmpty(), "failed dispatch not retried");
        fixture.close();
    }

    private static void closeAfterDispatch() throws Exception {
        var fixture = new Fixture();
        var proposal = fixture.proposal();
        var approval = fixture.approve(proposal, true);
        fixture.complete(fixture.read(), BASELINE, false);
        var verify = fixture.read();
        fixture.close();
        fixture.complete(verify, PROPOSED, false);
        check(result(approval).outcome() == NativeMutation.Outcome.UNCERTAIN
                && fixture.last().reason() == NativeMutation.Reason.CLOSED && fixture.frozen(),
                "connection closes before proof; late callback cannot replace the frozen outcome");
        check(fixture.writes.get() == 1, "close after dispatch never retries");
        rejected(fixture.prepare());
    }

    private static void unchangedBaselineIsBounded() throws Exception {
        var fixture = new Fixture();
        var proposal = fixture.proposal();
        var approval = fixture.approve(proposal, true);
        fixture.complete(fixture.read(), BASELINE, false);
        int reads = 0;
        while (!approval.isDone()) {
            var read = fixture.reads.poll(1, TimeUnit.SECONDS);
            if (read != null) {
                fixture.complete(read, BASELINE, false);
                check(++reads < 40, "verification retries bounded");
            } else {
                check(approval.isDone(), "verification deadline settles");
            }
        }
        check(reads >= 2 && result(approval).outcome() == NativeMutation.Outcome.UNCERTAIN,
                "repeated old baseline cannot confirm or disprove send");
        check(fixture.frozen() && fixture.writes.get() == 1, "timeout freezes without resending");
        fixture.close();
    }

    private static final class Fixture implements NativeMutation.Source {
        final GUID mapId = new GUID();
        final AtomicInteger writes = new AtomicInteger();
        final LinkedBlockingQueue<CompletableFuture<NativeMutationRefresh.Snapshot>> reads = new LinkedBlockingQueue<>();
        final LinkedBlockingQueue<ScriptedPlan> plans = new LinkedBlockingQueue<>();
        final NativeMutation coordinator;
        final NativeMutation.Operation operation;
        private NativeMutationRefresh.Scope scope;
        private boolean dispatchFailure;
        private boolean deferredPlanning;
        private Runnable observeHook = () -> {};
        private Runnable proposeHook = () -> {};

        Fixture() throws Exception {
            this(Duration.ofSeconds(5));
        }

        Fixture(Duration approvalWindow) throws Exception {
            this(approvalWindow, Duration.ofSeconds(6));
        }

        Fixture(Duration approvalWindow, Duration planningTimeout) throws Exception {
            scope = new NativeMutationRefresh.Scope("synthetic campaign", 1, mapId.toString(),
                    "fixture GM", ServerPolicyDto.getDefaultInstance(), false, false, false, 1L);
            operation = new NativeMutation.Operation("synthetic operation", "synthetic target",
                    zone -> {
                        observeHook.run();
                        return ByteString.copyFromUtf8(zone.getName());
                    }, zone -> {
                        check(EventQueue.isDispatchThread(), "planning starts on EDT");
                        proposeHook.run();
                        if (!deferredPlanning) return CompletableFuture.completedFuture(PROPOSED);
                        var plan = new ScriptedPlan();
                        plans.add(plan);
                        return plan;
                    },
                    ignored -> {
                        check(EventQueue.isDispatchThread(), "dispatch on EDT");
                        writes.incrementAndGet();
                        if (dispatchFailure) throw new IllegalStateException("Synthetic possible dispatch failure");
                    }, ignored -> true);
            coordinator = onModel(() -> new NativeMutation(this, approvalWindow, Duration.ofSeconds(1),
                    Duration.ofMillis(750), Duration.ofMillis(30), planningTimeout));
        }

        @Override public NativeMutationRefresh.Scope scope(GUID requestedMap) {
            check(EventQueue.isDispatchThread() && mapId.equals(requestedMap), "scope is model-thread and map bound");
            if (scope == null) throw new IllegalStateException("Unknown synthetic policy");
            return scope;
        }

        @Override public CompletableFuture<NativeMutationRefresh.Snapshot> refresh(GUID requestedMap, int timeoutMillis) {
            check(EventQueue.isDispatchThread() && mapId.equals(requestedMap), "refresh is model-thread and map bound");
            check(timeoutMillis > 0 && timeoutMillis <= 1000, "refresh is bounded");
            var response = new CompletableFuture<NativeMutationRefresh.Snapshot>();
            reads.add(response);
            return response;
        }

        @Override public void cancel(CompletableFuture<NativeMutationRefresh.Snapshot> request) {
            check(EventQueue.isDispatchThread(), "refresh cancellation is model-thread bound");
            // Simulate a response already racing the cancellation. It can still complete its
            // future, but must not affect the retired coordinator operation.
        }

        CompletableFuture<NativeMutation.Proposal> prepare() throws Exception {
            return onModel(() -> coordinator.prepare(mapId, operation));
        }

        void deferPlans() throws Exception {
            onModel(() -> { deferredPlanning = true; return null; });
        }

        ScriptedPlan plan() throws Exception {
            var request = plans.poll(5, TimeUnit.SECONDS);
            check(request != null, "expected scripted planner");
            return request;
        }

        NativeMutation.Proposal proposal() throws Exception {
            var pending = prepare();
            complete(read(), BASELINE, false);
            return result(pending);
        }

        CompletableFuture<NativeMutation.Result> approve(NativeMutation.Proposal proposal, boolean approved) throws Exception {
            return onModel(() -> coordinator.approve(new NativeMutation.Approval(proposal, approved)));
        }

        CompletableFuture<NativeMutationRefresh.Snapshot> read() throws Exception {
            var response = reads.poll(5, TimeUnit.SECONDS);
            check(response != null, "expected scripted read");
            return response;
        }

        boolean complete(CompletableFuture<NativeMutationRefresh.Snapshot> read, ByteString value, boolean cursorReset)
                throws Exception {
            var snapshot = new NativeMutationRefresh.Snapshot(ZoneDto.newBuilder()
                    .setId(mapId.toString()).setName(value.toStringUtf8()).build(), cursorReset);
            return onModel(() -> read.complete(snapshot));
        }

        void invalidateScope() throws Exception {
            onModel(() -> { scope = null; return null; });
        }

        void changePolicy() throws Exception {
            onModel(() -> {
                scope = new NativeMutationRefresh.Scope("synthetic campaign", 1, mapId.toString(),
                        "fixture GM", ServerPolicyDto.getDefaultInstance(), true, false, false, scope.policyEpoch() + 1);
                return null;
            });
        }

        void restorePolicy() throws Exception {
            onModel(() -> {
                scope = new NativeMutationRefresh.Scope("synthetic campaign", 1, mapId.toString(),
                        "fixture GM", ServerPolicyDto.getDefaultInstance(), false, false, false, scope.policyEpoch() + 1);
                return null;
            });
        }

        void cancel() throws Exception {
            onModel(() -> { coordinator.cancel(); return null; });
        }

        void close() throws Exception {
            onModel(() -> { coordinator.close(); return null; });
        }

        boolean frozen() throws Exception {
            return onModel(coordinator::frozen);
        }

        NativeMutation.Result last() throws Exception {
            return onModel(coordinator::lastResult);
        }
    }

    private static final class ScriptedPlan extends CompletableFuture<ByteString> {
        final AtomicInteger cancellations = new AtomicInteger();

        @Override public boolean cancel(boolean mayInterruptIfRunning) {
            check(EventQueue.isDispatchThread(), "planner cancellation on EDT");
            cancellations.incrementAndGet();
            // Model a worker already completing. The coordinator must still retire its result.
            return false;
        }
    }

    private static void check(boolean condition, String assertion) {
        if (!condition) throw new AssertionError(assertion);
    }
}
