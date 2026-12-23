// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import static net.rptools.maptool.headless.NativeGameplayAuthority.*;

/** Deterministic checks of the offline contract, independent of callback implementations. */
public final class NativeGameplayAuthorityTests {
    private static final Effect MOVE = new Effect("token-update", "map/actor", "square 2,0");
    private static final Effect MARK = new Effect("callback-marker", "map/actor", "entered");
    private static final State BASELINE = new State("square 0,0", "", "decoy", "fixed-handler");
    private static final State MOVED = new State("square 2,0", "entered", "decoy", "fixed-handler");
    private static final State VETOED = new State("square 0,0", "entered", "decoy", "fixed-handler");

    private record State(String position, String marker, String decoy, String handlerIdentity) {}

    public static void main(String[] args) {
        run();
        System.out.println("PASS offline gameplay callback approval and effect verification");
    }

    static void run() {
        denialAndApprovalIdentity();
        staleCancellationAndExpiry();
        orderedCompletionAndVeto();
        failureAndUncertainEffects();
        reentrantDeferredAndLateEffects();
    }

    private static void denialAndApprovalIdentity() {
        var authority = new NativeGameplayAuthority<State>();
        var denied = authority.prepare("movement path 0,0 to 2,0", "map/actor", BASELINE,
                Completion.COMPLETED, List.of(MOVE, MARK), MOVED, ignored -> {
                    throw new AssertionError("Denied handler executed");
                });
        check(authority.execute(new Approval<>(denied, false), () -> {
            throw new AssertionError("Denied proposal read or dispatched");
        }) == Outcome.OWNER_DENIED, "owner denial with zero events");
        check(authority.execute(new Approval<>(denied, true), () -> BASELINE) == Outcome.REJECTED,
                "denied approval spent");

        var state = new AtomicReference<>(BASELINE);
        var effects = new ArrayList<>(List.of(MOVE, MARK));
        var proposal = authority.prepare("movement path 0,0 to 2,0", "map/actor", BASELINE,
                Completion.COMPLETED, effects, MOVED, execution -> {
                    execution.observe(MOVE);
                    execution.observe(MARK);
                    state.set(MOVED);
                    return Completion.COMPLETED;
                });
        effects.clear();
        check(proposal.expectedEffects().equals(List.of(MOVE, MARK)), "proposal owns immutable effect sequence");
        var altered = new Proposal<>(proposal.id(), proposal.sessionId(), proposal.operation(), "map/decoy",
                proposal.baseline(), proposal.expectedCompletion(), proposal.expectedEffects(),
                proposal.expectedState(), proposal.deadlineNanos());
        check(authority.execute(new Approval<>(altered, true), state::get) == Outcome.REJECTED,
                "approval target cannot be substituted");
        var differentAuthority = new NativeGameplayAuthority<State>();
        var other = differentAuthority.prepare("movement path 0,0 to 2,0", "map/actor", BASELINE,
                Completion.COMPLETED, List.of(MOVE, MARK), MOVED, ignored -> Completion.FAILED);
        check(authority.execute(new Approval<>(other, true), state::get) == Outcome.REJECTED,
                "approval from another session rejected");
        rejected(() -> authority.prepare("other path", "map/actor", BASELINE,
                Completion.COMPLETED, List.of(), BASELINE, ignored -> Completion.COMPLETED));
        check(authority.execute(new Approval<>(proposal, true), state::get) == Outcome.VERIFIED,
                "only bound handler with exact approval dispatches");
        check(authority.execute(new Approval<>(proposal, true), state::get) == Outcome.REJECTED,
                "completed approval cannot be replayed");
    }

