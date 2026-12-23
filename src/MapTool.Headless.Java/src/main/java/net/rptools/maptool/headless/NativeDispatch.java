// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.util.Collection;
import java.util.List;

/** Tracks native peer execution requests originating in a controlled callback. */
public final class NativeDispatch {
    enum State { PENDING, REJECTED, WITHHELD }
    enum Rejection { AUTHORIZATION, EFFECT_NOT_AUTHORIZED, DISPATCH_FAILED, SCHEDULING, UNEXPECTED_RETURN }

    static final class Attempt {
        private final String operation;
        private final String name;
        private final String phase;
        private final boolean deferred;
        private final List<String> targets;
        private volatile Rejection rejection;
        private volatile boolean withheld;

        private Attempt(String operation, String name, String phase, boolean deferred, Collection<String> targets) {
            this.operation = operation;
            this.name = name;
            this.phase = phase;
            this.deferred = deferred;
            this.targets = List.copyOf(targets);
        }

        String operation() { return operation; }
        String name() { return name; }
        String phase() { return phase; }
        boolean deferred() { return deferred; }
        List<String> targets() { return targets; }
        State state() {
            if (withheld) return State.WITHHELD;
            return rejection == null ? State.PENDING : State.REJECTED;
        }
        Rejection rejection() { return rejection; }
    }

    private NativeDispatch() {}

    /** Called after native MTScript validation, before immediate execution or queueing. */
    public static void dispatch(String operation, boolean deferred, Collection<String> targets, Runnable send) {
        dispatch(operation, null, List.of(), deferred, targets, send);
    }

    /** Includes the native function name and arguments for the offline withheld-call contract. */
    public static void dispatch(String operation, String name, List<Object> arguments,
                                boolean deferred, Collection<String> targets, Runnable send) {
        var initialization = NativeExecution.activeCallbackInitialization();
        if (initialization == null) {
            // Ordinary initialization has its own reviewed withholding contract. The
            // offline gameplay callbacks may neither execute nor enqueue peer work.
            if (net.rptools.maptool.client.MapTool.getClient() instanceof NativeFixtureClient.Pursuit fixture)
                fixture.rejectDispatch();
            // Preserve ordinary native execution and its EDT scheduling.
            if (deferred) EventQueue.invokeLater(send);
            else send.run();
            return;
        }

        var attempt = new Attempt(operation, name, initialization.phase(), deferred, targets);
        initialization.trackDispatch(attempt);
        if (initialization.rehearsal()) {
            try {
                if (!operation.equals("execFunction") || name == null)
                    throw new IllegalStateException("Rehearsal only permits a named deferred function request");
                initialization.withholdRehearsalFunction(name, arguments, deferred, targets);
                attempt.withheld = true;
                // Observe the request at its native scheduling boundary. Never enqueue
                // or invoke the sender, even for the approved self-call.
                return;
            } catch (RuntimeException failure) {
                attempt.rejection = Rejection.EFFECT_NOT_AUTHORIZED;
                initialization.retainRehearsalFailure(failure);
                throw failure;
            }
        }
        if (initialization.localOnlyProbe()) {
            // No target is authorized, including self. Do not queue a native sender.
            attempt.rejection = Rejection.EFFECT_NOT_AUTHORIZED;
            throw new IllegalStateException("Connected synthetic probe does not authorize peer execution");
        }
        if (deferred) {
            try {
                EventQueue.invokeLater(() -> {
                    try {
                        rejectDispatch(initialization, attempt, send);
                    } catch (RuntimeException rejected) {
                        // The originating initialization retains the rejection after its callback returns.
                    }
                });
            } catch (RuntimeException | Error failed) {
                attempt.rejection = Rejection.SCHEDULING;
                throw failed;
            }
        } else {
            rejectDispatch(initialization, attempt, send);
        }
    }

    private static void rejectDispatch(NativeExecution.Initialization initialization, Attempt attempt, Runnable send) {
        try {
            // The native sender obtains the current global client. Recheck the captured
            // authorization before invoking it, even after a deferred callback has returned.
            initialization.requireDispatchPrerequisites();
        } catch (RuntimeException | Error expired) {
            attempt.rejection = Rejection.AUTHORIZATION;
            throw expired;
        }
        try {
            // The verified fixture client rejects the real native server-command call.
            send.run();
        } catch (RuntimeException | Error rejected) {
            attempt.rejection = Rejection.DISPATCH_FAILED;
            throw rejected;
        }
        attempt.rejection = Rejection.UNEXPECTED_RETURN;
        throw new IllegalStateException("Fixture peer execution returned without rejection");
    }
}
