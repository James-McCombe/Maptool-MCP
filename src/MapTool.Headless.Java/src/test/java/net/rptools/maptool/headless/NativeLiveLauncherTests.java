// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.rptools.maptool.headless.NativeLiveLauncher.Claim;
import net.rptools.maptool.headless.NativeLiveLauncher.Phase;
import net.rptools.maptool.headless.NativeLiveLauncher.Request;

/** Socket-free evidence, argument, and isolated process-supervision checks. */
public final class NativeLiveLauncherTests {
    private static final String CAMPAIGN = "AB000000000000000000000000000001";
    static final String BASELINE = "a".repeat(64);
    private static final String WRONG = "b".repeat(64);
    private static final String OWNER = "offline-supervisor-gm";
    private static final String PLAYER = "offline-supervisor-player";
    private static final long PARENT_PID = 1234;

    public static void main(String[] args) throws Exception {
        check(args.length == 0, "No synthetic launcher test arguments expected");
        Path root = Files.createTempDirectory(Path.of(System.getProperty("MAPTOOL_DATADIR")), "live-supervisor-");
        arguments();
        transitions(root);
        failClosed(root);
        processSupervision();
        processHandoff(root);
        System.out.println("PASS restricted native live launcher tests");
    }

    private static void arguments() throws Exception {
        Request observation = observation();
        check(observation.target().port() == 65535 && observation.target().campaignId().equals(CAMPAIGN), "Exact target");
        Request runner = phase(observation, Phase.run);
        check(runner.arguments().getLast().equals("--ordinary-only"), "Ordinary execution opt-in");
        check(phase(observation, Phase.verify).baseline().equals(BASELINE), "Explicit verification digest");
        for (String port : List.of("0", "65536", "01", "123e2", "localhost", "127.0.0.1:42", "-1", "")) {
            reject(() -> NativeLiveLauncher.parse(new String[]{"observe", port, CAMPAIGN, OWNER, PLAYER}));
        }
        for (String campaign : List.of(CAMPAIGN.toLowerCase(), "AB", "f".repeat(32), "a-b", "")) {
            reject(() -> NativeLiveLauncher.parse(new String[]{"observe", "1", campaign, OWNER, PLAYER}));
        }
        for (String name : List.of("", " ", OWNER.toUpperCase(), "SIXB-RUNNER", "sixb-observer", "a\nb", " player")) {
            reject(() -> NativeLiveLauncher.parse(new String[]{"observe", "1", CAMPAIGN, OWNER, name}));
        }
        reject(() -> NativeLiveLauncher.parse(new String[]{"--supervised-child"}));
        reject(() -> NativeLiveLauncher.parse(new String[]{"observe", "1", CAMPAIGN, OWNER, PLAYER, "extra"}));
        reject(() -> NativeLiveLauncher.parse(new String[]{"run", "1", CAMPAIGN, OWNER, PLAYER,
                observation.attempt().toString(), BASELINE}));
        reject(() -> NativeLiveLauncher.parse(new String[]{"run", "1", CAMPAIGN, OWNER, PLAYER,
                observation.attempt().toString(), BASELINE, "--peer"}));
        reject(() -> NativeLiveLauncher.parse(new String[]{"verify", "1", CAMPAIGN, OWNER, PLAYER, "../bad", BASELINE}));
        reject(() -> NativeLiveLauncher.parse(new String[]{"verify", "1", CAMPAIGN, OWNER, PLAYER,
                observation.attempt().toString(), "x".repeat(64)}));
    }

