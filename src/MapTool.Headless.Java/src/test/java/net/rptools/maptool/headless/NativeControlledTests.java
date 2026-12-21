// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Processes synthetic socket-free registration scenarios with an external deadline. */
public final class NativeControlledTests {
    private static final int SCENARIO_SECONDS = 45;
    private static final int BLOCKED_SECONDS = 5;
    private static final int SHUTDOWN_SECONDS = 10;
    private static final String PASS_PREFIX = "CONTROLLED-SCENARIO-PASS ";
    private static final String STARTED_PREFIX = "CONTROLLED-CALLBACK-STARTED ";
    private static final String RESULT_FILE = "completed.result";
    private static final String STARTED_FILE = "callback.started";

    private enum Outcome { VERIFIED, EXIT_FAILURE, INVALID_RESULT, TIMED_OUT }

    private record Result(Outcome outcome, Path directory) {}

    public static void main(String[] args) throws Exception {
        if (args.length != 0) throw new IllegalArgumentException("No scenario arguments expected");

        // Verify the supervisor rejects an ordinary failure, a missing result, and
        // a seemingly complete result followed by an unsuccessful process exit.
        expect(run(SupervisorProbe.class, "premature-failure", false), Outcome.EXIT_FAILURE);
        expect(run(SupervisorProbe.class, "missing-marker", false), Outcome.INVALID_RESULT);
        expect(run(SupervisorProbe.class, "malformed-marker", false), Outcome.INVALID_RESULT);
        Result falseSuccess = run(SupervisorProbe.class, "false-success", false);
        expect(falseSuccess, Outcome.EXIT_FAILURE);
        if (!matches(falseSuccess.directory().resolve(RESULT_FILE), PASS_PREFIX + "false-success")) {
            throw new AssertionError("False-success fixture did not report its result; inspect "
                    + falseSuccess.directory());
        }
        System.out.println("PASS controlled supervisor rejects incomplete and unsuccessful results");

        for (String scenario : List.of("ordinary", "true-flag", "absent-namespace", "absent-flag",
                "nonboolean-flag", "flag-drift", "deferred-self", "deferred-all", "deferred-expired")) {
            expect(run(NativeControlledScenario.class, scenario, false), Outcome.VERIFIED);
            System.out.println("PASS controlled scenario " + scenario);
        }

        Result blocked = run(NativeControlledScenario.class, "watchdog-blocked", true);
        expect(blocked, Outcome.TIMED_OUT);
        if (!matches(blocked.directory().resolve(STARTED_FILE), STARTED_PREFIX + "watchdog-blocked")
                || Files.exists(blocked.directory().resolve(RESULT_FILE))) {
            throw new AssertionError("Expected a single entered callback and no completed result; inspect "
                    + blocked.directory());
        }
        System.out.println("PASS controlled watchdog: uncertain native callback outcome, JVM terminated");
    }

    private static void expect(Result result, Outcome expected) {
        if (result.outcome() != expected) {
            throw new AssertionError("Expected " + expected + ", got " + result.outcome()
                    + "; inspect " + result.directory());
        }
    }

    private static Result run(Class<?> entryPoint, String scenario, boolean watchdog) throws Exception {
        Path directory = Files.createTempDirectory(Path.of(System.getProperty("MAPTOOL_DATADIR")),
                "controlled-" + scenario + "-").toAbsolutePath();
        Path stdout = directory.resolve("stdout.log");
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(),
                "-Djava.awt.headless=true", "-Dmaptool.stageOne=true",
                "-DMAPTOOL_DATADIR=" + directory, "-DMAPTOOL_LOGDIR=" + directory.resolve("logs"),
                "-cp", System.getProperty("java.class.path"), entryPoint.getName(), scenario)
                .redirectOutput(stdout.toFile()).redirectError(directory.resolve("stderr.log").toFile());
        builder.environment().remove("MAPTOOL_GM_PASSWORD");
        Process child = builder.start();
        boolean exited;
        try {
            child.getOutputStream().close();
            exited = watchdog ? waitForBlockedCallback(child, directory, scenario)
                    : child.waitFor(SCENARIO_SECONDS, TimeUnit.SECONDS);
        } finally {
            terminate(child);
        }

        Outcome outcome;
        if (!exited) outcome = Outcome.TIMED_OUT;
        else if (child.exitValue() != 0) outcome = Outcome.EXIT_FAILURE;
        else if (!matches(directory.resolve(RESULT_FILE), PASS_PREFIX + scenario)) outcome = Outcome.INVALID_RESULT;
        else outcome = Outcome.VERIFIED;
        return new Result(outcome, directory);
    }

    private static boolean waitForBlockedCallback(Process child, Path directory, String scenario) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SCENARIO_SECONDS);
        while (System.nanoTime() < deadline) {
            if (child.waitFor(100, TimeUnit.MILLISECONDS)) return true;
            if (matches(directory.resolve(STARTED_FILE), STARTED_PREFIX + scenario)) {
                return child.waitFor(BLOCKED_SECONDS, TimeUnit.SECONDS);
            }
        }
        throw new AssertionError("Controlled child did not report entering its native callback; inspect "
                + directory);
    }

    private static boolean matches(Path file, String expected) throws IOException {
        return Files.isRegularFile(file) && Files.size(file) == expected.getBytes(StandardCharsets.UTF_8).length
                && Files.readString(file, StandardCharsets.UTF_8).equals(expected);
    }

    static void reportCompletion(String scenario) throws IOException {
        writeMarker(RESULT_FILE, PASS_PREFIX + scenario);
    }

    static void reportCallbackStarted(String scenario) throws IOException {
        writeMarker(STARTED_FILE, STARTED_PREFIX + scenario);
    }

    private static void writeMarker(String file, String content) throws IOException {
        // Each child receives a new directory. CREATE_NEW prevents a second result
        // from replacing the first, and native log output is independent of this channel.
        Files.writeString(Path.of(System.getProperty("MAPTOOL_DATADIR"), file), content,
                StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    // Shared by both offline supervisors to verify child JVM termination.
    static void terminate(Process child) throws InterruptedException {
        if (!child.isAlive()) return;
        child.destroyForcibly();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SHUTDOWN_SECONDS);
        boolean interrupted = false;
        try {
            // Finish terminating the child even if cleanup itself is interrupted.
            while (child.isAlive()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw new AssertionError("Controlled child JVM termination unverified");
                try {
                    child.waitFor(remaining, TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
        if (interrupted) throw new InterruptedException("Interrupted while terminating controlled child");
    }

    /** Fixed failure modes to exercise the same process and result checks. */
    public static final class SupervisorProbe {
        public static void main(String[] args) throws IOException {
            switch (args[0]) {
                case "premature-failure" -> System.exit(1);
                case "missing-marker" -> System.exit(0);
                case "malformed-marker" -> {
                    writeMarker(RESULT_FILE, PASS_PREFIX + args[0] + "\n");
                    System.exit(0);
                }
                case "false-success" -> {
                    reportCompletion(args[0]);
                    System.exit(1);
                }
                default -> throw new IllegalArgumentException("Unknown supervisor probe");
            }
        }
    }
}
