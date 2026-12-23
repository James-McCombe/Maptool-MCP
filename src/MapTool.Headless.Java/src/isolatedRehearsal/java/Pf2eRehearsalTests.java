// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;

/** Pure synthetic classification checks. No native session, campaign, or callback. */
public final class Pf2eRehearsalTests {
    private static final String PHASE = "onInit MTScript";
    private static final String REJECTION = "Fixture outbound command rejected: updateData";
    private static final NativeFixtureClient.Attempt WRITE = write("addon:", "ca.pz2e", "image_dict");
    private static final NativePresentation.Observation OBSERVATION = new NativePresentation.Observation("failure",
            Map.of("phase", PHASE, "type", IllegalStateException.class.getName(), "message", REJECTION), true);

    private Pf2eRehearsalTests() {}

    public static void main(String[] args) {
        IsolatedNetworkGuard.requireMode("offline");
        var expected = rejection(NativeFixtureClient.class.getName(), REJECTION);
        var write = List.of(WRITE);
        var observations = List.of(OBSERVATION);
        check(classify(expected, write, observations), "known rejection accepted");
        check(!classify(null, write, observations), "no failure rejected");
        check(!classify(rejection(NativeFixtureClient.class.getName(), "synthetic other error"), write, observations),
                "wrong rejection message");
        check(!classify(rejection(Pf2eRehearsalTests.class.getName(), REJECTION), write, observations),
                "unrelated origin with same message");
        check(!classify(new IllegalArgumentException(expected), write, observations), "unexpected outer failure");
        check(!classify(expected, List.of(), observations), "missing attempt");
        check(!classify(expected, List.of(WRITE, WRITE), observations), "extra attempt");
        check(!classify(expected, List.of(write("addon:", "ca.pz2e", "internal:needsInit")), observations), "flag write");
        check(!classify(expected, List.of(write("addon:", "ca.pz2e", "other")), observations), "wrong property");
        check(!classify(expected, List.of(write("addon:", "other", "image_dict")), observations), "wrong namespace");
        check(!classify(expected, List.of(write("other:", "ca.pz2e", "image_dict")), observations), "wrong data type");
        check(!classify(expected, List.of(new NativeFixtureClient.Attempt("updateData", List.of("addon:", "ca.pz2e",
                GameDataValueDto.newBuilder().setName("image_dict").setStringValue("{}").build()))), observations),
                "wrong native value type");
        check(!classify(expected, List.of(new NativeFixtureClient.Attempt("updateData", List.of("addon:", "ca.pz2e",
                GameDataValueDto.newBuilder().setName("image_dict").setJsonValue("[]").build()))), observations),
                "wrong JSON value shape");
        check(!classify(expected, write, List.of()), "missing failure observation");
        check(!classify(expected, write, List.of(OBSERVATION, OBSERVATION)), "extra blocking observation");
        check(!classify(expected, write, List.of(OBSERVATION,
                new NativePresentation.Observation("chat", Map.of(), false))), "extra nonblocking observation");
        check(!classify(expected, write, List.of(new NativePresentation.Observation("failure",
                Map.of("phase", PHASE, "type", IllegalStateException.class.getName(), "message", "wrong"), true))),
                "wrong observed failure");
        check(!Pf2eRehearsal.expectedRejection(NativeExecution.State.STALE, true, false, PHASE, expected, write,
                true, observations, true, true, true), "stale initialization");
        check(!Pf2eRehearsal.expectedRejection(NativeExecution.State.FAILED, false, false, PHASE, expected, write,
                true, observations, true, true, true), "unfinished initialization");
        check(!Pf2eRehearsal.expectedRejection(NativeExecution.State.FAILED, true, true, PHASE, expected, write,
                true, observations, true, true, true), "uncertain initialization");
        check(!Pf2eRehearsal.expectedRejection(NativeExecution.State.FAILED, true, false, "onFirstInit MTScript",
                expected, write, true, observations, true, true, true), "first-init phase");
        check(!Pf2eRehearsal.expectedRejection(NativeExecution.State.FAILED, true, false, PHASE, expected, write,
                false, observations, true, true, true), "peer attempt");
        check(!Pf2eRehearsal.expectedRejection(NativeExecution.State.FAILED, true, false, PHASE, expected, write,
                true, observations, false, true, true), "macro change");
        check(!Pf2eRehearsal.expectedRejection(NativeExecution.State.FAILED, true, false, PHASE, expected, write,
                true, observations, true, false, true), "flag changed");
        check(!Pf2eRehearsal.expectedRejection(NativeExecution.State.FAILED, true, false, PHASE, expected, write,
                true, observations, true, true, false), "runtime failure");

        check(Pf2eRehearsal.ordinaryComplete(NativeExecution.State.READY, "complete", true, false,
                false, true, true, true, true, 0), "ordinary completion accepted");
        check(!Pf2eRehearsal.ordinaryComplete(NativeExecution.State.FAILED, "complete", true, false,
                false, true, true, true, true, 0), "ordinary failure rejected");
        check(!Pf2eRehearsal.ordinaryComplete(NativeExecution.State.READY, PHASE, true, false,
                false, true, true, true, true, 0), "ordinary phase incomplete");
        check(!Pf2eRehearsal.ordinaryComplete(NativeExecution.State.READY, "complete", false, false,
                false, true, true, true, true, 0), "ordinary unfinished");
        check(!Pf2eRehearsal.ordinaryComplete(NativeExecution.State.READY, "complete", true, true,
                false, true, true, true, true, 0), "ordinary outcome uncertain");
        check(!Pf2eRehearsal.ordinaryComplete(NativeExecution.State.READY, "complete", true, false,
                true, true, true, true, true, 0), "ordinary execution grant leaked");
        check(!Pf2eRehearsal.ordinaryComplete(NativeExecution.State.READY, "complete", true, false,
                false, false, true, true, true, 0), "ordinary flag changed");
        check(!Pf2eRehearsal.ordinaryComplete(NativeExecution.State.READY, "complete", true, false,
                false, true, false, true, true, 0), "ordinary runtime unhealthy");
        check(!Pf2eRehearsal.ordinaryComplete(NativeExecution.State.READY, "complete", true, false,
                false, true, true, false, true, 0), "ordinary fixture attempt rejected");
        check(!Pf2eRehearsal.ordinaryComplete(NativeExecution.State.READY, "complete", true, false,
                false, true, true, true, false, 0), "ordinary withholding requirement");
        check(!Pf2eRehearsal.ordinaryComplete(NativeExecution.State.READY, "complete", true, false,
                false, true, true, true, true, 1), "ordinary presentation rejected");
        check(!Pf2eRehearsal.expectedWithholding(List.of()), "missing withheld UI dispatch");

        String secret = "synthetic hidden message and path";
        Throwable failure = new IllegalArgumentException(secret);
        failure.setStackTrace(new StackTraceElement[] {
                new StackTraceElement("java.lang.Thread", "run", secret, 1),
                new StackTraceElement("net.rptools.maptool.headless.NativeFixtureClient", "testOrigin", secret, 2),
                new StackTraceElement("net.rptools.maptool.headless.Pf2eRehearsal", "later", secret, 3)
        });
        var diagnostic = Pf2eRehearsal.failureDiagnostic(new ExecutionException(failure), PHASE);
        check(diagnostic.size() == 3 && diagnostic.get("class").getAsString().equals(IllegalArgumentException.class.getName())
                && diagnostic.get("phase").getAsString().equals(PHASE)
                && diagnostic.get("firstApplicationFrame").getAsString()
                        .equals("net.rptools.maptool.headless.NativeFixtureClient#testOrigin")
                && !diagnostic.toString().contains(secret), "diagnostic free of messages, source paths and later frames");
        var ordinaryDiagnostic = Pf2eRehearsal.ordinaryFailureDiagnostic(new ExecutionException(failure), PHASE);
        check(ordinaryDiagnostic.get("firstApplicationLine").getAsInt() == 2
                && !ordinaryDiagnostic.toString().contains(secret), "ordinary diagnostic captures safe location only");
        failure.setStackTrace(new StackTraceElement[] {
                new StackTraceElement(Pf2eAdaptiveResourceOrder.class.getName(), "require", secret, 1),
                new StackTraceElement(Pf2eAdaptiveResourceOrder.class.getName(), "imageOrder", secret, 2)
        });
        var adaptiveDiagnostic = Pf2eRehearsal.ordinaryFailureDiagnostic(failure, PHASE);
        check(adaptiveDiagnostic.get("firstApplicationFrame").getAsString().equals(Pf2eAdaptiveResourceOrder.class.getName() + "#imageOrder")
                && adaptiveDiagnostic.get("firstApplicationLine").getAsInt() == 2
                && !adaptiveDiagnostic.toString().contains(secret), "adaptive diagnostic identifies the caller without sensitive source details");
        failure.setStackTrace(new StackTraceElement[] {
                new StackTraceElement("net.rptools." + "x".repeat(200), "origin", secret, 1)
        });
        var unknown = Pf2eRehearsal.failureDiagnostic(failure, secret);
        check(unknown.get("phase").getAsString().equals("other")
                && unknown.get("firstApplicationFrame").getAsString().equals("none")
                && !unknown.toString().contains(secret), "bounded unknown phase and frame");

        var verifying = Pf2eRehearsal.preparationStatus(status("verifying", "", 10, 10, false), 10);
        check(Pf2eRehearsal.preparationDisposition(verifying, false).equals("waiting"), "verification still pending");
        check(Pf2eRehearsal.preparationDisposition(verifying, true).equals("preparation-timeout"), "verification deadline");
        var ready = Pf2eRehearsal.preparationStatus(status("ready", "", 10, 10, true), 10);
        check(Pf2eRehearsal.preparationDisposition(ready, false).equals("ready"), "fully verified transfer");
        check(Pf2eRehearsal.preparationDisposition(ready, true).equals("preparation-timeout"), "readiness after deadline");
        var bad = Pf2eRehearsal.preparationStatus(status("failed", "asset or archive verification failed", 10, 10, false), 10);
        check(Pf2eRehearsal.preparationDisposition(bad, false).equals("preparation-failed")
                && bad.reason().equals("asset or archive verification failed"), "native verification rejected");
        var incomplete = Pf2eRehearsal.preparationStatus(status("ready", "", 9, 10, true), 10);
        check(Pf2eRehearsal.preparationDisposition(incomplete, false).equals("preparation-failed"), "incomplete ready transfer");
        var unprepared = Pf2eRehearsal.preparationStatus(status("ready", "", 10, 10, false), 10);
        check(Pf2eRehearsal.preparationDisposition(unprepared, false).equals("preparation-failed"), "ready without native library");
        var untrusted = Pf2eRehearsal.preparationStatus(status(secret, secret, 10, 10, true), 10);
        check(untrusted.state().equals("other") && untrusted.reason().equals("other")
                && Pf2eRehearsal.preparationDisposition(untrusted, false).equals("preparation-failed"),
                "malformed transfer status is sanitized and rejected");

        Pf2eEffectsTests.run();
        Pf2eTurnsTests.run();
        System.out.println("PF2E_REHEARSAL_SYNTHETIC_TESTS_OK");
    }

    private static NativeFixtureClient.Attempt write(String type, String namespace, String property) {
        return new NativeFixtureClient.Attempt("updateData", List.of(type, namespace,
                GameDataValueDto.newBuilder().setName(property).setJsonValue("{}").build()));
    }

    private static Map<String, Object> status(String state, String reason, long received, long size, boolean prepared) {
        return Map.of("state", state, "reason", reason, "receivedBytes", received, "size", size, "prepared", prepared);
    }

    private static Throwable rejection(String origin, String message) {
        var failure = new IllegalStateException(message);
        failure.setStackTrace(new StackTraceElement[] { new StackTraceElement(origin, "lambda$new$0", null, 1) });
        return new ExecutionException(new CompletionException(failure));
    }

    private static boolean classify(Throwable failure, List<NativeFixtureClient.Attempt> attempts,
                                    List<NativePresentation.Observation> observations) {
        return Pf2eRehearsal.expectedRejection(NativeExecution.State.FAILED, true, false, PHASE, failure, attempts,
                true, observations, true, true, true);
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
}