    private static void transitions(Path root) throws Exception {
        Request observation = observation();
        Request runner = phase(observation, Phase.run);
        Request verifier = phase(observation, Phase.verify);
        reject(() -> phaseWithoutLaunch(root, runner));
        reject(() -> phaseWithoutLaunch(root, verifier));
        check(BASELINE.equals(succeed(root, observation)), "Observer evidence");
        Path attempt = root.resolve(observation.attempt().toString());
        check(!Files.readString(attempt.resolve("observe.claim")).contains(OWNER)
                        && !Files.readString(attempt.resolve("observe.claim")).contains(PLAYER)
                        && !Files.readString(attempt.resolve("observe.claim")).contains(CAMPAIGN),
                "Claim stores target digest only");
        reject(() -> phaseWithoutLaunch(root, observation));
        reject(() -> phaseWithoutLaunch(root, verifier));
        reject(() -> phaseWithoutLaunch(root, NativeLiveLauncher.parse(new String[]{"run", "65534", CAMPAIGN,
                OWNER, PLAYER, observation.attempt().toString(), BASELINE, "--ordinary-only"})));
        reject(() -> phaseWithoutLaunch(root, NativeLiveLauncher.parse(new String[]{"run", "65535",
                "CD000000000000000000000000000001", OWNER, PLAYER, observation.attempt().toString(),
                BASELINE, "--ordinary-only"})));
        reject(() -> phaseWithoutLaunch(root, NativeLiveLauncher.parse(new String[]{"run", "65535", CAMPAIGN,
                OWNER.toUpperCase(), PLAYER, observation.attempt().toString(), BASELINE, "--ordinary-only"})));
        reject(() -> phaseWithoutLaunch(root, new Request(Phase.run, observation.target(), observation.attempt(), WRONG)));
        check(BASELINE.equals(succeed(root, runner)), "Runner evidence");
        reject(() -> phaseWithoutLaunch(root, runner));
        check(BASELINE.equals(succeed(root, verifier)), "Verifier evidence");
        reject(() -> phaseWithoutLaunch(root, verifier));
        check(BASELINE.equals(succeed(root, observation())), "Fresh attempt independently eligible");
    }

    private static void failClosed(Path root) throws Exception {
        Request missing = observation();
        reject(() -> NativeLiveLauncher.supervise(root, missing, PARENT_PID, claim -> {}));
        reject(() -> phaseWithoutLaunch(root, phase(missing, Phase.run)));

        Request corrupt = observation();
        succeed(root, corrupt);
        Files.writeString(root.resolve(corrupt.attempt().toString()).resolve("observe.success"), "corrupt");
        reject(() -> phaseWithoutLaunch(root, phase(corrupt, Phase.run)));

        Request failedRun = observation();
        succeed(root, failedRun);
        Request runner = phase(failedRun, Phase.run);
        reject(() -> NativeLiveLauncher.supervise(root, runner, PARENT_PID, claim -> {
            complete(claim);
            throw new IOException("Synthetic nonzero process exit after valid result");
        }));
        reject(() -> phaseWithoutLaunch(root, runner));
        reject(() -> phaseWithoutLaunch(root, phase(failedRun, Phase.verify)));

        Request wrongFingerprint = observation();
        succeed(root, wrongFingerprint);
        Request mismatch = phase(wrongFingerprint, Phase.run);
        reject(() -> NativeLiveLauncher.supervise(root, mismatch, PARENT_PID, claim -> {
            NativeLiveLauncher.acceptChild(claim, PARENT_PID);
            NativeLiveLauncher.completeChild(claim, WRONG);
        }));
        reject(() -> phaseWithoutLaunch(root, phase(wrongFingerprint, Phase.verify)));

        Request directChild = observation();
        Path fakeDirectory = Files.createDirectory(root.resolve(directChild.attempt().toString()));
        var noClaim = new Claim(fakeDirectory, directChild, UUID.randomUUID().toString(), PARENT_PID);
        reject(() -> NativeLiveLauncher.acceptChild(noClaim, PARENT_PID));

        Request rejectedParent = observation();
        reject(() -> NativeLiveLauncher.supervise(root, rejectedParent, PARENT_PID,
                claim -> NativeLiveLauncher.acceptChild(claim, PARENT_PID + 1)));
        reject(() -> phaseWithoutLaunch(root, phase(rejectedParent, Phase.run)));

        Request childReplay = observation();
        reject(() -> NativeLiveLauncher.supervise(root, childReplay, PARENT_PID, claim -> {
            NativeLiveLauncher.acceptChild(claim, PARENT_PID);
            NativeLiveLauncher.acceptChild(claim, PARENT_PID);
        }));
        reject(() -> phaseWithoutLaunch(root, phase(childReplay, Phase.run)));

        Request interrupted = observation();
        try {
            reject(() -> NativeLiveLauncher.supervise(root, interrupted, PARENT_PID, claim -> {
                complete(claim);
                Thread.currentThread().interrupt();
            }));
        } finally {
            Thread.interrupted();
        }
        reject(() -> phaseWithoutLaunch(root, phase(interrupted, Phase.run)));

        Path lockPath = root.resolve("supervisor.lock");
        try (var channel = FileChannel.open(lockPath, StandardOpenOption.WRITE); var lock = channel.lock()) {
            reject(() -> phaseWithoutLaunch(root, observation()));
        }
        check(BASELINE.equals(succeed(root, observation())), "Mutex released after failed and successful phases");
    }

