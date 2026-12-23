// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Approval and observation contract for fixed, offline synthetic gameplay handlers. */
final class NativeGameplayAuthority<S> {
    enum Completion { COMPLETED, VETOED, FAILED }

    enum Outcome { OWNER_DENIED, REJECTED, CANCELLED, EXPIRED, STALE, VERIFIED, VETOED, FAILED, UNCERTAIN }

    record Effect(String kind, String target, String detail) {
        Effect {
            requireIdentity(kind);
            requireIdentity(target);
            Objects.requireNonNull(detail);
        }
    }

    // S must be an immutable snapshot including all relevant fixture state, including
    // unrelated objects and independently retained callback side effects.
    record Proposal<S>(UUID id, UUID sessionId, String operation, String target, S baseline,
                       Completion expectedCompletion, List<Effect> expectedEffects, S expectedState,
                       long deadlineNanos) {
        Proposal {
            expectedEffects = List.copyOf(expectedEffects);
        }
    }

    record Approval<S>(Proposal<S> proposal, boolean approved) {}

    private record Pending<S>(Proposal<S> proposal, Function<Execution, Completion> fixedHandler) {}

    private final UUID sessionId = UUID.randomUUID();
    private final long approvalWindowNanos;
    private final LongSupplier clock;
    private Pending<S> pending;
    private Execution active;
    private boolean frozen;
    private Outcome lastOutcome;

    NativeGameplayAuthority() {
        this(Duration.ofMinutes(2), System::nanoTime);
    }

    NativeGameplayAuthority(Duration approvalWindow, LongSupplier clock) {
        approvalWindowNanos = approvalWindow.toNanos();
        if (approvalWindowNanos <= 0) throw new IllegalArgumentException("Positive approval window required");
        this.clock = Objects.requireNonNull(clock);
    }

    synchronized Proposal<S> prepare(String operation, String target, S baseline,
                                     Completion expectedCompletion, List<Effect> expectedEffects,
                                     S expectedState, Function<Execution, Completion> fixedHandler) {
        if (active != null) freeze();
        if (frozen || pending != null) throw new IllegalStateException("Synthetic gameplay unavailable");
        requireIdentity(operation);
        requireIdentity(target);
        Objects.requireNonNull(fixedHandler);
        var proposal = new Proposal<>(UUID.randomUUID(), sessionId, operation, target,
                Objects.requireNonNull(baseline), Objects.requireNonNull(expectedCompletion), expectedEffects,
                Objects.requireNonNull(expectedState), clock.getAsLong() + approvalWindowNanos);
        pending = new Pending<>(proposal, fixedHandler);
        return proposal;
    }

    Outcome execute(Approval<S> approval, Supplier<S> snapshot) {
        Pending<S> work;
        Execution execution;
        synchronized (this) {
            if (active != null) freeze();
            if (frozen || pending == null || approval == null || !pending.proposal().equals(approval.proposal()))
                return Outcome.REJECTED;
            work = pending;
            // Consume the proposal before calling anything that could execute or reenter.
            pending = null;
            if (expired(work.proposal())) return finish(Outcome.EXPIRED);
            if (!approval.approved()) return finish(Outcome.OWNER_DENIED);
            execution = new Execution(this, work.proposal().expectedEffects());
            active = execution;
        }

        S baseline;
        try {
            baseline = snapshot.get();
        } catch (RuntimeException | LinkageError error) {
            synchronized (this) {
                if (frozen) return finish(Outcome.UNCERTAIN);
                if (execution.cancelled) return finish(Outcome.CANCELLED);
                return finish(Outcome.STALE);
            }
        }
        synchronized (this) {
            if (frozen) return finish(Outcome.UNCERTAIN);
            if (execution.cancelled) return finish(Outcome.CANCELLED);
            if (expired(work.proposal())) return finish(Outcome.EXPIRED);
            if (!work.proposal().baseline().equals(baseline)) return finish(Outcome.STALE);
            execution.started = true;
            execution.dispatchThread = Thread.currentThread();
            execution.acceptingEffects = true;
        }

        Completion completion;
        try {
            completion = work.fixedHandler().apply(execution);
        } catch (RuntimeException | LinkageError error) {
            completion = Completion.FAILED;
        } finally {
            synchronized (this) { execution.acceptingEffects = false; }
        }

        S observed;
        try {
            observed = snapshot.get();
        } catch (RuntimeException | LinkageError error) {
            synchronized (this) { return finish(Outcome.UNCERTAIN); }
        }
        synchronized (this) {
            if (frozen || completion == null || observed == null) return finish(Outcome.UNCERTAIN);
            if (completion == Completion.FAILED) {
                // A failed callback with no observed effects and unchanged state is a
                // detectable failure. After any effect, a failure is uncertain.
                return finish(execution.observed == 0 && baseline.equals(observed)
                        ? Outcome.FAILED : Outcome.UNCERTAIN);
            }
            if (completion != work.proposal().expectedCompletion()
                    || execution.observed != work.proposal().expectedEffects().size()
                    || !work.proposal().expectedState().equals(observed)) return finish(Outcome.UNCERTAIN);
            return finish(completion == Completion.VETOED ? Outcome.VETOED : Outcome.VERIFIED);
        }
    }

    synchronized Outcome cancel() {
        if (pending != null) {
            pending = null;
            return finish(Outcome.CANCELLED);
        }
        if (active != null && !active.started && !frozen) {
            active.cancelled = true;
            return Outcome.CANCELLED;
        }
        // Once execution starts, assess the observed outcome independently of cancellation.
        return Outcome.REJECTED;
    }

    synchronized boolean frozen() { return frozen; }

    synchronized Outcome lastOutcome() { return lastOutcome; }

    private boolean expired(Proposal<S> proposal) {
        return clock.getAsLong() - proposal.deadlineNanos() >= 0;
    }

    private Outcome finish(Outcome outcome) {
        if (outcome == Outcome.UNCERTAIN) freeze();
        active = null;
        lastOutcome = outcome;
        return outcome;
    }

    private void freeze() {
        frozen = true;
        pending = null;
        lastOutcome = Outcome.UNCERTAIN;
    }

    private static void requireIdentity(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Explicit synthetic identity required");
    }

    static final class Execution {
        private final NativeGameplayAuthority<?> owner;
        private final List<Effect> expected;
        private int observed;
        private boolean cancelled;
        private boolean started;
        private boolean acceptingEffects;
        private Thread dispatchThread;

        private Execution(NativeGameplayAuthority<?> owner, List<Effect> expected) {
            this.owner = owner;
            this.expected = expected;
        }

        /** Called by the fixture's observation sink as each effect actually occurs. */
        void observe(Effect effect) {
            synchronized (owner) {
                if (owner.active != this || owner.frozen || !acceptingEffects
                        || dispatchThread != Thread.currentThread()
                        || observed >= expected.size() || !expected.get(observed).equals(effect)) {
                    owner.freeze();
                    throw new IllegalStateException("Unapproved, out-of-order or late synthetic effect");
                }
                observed++;
            }
        }

        /** Synthetic callbacks may not schedule work that escapes their execution window. */
        void defer() {
            synchronized (owner) { owner.freeze(); }
            throw new IllegalStateException("Deferred synthetic gameplay is unapproved");
        }
    }
}