    private static void staleCancellationAndExpiry() {
        var clock = new AtomicLong();
        var authority = new NativeGameplayAuthority<State>(Duration.ofNanos(10), clock::get);
        var proposal = neverDispatch(authority);
        check(authority.execute(new Approval<>(proposal, true), () -> new State(BASELINE.position(),
                        BASELINE.marker(), BASELINE.decoy(), "changed-handler")) == Outcome.STALE,
                "changed handler precondition rejected before execution");
        proposal = neverDispatch(authority);
        check(authority.cancel() == Outcome.CANCELLED, "pending approval cancelled");
        check(authority.execute(new Approval<>(proposal, true), () -> BASELINE) == Outcome.REJECTED,
                "cancelled approval spent");
        proposal = neverDispatch(authority);
        check(authority.execute(new Approval<>(proposal, true), () -> {
            check(authority.cancel() == Outcome.CANCELLED, "cancel during baseline read");
            return BASELINE;
        }) == Outcome.CANCELLED, "approved but cancelled before dispatch");
        proposal = neverDispatch(authority);
        clock.set(10);
        check(authority.execute(new Approval<>(proposal, true), () -> BASELINE) == Outcome.EXPIRED,
                "expired approval rejected at exact deadline");
        proposal = neverDispatch(authority);
        check(authority.execute(new Approval<>(proposal, true), () -> {
            clock.set(20);
            return BASELINE;
        }) == Outcome.EXPIRED, "expiry rechecked after baseline read");
        proposal = neverDispatch(authority);
        check(authority.execute(new Approval<>(proposal, true), () -> { throw new IllegalStateException(); })
                == Outcome.STALE, "unavailable baseline rejected");
        check(!authority.frozen(), "known unsent results do not freeze session");
    }

    private static Proposal<State> neverDispatch(NativeGameplayAuthority<State> authority) {
        return authority.prepare("movement path 0,0 to 2,0", "map/actor", BASELINE,
                Completion.COMPLETED, List.of(MOVE, MARK), MOVED, ignored -> {
                    throw new AssertionError("Unsent proposal executed");
                });
    }

    private static void orderedCompletionAndVeto() {
        var authority = new NativeGameplayAuthority<State>();
        var state = new AtomicReference<>(BASELINE);
        var proposal = authority.prepare("movement path 0,0 to 2,0", "map/actor", BASELINE,
                Completion.VETOED, List.of(MOVE, MARK,
                        new Effect("token-update", "map/actor", "square 0,0")), VETOED, execution -> {
                    state.set(new State(MOVED.position(), BASELINE.marker(), BASELINE.decoy(), BASELINE.handlerIdentity()));
                    execution.observe(MOVE);
                    state.set(MOVED);
                    execution.observe(MARK);
                    state.set(VETOED);
                    execution.observe(new Effect("token-update", "map/actor", "square 0,0"));
                    return Completion.VETOED;
                });
        check(authority.execute(new Approval<>(proposal, true), state::get) == Outcome.VETOED,
                "callback veto may publish and restore position while retaining approved marker");
        check(state.get().equals(VETOED) && !authority.frozen(), "veto differs from owner denial");
    }

    private static void failureAndUncertainEffects() {
        var authority = new NativeGameplayAuthority<State>();
        var proposal = authority.prepare("move", "map/actor", BASELINE, Completion.COMPLETED,
                List.of(MOVE, MARK), MOVED, execution -> { throw new IllegalStateException("callback failed"); });
        check(authority.execute(new Approval<>(proposal, true), () -> BASELINE) == Outcome.FAILED,
                "detectable failed callback with zero effects and preserved baseline");
        check(!authority.frozen(), "clean failure may be followed by a new separate approval");

        uncertain((execution, state) -> {
            execution.observe(MOVE);
            return Completion.FAILED;
        }, "failure after observed publication even with final baseline restored");
        uncertain((execution, state) -> {
            execution.observe(MARK);
            return Completion.COMPLETED;
        }, "out-of-order observation");
        uncertain((execution, state) -> {
            state.set(MOVED);
            return Completion.COMPLETED;
        }, "matching final state without required observed events");
        uncertain((execution, state) -> {
            execution.observe(MOVE);
            execution.observe(MARK);
            execution.observe(MARK);
            return Completion.COMPLETED;
        }, "extra duplicate event");
        uncertain((execution, state) -> {
            execution.observe(MOVE);
            execution.observe(new Effect(MARK.kind(), "map/decoy", MARK.detail()));
            return Completion.COMPLETED;
        }, "unexpected callback target");
        uncertain((execution, state) -> {
            execution.observe(MOVE);
            execution.observe(MARK);
            state.set(new State(MOVED.position(), MOVED.marker(), "changed decoy", MOVED.handlerIdentity()));
            return Completion.COMPLETED;
        }, "unexpected unrelated state despite matching observations");
        uncertain((execution, state) -> {
            execution.observe(MOVE);
            execution.observe(MARK);
            state.set(MOVED);
            return Completion.VETOED;
        }, "unexpected terminal callback disposition");
        uncertain((execution, state) -> {
            state.set(null);
            return Completion.FAILED;
        }, "final snapshot unavailable");
    }