    private static void processSupervision() throws Exception {
        Process success = child("success");
        NativeLiveLauncher.awaitSuccessfulExit(success, deadline(10_000));
        check(!success.isAlive(), "Successful offline child exited");

        Process failure = child("failure");
        reject(() -> NativeLiveLauncher.awaitSuccessfulExit(failure, deadline(10_000)));
        check(!failure.isAlive(), "Unsuccessful offline child exited");

        Process timeout = child("block");
        reject(() -> NativeLiveLauncher.awaitSuccessfulExit(timeout, deadline(50)));
        check(!timeout.isAlive(), "Timed out offline child forcibly exited");

        Process interrupted = child("block");
        try {
            Thread.currentThread().interrupt();
            reject(() -> NativeLiveLauncher.awaitSuccessfulExit(interrupted, deadline(10_000)));
            check(!interrupted.isAlive(), "Interrupted offline child forcibly exited");
        } finally {
            Thread.interrupted();
        }
    }

    private static void processHandoff(Path root) throws Exception {
        long pid = ProcessHandle.current().pid();
        Request observation = observation();
        for (Request request : List.of(observation, phase(observation, Phase.run), phase(observation, Phase.verify))) {
            String result = NativeLiveLauncher.supervise(root, request, pid, claim -> handoff(claim, false));
            check(BASELINE.equals(result), "Real offline child phase handoff");
        }
        Request incorrectParent = observation();
        reject(() -> NativeLiveLauncher.supervise(root, incorrectParent, pid + 1, claim -> handoff(claim, false)));
        check(Files.notExists(root.resolve(incorrectParent.attempt().toString()).resolve("observe.started")),
                "Incorrect parent PID rejected before child start");
        reject(() -> phaseWithoutLaunch(root, phase(incorrectParent, Phase.run)));

        Request incompletePipe = observation();
        reject(() -> NativeLiveLauncher.supervise(root, incompletePipe, pid, claim -> handoff(claim, true)));
        check(Files.notExists(root.resolve(incompletePipe.attempt().toString()).resolve("observe.started")),
                "Truncated pipe rejected before child start");
        reject(() -> phaseWithoutLaunch(root, phase(incompletePipe, Phase.run)));
    }

