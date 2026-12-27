// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Supervises fixed, socket-free synthetic connected-client tests in fresh JVMs. */
public final class NativeConnectedHarness {
    private static final int SCENARIO_SECONDS = 45;

    public static void main(String[] args) throws Exception {
        if (args.length != 0) throw new IllegalArgumentException("No harness arguments expected");

        Path root = Files.createTempDirectory(Path.of(System.getProperty("MAPTOOL_DATADIR")),
                "connected-").toAbsolutePath();
        run(root, "snapshot", NativeServerSnapshotTests.class, "PASS native server snapshot tests");
        for (String scenario : List.of("runner", "observer", "observer-asset", "wrong-asset", "repeated-asset",
                "local-first", "raw-peer", "raw-asset", "raw-channel", "malformed", "unknown", "wrong-heartbeat",
                "raw-join", "roster", "addon-duplicate", "addon-case-duplicate", "addon-repeat-add",
                "addon-noop-remove", "addon-clear", "async-handshake", "authentication-failure", "handshake-disconnect",
                "incorrect-password-challenge", "player-role",
                "status", "inbound-peer", "inbound-peer-link", "inbound-asset", "observer-inbound-asset",
                "wrong-inbound-chunk", "campaign-drift", "datastore-drift", "inbound-malformed", "cleanup-inbound")) {
            run(root, "transport-" + scenario, NativeConnectedTransportTests.class,
                    "PASS connected transport " + scenario, scenario);
        }

        Path observer = run(root, "session-observer", NativeConnectedSessionTests.class,
                "PASS native connected session observer", "observer");
        String baseline = fingerprint(observer);
        Path fixturePath = root.resolve("fixture-campaign.pb");
        byte[] fixture = Files.readAllBytes(fixturePath);
        if (fixture.length == 0) throw new AssertionError("Missing synthetic campaign data; inspect " + root);

        Path runner = run(root, "session-runner", NativeConnectedSessionTests.class,
                "PASS native connected session runner", "runner", baseline);
        String runnerResult = fingerprint(runner);
        if (!baseline.equals(runnerResult)) {
            throw new AssertionError("Runner snapshot differs from observer; inspect " + runner);
        }
        requireUnchangedFixture(fixturePath, fixture, runner);

        for (String scenario : List.of("wrong-campaign", "wrong-roster", "wrong-asset", "true-flag",
                "wrong-fingerprint", "replaced-campaign", "incomplete-transfer", "interrupted-transfer", "late-transfer")) {
            Path directory = run(root, "session-" + scenario, NativeConnectedSessionTests.class,
                    "PASS native connected session " + scenario, scenario, baseline);
            if (Files.exists(directory.resolve("snapshot.sha256"))) {
                throw new AssertionError("Rejected scenario reported a snapshot; inspect " + directory);
            }
            requireUnchangedFixture(fixturePath, fixture, directory);
        }
        Path postObserver = run(root, "session-post-observer", NativeConnectedSessionTests.class,
                "PASS native connected session post-observer", "post-observer", baseline);
        String finalResult = fingerprint(postObserver);
        if (!baseline.equals(finalResult) || !runnerResult.equals(finalResult)) {
            throw new AssertionError("Post-observer snapshot differs from earlier snapshots; inspect " + postObserver);
        }
        requireUnchangedFixture(fixturePath, fixture, postObserver);
        System.out.println("PASS offline connected harness");
    }

    private static void requireUnchangedFixture(Path fixturePath, byte[] fixture, Path directory) throws IOException {
        if (!Arrays.equals(fixture, Files.readAllBytes(fixturePath))) {
            throw new AssertionError("Shared synthetic fixture changed; inspect " + directory);
        }
    }

    private static String fingerprint(Path directory) throws IOException {
        Path file = directory.resolve("snapshot.sha256");
        if (!Files.isRegularFile(file) || Files.size(file) != 64) {
            throw new AssertionError("Invalid snapshot evidence; inspect " + directory);
        }
        String value = Files.readString(file);
        if (!value.matches("[0-9a-f]{64}")) {
            throw new AssertionError("Invalid snapshot fingerprint; inspect " + directory);
        }
        return value;
    }

    private static Path run(Path root, String name, Class<?> entryPoint, String marker, String... arguments)
            throws IOException, InterruptedException {
        Path directory = Files.createTempDirectory(root, name + "-");
        Path stdout = directory.resolve("stdout.log");
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(),
                "-Djava.awt.headless=true", "-Dmaptool.stageOne=true",
                "-DMAPTOOL_DATADIR=" + directory, "-DMAPTOOL_LOGDIR=" + directory.resolve("logs"),
                "-cp", System.getProperty("java.class.path"), entryPoint.getName()));
        command.addAll(List.of(arguments));
        var builder = new ProcessBuilder(command).redirectOutput(stdout.toFile())
                .redirectError(directory.resolve("stderr.log").toFile());
        builder.environment().remove("MAPTOOL_GM_PASSWORD");
        Process child = builder.start();
        boolean exited;
        try {
            child.getOutputStream().close();
            exited = child.waitFor(SCENARIO_SECONDS, TimeUnit.SECONDS);
        } finally {
            NativeControlledTests.terminate(child);
        }
        if (!exited) throw new AssertionError("Scenario timed out; JVM terminated; inspect " + directory);
        if (child.exitValue() != 0) {
            throw new AssertionError("Scenario failed with exit " + child.exitValue() + "; inspect " + directory);
        }
        // Native log output can follow the completion marker. Require exactly one
        // complete marker anywhere in the child's output and a successful process exit.
        try (var lines = Files.lines(stdout)) {
            if (lines.filter(marker::equals).count() != 1) {
                throw new AssertionError("Missing or repeated completion marker; inspect " + directory);
            }
        }
        System.out.println(marker);
        return directory;
    }
}