    private static void uncertain(java.util.function.BiFunction<Execution, AtomicReference<State>, Completion> handler,
                                  String description) {
        var authority = new NativeGameplayAuthority<State>();
        var state = new AtomicReference<>(BASELINE);
        var proposal = authority.prepare("move", "map/actor", BASELINE, Completion.COMPLETED,
                List.of(MOVE, MARK), MOVED, execution -> handler.apply(execution, state));
        check(authority.execute(new Approval<>(proposal, true), state::get) == Outcome.UNCERTAIN, description);
        check(authority.frozen() && authority.lastOutcome() == Outcome.UNCERTAIN, "uncertain session frozen");
        rejected(() -> neverDispatch(authority));
        check(authority.execute(new Approval<>(proposal, true), state::get) == Outcome.REJECTED,
                "uncertain approval cannot be retried");
    }

    private static void reentrantDeferredAndLateEffects() {
        uncertain((execution, state) -> {
            rejected(execution::defer);
            return Completion.FAILED;
        }, "deferred work refused even when callback catches error");
        uncertain((execution, state) -> {
            var refused = new AtomicBoolean();
            var worker = Thread.ofVirtual().start(() -> {
                try {
                    execution.observe(MOVE);
                } catch (IllegalStateException expected) {
                    refused.set(true);
                }
            });
            try {
                worker.join(1_000);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new AssertionError(error);
            }
            check(!worker.isAlive() && refused.get(), "effect from another thread refused during callback");
            return Completion.COMPLETED;
        }, "background effect cannot use a current synchronous approval");
        var authority = new NativeGameplayAuthority<State>();
        var state = new AtomicReference<>(BASELINE);
        var approval = new AtomicReference<Approval<State>>();
        var proposal = authority.prepare("move", "map/actor", BASELINE, Completion.COMPLETED,
                List.of(), BASELINE, execution -> {
                    check(authority.execute(approval.get(), state::get) == Outcome.REJECTED, "reentrant approval refused");
                    return Completion.COMPLETED;
                });
        approval.set(new Approval<>(proposal, true));
        check(authority.execute(approval.get(), state::get) == Outcome.UNCERTAIN && authority.frozen(),
                "reentrant dispatch invalidates active verification");

        var prepareAuthority = new NativeGameplayAuthority<State>();
        var prepareProposal = prepareAuthority.prepare("move", "map/actor", BASELINE, Completion.COMPLETED,
                List.of(), BASELINE, execution -> {
                    rejected(() -> neverDispatch(prepareAuthority));
                    return Completion.COMPLETED;
                });
        check(prepareAuthority.execute(new Approval<>(prepareProposal, true), state::get) == Outcome.UNCERTAIN,
                "reentrant preparation invalidates active verification");

        var lateAuthority = new NativeGameplayAuthority<State>();
        var retained = new AtomicReference<Execution>();
        var lateProposal = lateAuthority.prepare("move", "map/actor", BASELINE, Completion.COMPLETED,
                List.of(), BASELINE, execution -> {
                    retained.set(execution);
                    check(lateAuthority.cancel() == Outcome.REJECTED, "cannot cancel after dispatch starts");
                    return Completion.COMPLETED;
                });
        check(lateAuthority.execute(new Approval<>(lateProposal, true), state::get) == Outcome.VERIFIED,
                "synchronous callback closed its observation window");
        var next = neverDispatch(lateAuthority);
        rejected(() -> retained.get().observe(MARK));
        check(lateAuthority.frozen() && lateAuthority.lastOutcome() == Outcome.UNCERTAIN,
                "late effect invalidates prior verification and freezes session");
        check(lateAuthority.execute(new Approval<>(next, true), state::get) == Outcome.REJECTED,
                "late effect invalidates already prepared next operation");
    }

    private static void rejected(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected synthetic authority refusal");
        } catch (IllegalStateException expected) { }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