    private static void handoff(Claim claim, boolean truncated) throws Exception {
        boolean expectedRejection = truncated || claim.supervisorPid() != ProcessHandle.current().pid();
        Process process = startChild("handoff", List.of(
                "-Dmaptool.liveRoot=" + claim.directory().getParent(),
                "-DMAPTOOL_DATADIR=" + claim.data(), "-DMAPTOOL_LOGDIR=" + claim.data().resolve("logs")));
        try {
            try (var pipe = new DataOutputStream(process.getOutputStream())) {
                if (truncated) {
                    pipe.writeInt(5);
                    pipe.writeUTF("observe");
                } else {
                    NativeLiveLauncher.writeClaim(pipe, claim);
                }
            }
            try {
                NativeLiveLauncher.awaitSuccessfulExit(process, deadline(10_000));
            } catch (IllegalStateException failure) {
                if (expectedRejection) {
                    check(process.exitValue() == 3, "Offline child explicitly rejected the handoff");
                }
                throw failure;
            }
            check(!expectedRejection, "Offline child accepted an invalid handoff");
        } finally {
            NativeLiveLauncher.terminate(process);
            check(!process.isAlive(), "Offline handoff child exited");
        }
    }

    private static Process child(String scenario) throws Exception {
        Process process = startChild(scenario, List.of());
        process.getOutputStream().close();
        return process;
    }

    private static Process startChild(String scenario, List<String> vmArguments) throws IOException {
        var command = new java.util.ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java.exe").toString()));
        command.addAll(vmArguments);
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), NativeLiveLauncherOfflineChild.class.getName(), scenario));
        var builder = new ProcessBuilder(command)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD);
        // Synthetic children execute only the code at the bottom of this file.
        builder.environment().remove("MAPTOOL_GM_PASSWORD");
        return builder.start();
    }

    private static long deadline(long millis) {
        return System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
    }

    private static Request observation() {
        return NativeLiveLauncher.parse(new String[]{"observe", "65535", CAMPAIGN, OWNER, PLAYER})
                .withAttempt(UUID.randomUUID());
    }

    private static Request phase(Request observation, Phase phase) {
        var args = new java.util.ArrayList<>(List.of(phase.name(), "65535", CAMPAIGN, OWNER, PLAYER,
                observation.attempt().toString(), BASELINE));
        if (phase == Phase.run) args.add("--ordinary-only");
        return NativeLiveLauncher.parse(args.toArray(String[]::new));
    }

    private static String succeed(Path root, Request request) throws Exception {
        return NativeLiveLauncher.supervise(root, request, PARENT_PID, NativeLiveLauncherTests::complete);
    }

    private static void complete(Claim claim) throws Exception {
        NativeLiveLauncher.acceptChild(claim, PARENT_PID);
        NativeLiveLauncher.completeChild(claim, BASELINE);
    }

    private static void phaseWithoutLaunch(Path root, Request request) throws Exception {
        NativeLiveLauncher.supervise(root, request, PARENT_PID,
                claim -> { throw new AssertionError("A rejected phase launched its synthetic child"); });
    }

    @FunctionalInterface
    private interface Action { void run() throws Exception; }

    private static void reject(Action action) throws Exception {
        try { action.run(); }
        catch (Exception expected) { return; }
        throw new AssertionError("Unexpected restricted launcher acceptance");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

/** A separate credential-free process used exclusively to exercise supervisor handoff and termination. */
final class NativeLiveLauncherOfflineChild {
    public static void main(String[] args) throws Exception {
        if (args.length != 1) System.exit(2);
        switch (args[0]) {
            case "success" -> System.exit(0);
            case "failure" -> System.exit(1);
            case "block" -> Thread.sleep(30_000);
            case "handoff" -> {
                try {
                    Claim claim;
                    try (var pipe = new DataInputStream(System.in)) {
                        claim = NativeLiveLauncher.receiveClaim(Path.of(System.getProperty("maptool.liveRoot")),
                                ProcessHandle.current().parent().orElseThrow(), pipe);
                    }
                    // Supply fixed synthetic evidence after validating the real pipe and parent.
                    NativeLiveLauncher.completeChild(claim, NativeLiveLauncherTests.BASELINE);
                    System.exit(0);
                } catch (Exception rejected) {
                    // Distinguish a deliberate rejection from a timeout or forced exit.
                    System.exit(3);
                }
            }
            default -> System.exit(2);
        }
    }
}
