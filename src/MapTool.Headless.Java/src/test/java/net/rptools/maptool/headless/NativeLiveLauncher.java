// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.GraphicsEnvironment;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.rptools.clientserver.ConnectionFactory;
import net.rptools.maptool.client.RemoteServerConfig;
import net.rptools.maptool.model.player.LocalPlayer;

/** Separate manually invoked phases for the fixed live ordinary-registration fixture. */
public final class NativeLiveLauncher {
    private static final String CHILD = "--supervised-child";
    private static final String HOST = "127.0.0.1";
    private static final int SESSION_SECONDS = 90;
    private static final int TERMINATION_SECONDS = 5;
    private static final String EVIDENCE_VERSION = "native-live-v1";

    enum Phase {
        observe, run, verify
    }

    record Target(int port, String campaignId, String ownerGm, String ownerPlayer) {
        String binding() {
            return digest(String.join("\n", EVIDENCE_VERSION, HOST, Integer.toString(port), campaignId,
                    ownerGm, ownerPlayer, NativeConnectedFixtureClient.OBSERVER, NativeConnectedFixtureClient.RUNNER,
                    NativeProbeLibrary.NAMESPACE, NativeProbeLibrary.VERSION, NativeProbeLibrary.assetKey(),
                    digest(NativeProbeLibrary.archive())));
        }
    }

    record Request(Phase phase, Target target, UUID attempt, String baseline) {
        Request withAttempt(UUID id) {
            return new Request(phase, target, id, baseline);
        }

        List<String> arguments() {
            var args = new ArrayList<>(List.of(phase.name(), Integer.toString(target.port()), target.campaignId(),
                    target.ownerGm(), target.ownerPlayer()));
            if (phase != Phase.observe) args.addAll(List.of(attempt.toString(), baseline));
            if (phase == Phase.run) args.add("--ordinary-only");
            return args;
        }
    }

    record Claim(Path directory, Request request, String nonce, long supervisorPid) {
        Path file(String suffix) {
            return directory.resolve(request.phase().name() + "." + suffix);
        }

        Path data() {
            return directory.resolve(request.phase().name() + "-data");
        }

        String body() {
            return String.join("\n", EVIDENCE_VERSION, request.attempt().toString(), request.phase().name(),
                    request.target().binding(), request.baseline() == null ? "-" : request.baseline(),
                    Long.toString(supervisorPid), nonce);
        }

        String result(String fingerprint) {
            return digest(body()) + "\n" + fingerprint;
        }
    }

    @FunctionalInterface
    interface ChildRunner {
        void run(Claim claim) throws Exception;
    }

    public static void main(String[] args) {
        // Never print external inputs, exceptions, native diagnostics, or raw campaign state.
        boolean child = args.length == 1 && CHILD.equals(args[0]);
        boolean runner = false;
        try {
            require(GraphicsEnvironment.isHeadless() && Boolean.getBoolean("maptool.stageOne"));
            Path root = Path.of(System.getProperty("maptool.liveRoot")).normalize();
            require(root.isAbsolute());
            if (child) {
                runChild(root);
            } else {
                Request request = parse(args);
                runner = request.phase() == Phase.run;
                if (request.phase() == Phase.observe) request = request.withAttempt(UUID.randomUUID());
                System.out.println("Attempt: " + request.attempt());
                String fingerprint = supervise(root, request, ProcessHandle.current().pid(), NativeLiveLauncher::launch);
                System.out.println("PASS restricted native live " + request.phase());
                System.out.println("Baseline SHA-256: " + fingerprint);
            }
            System.exit(0);
        } catch (Throwable failure) {
            if (!child) {
                System.err.println(runner ? "FAILED restricted native live run; outcome uncertain; stop and verify disconnection"
                        : "FAILED restricted native live phase; stop and verify disconnection");
            }
            System.exit(1);
        }
    }

    static Request parse(String[] args) {
        require(args.length >= 1);
        Phase phase = Phase.valueOf(args[0]);
        require(args.length == switch (phase) {
            case observe -> 5;
            case run -> 8;
            case verify -> 7;
        });
        require(args[1].matches("[1-9][0-9]{0,4}"));
        int port = Integer.parseInt(args[1]);
        require(port <= 65535);
        // MapTool GUID.toString() formats the 16 native bytes in uppercase hexadecimal.
        require(args[2].matches("[0-9A-F]{32}"));
        require(validName(args[3]) && validName(args[4]) && !args[3].equalsIgnoreCase(args[4]));
        Target target = new Target(port, args[2], args[3], args[4]);
        if (phase == Phase.observe) return new Request(phase, target, null, null);
        UUID id = UUID.fromString(args[5]);
        require(id.toString().equals(args[5]));
        require(isFingerprint(args[6]));
        if (phase == Phase.run) require("--ordinary-only".equals(args[7]));
        return new Request(phase, target, id, args[6]);
    }

    private static boolean validName(String name) {
        return !name.isBlank() && name.length() <= 128 && name.equals(name.strip())
                && name.codePoints().noneMatch(Character::isISOControl)
                && !name.equalsIgnoreCase(NativeConnectedFixtureClient.OBSERVER)
                && !name.equalsIgnoreCase(NativeConnectedFixtureClient.RUNNER);
    }

    static String supervise(Path root, Request request, long supervisorPid, ChildRunner runner) throws Exception {
        require(request.attempt() != null && supervisorPid > 0);
        if (request.phase() == Phase.observe) Files.createDirectories(root);
        require(Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS));
        // Separate attempts cannot connect concurrently through the restricted launcher.
        try (var channel = FileChannel.open(root.resolve("supervisor.lock"), StandardOpenOption.CREATE,
                     StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            require(lock != null);
            return superviseLocked(root, request, supervisorPid, runner);
        }
    }

    private static String superviseLocked(Path root, Request request, long supervisorPid, ChildRunner runner) throws Exception {
        Path attempt = root.resolve(request.attempt().toString());
        if (request.phase() == Phase.observe) Files.createDirectory(attempt);
        require(Files.isDirectory(attempt, LinkOption.NOFOLLOW_LINKS));
        requirePredecessors(attempt, request);

        var claim = new Claim(attempt, request, UUID.randomUUID().toString(), supervisorPid);
        for (Phase phase : Phase.values()) {
            if (phase.ordinal() < request.phase().ordinal()) continue;
            require(Files.notExists(attempt.resolve(phase.name() + "-data"), LinkOption.NOFOLLOW_LINKS));
            for (String suffix : List.of("claim", "started", "result", "success")) {
                require(Files.notExists(attempt.resolve(phase.name() + "." + suffix), LinkOption.NOFOLLOW_LINKS));
            }
        }
        // Exclusive creation consumes this phase even if the launch, result, or cleanup fails.
        write(claim.file("claim"), claim.body());
        Files.createDirectory(claim.data());
        runner.run(claim);
        require(!Thread.currentThread().isInterrupted());
        requirePredecessors(attempt, request);
        validateClaim(claim);
        String fingerprint = validateResult(claim);
        write(claim.file("success"), claim.result(fingerprint));
        return fingerprint;
    }

    private static void requirePredecessors(Path attempt, Request request) throws IOException {
        if (request.phase() != Phase.observe) {
            var observation = new Request(Phase.observe, request.target(), request.attempt(), null);
            require(request.baseline().equals(previousSuccess(attempt, observation)));
        }
        if (request.phase() == Phase.verify) {
            var run = new Request(Phase.run, request.target(), request.attempt(), request.baseline());
            require(request.baseline().equals(previousSuccess(attempt, run)));
        }
    }

    private static String previousSuccess(Path attempt, Request request) throws IOException {
        String claimBody = read(attempt.resolve(request.phase().name() + ".claim"));
        String[] fields = claimBody.split("\n", -1);
        require(fields.length == 7 && UUID.fromString(fields[6]).toString().equals(fields[6]));
        var claim = new Claim(attempt, request, fields[6], Long.parseLong(fields[5]));
        require(claim.supervisorPid() > 0 && claim.body().equals(claimBody));
        String fingerprint = validateResult(claim);
        require(claim.result(fingerprint).equals(read(claim.file("success"))));
        return fingerprint;
    }

    private static void validateClaim(Claim claim) throws IOException {
        require(claim.body().equals(read(claim.file("claim"))));
    }

    static void acceptChild(Claim claim, long actualParentPid) throws IOException {
        require(actualParentPid == claim.supervisorPid());
        requirePredecessors(claim.directory(), claim.request());
        validateClaim(claim);
        require(Files.isDirectory(claim.data(), LinkOption.NOFOLLOW_LINKS));
        require(Files.notExists(claim.file("result"), LinkOption.NOFOLLOW_LINKS)
                && Files.notExists(claim.file("success"), LinkOption.NOFOLLOW_LINKS));
        // The inherited pipe, parent PID and exclusive phase claim bind the child
        // to this supervisor invocation. A directly invoked child has no claim.
        write(claim.file("started"), digest(claim.body()));
    }

    static void completeChild(Claim claim, String fingerprint) throws IOException {
        require(isFingerprint(fingerprint));
        require(claim.request().baseline() == null || claim.request().baseline().equals(fingerprint));
        validateClaim(claim);
        require(digest(claim.body()).equals(read(claim.file("started"))));
        write(claim.file("result"), claim.result(fingerprint));
    }

    private static String validateResult(Claim claim) throws IOException {
        require(digest(claim.body()).equals(read(claim.file("started"))));
        String[] fields = read(claim.file("result")).split("\n", -1);
        require(fields.length == 2 && isFingerprint(fields[1]) && claim.result(fields[1]).equals(String.join("\n", fields)));
        require(claim.request().baseline() == null || claim.request().baseline().equals(fields[1]));
        return fields[1];
    }

    private static void launch(Claim claim) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SESSION_SECONDS);
        Path logConfig = claim.data().resolve("quiet-log4j2.xml");
        Files.writeString(logConfig, "<Configuration status=\"OFF\"><Appenders/><Loggers>"
                + "<Root level=\"off\"/></Loggers></Configuration>", StandardOpenOption.CREATE_NEW);
        var command = List.of(Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(),
                "-Djava.awt.headless=true", "-Dmaptool.stageOne=true",
                "-Dmaptool.liveRoot=" + claim.directory().getParent(),
                "-DMAPTOOL_DATADIR=" + claim.data(), "-DMAPTOOL_LOGDIR=" + claim.data().resolve("logs"),
                "-Dlog4j2.configurationFile=" + logConfig.toUri(), "-cp", System.getProperty("java.class.path"),
                NativeLiveLauncher.class.getName(), CHILD);
        // Do not inspect or copy the inherited credential into command arguments or output.
        var builder = new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        Process process = builder.start();
        System.out.println("Child PID: " + process.pid());
        Thread shutdown = new Thread(() -> terminate(process), "native-live-child-shutdown");
        try {
            Runtime.getRuntime().addShutdownHook(shutdown);
            try (var pipe = new DataOutputStream(process.getOutputStream())) {
                writeClaim(pipe, claim);
            }
            awaitSuccessfulExit(process, deadline);
        } finally {
            try {
                terminate(process);
            } finally {
                Runtime.getRuntime().removeShutdownHook(shutdown);
            }
        }
    }

    static void writeClaim(DataOutputStream pipe, Claim claim) throws IOException {
        List<String> args = claim.request().arguments();
        pipe.writeInt(args.size());
        for (String argument : args) pipe.writeUTF(argument);
        pipe.writeUTF(claim.request().attempt().toString());
        pipe.writeUTF(claim.nonce());
    }

    static Claim receiveClaim(Path root, ProcessHandle parent, DataInputStream pipe) throws IOException {
        int count = pipe.readInt();
        require(count >= 5 && count <= 8);
        String[] args = new String[count];
        for (int i = 0; i < count; i++) args[i] = pipe.readUTF();
        Request request = parse(args);
        String attemptText = pipe.readUTF();
        UUID attempt = UUID.fromString(attemptText);
        require(attempt.toString().equals(attemptText));
        require(request.attempt() == null || request.attempt().equals(attempt));
        request = request.withAttempt(attempt);
        String nonce = pipe.readUTF();
        require(UUID.fromString(nonce).toString().equals(nonce) && pipe.read() == -1);

        Path directory = root.resolve(request.attempt().toString());
        require(Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                && Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS));
        var claim = new Claim(directory, request, nonce, parent.pid());
        require(claim.data().toString().equals(System.getProperty("MAPTOOL_DATADIR"))
                && claim.data().resolve("logs").toString().equals(System.getProperty("MAPTOOL_LOGDIR")));
        acceptChild(claim, parent.pid());
        require(parent.isAlive());
        return claim;
    }

    static void awaitSuccessfulExit(Process process, long deadline) throws InterruptedException {
        try {
            long remaining = deadline - System.nanoTime();
            require(remaining > 0 && process.waitFor(remaining, TimeUnit.NANOSECONDS));
            require(process.exitValue() == 0);
        } finally {
            terminate(process);
        }
    }

    static void terminate(Process process) {
        if (!process.isAlive()) return;
        process.destroyForcibly();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TERMINATION_SECONDS);
        boolean interrupted = Thread.interrupted();
        try {
            while (process.isAlive() && deadline - System.nanoTime() > 0) {
                try {
                    process.waitFor(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                } catch (InterruptedException signal) {
                    interrupted = true;
                }
            }
            require(!process.isAlive());
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private static void runChild(Path root) throws Exception {
        var parent = ProcessHandle.current().parent().orElseThrow();
        // Also bound the child when its supervisor is lost or hard-killed.
        parent.onExit().thenRun(() -> Runtime.getRuntime().halt(1));
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(TimeUnit.SECONDS.toMillis(SESSION_SECONDS)); }
            catch (InterruptedException ignored) { return; }
            Runtime.getRuntime().halt(1);
        });
        Claim claim;
        try (var pipe = new DataInputStream(System.in)) {
            claim = receiveClaim(root, parent, pipe);
        }
        Request request = claim.request();

        // The isolated child is the only component allowed to retrieve GM credentials
        // or create a socket. The guarded client and bounded native session enforce
        // the same restrictions as the offline connected fixture.
        String password = System.getenv("MAPTOOL_GM_PASSWORD");
        require(password != null && !password.isBlank());
        String username = request.phase() == Phase.run ? NativeConnectedFixtureClient.RUNNER
                : NativeConnectedFixtureClient.OBSERVER;
        var player = new LocalPlayer(username, password);
        var connection = ConnectionFactory.getInstance().createConnection(
                player.getName(), new RemoteServerConfig.Socket(HOST, request.target().port()));
        var client = new NativeConnectedFixtureClient(player, connection,
                request.target().ownerGm(), request.target().ownerPlayer());
        String fingerprint = NativeConnectedSession.run(client, request.target().campaignId(), request.baseline(), () -> {});
        completeChild(claim, fingerprint);
    }

    // Files contain bounded metadata and digests only. A checksum catches malformed,
    // truncated or accidentally altered evidence. A local operator controls these files.
    private static void write(Path file, String body) throws IOException {
        Files.writeString(file, body + "\n" + digest(body), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
    }

    private static String read(Path file) throws IOException {
        require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) <= 1024);
        String value = Files.readString(file, StandardCharsets.UTF_8);
        int delimiter = value.lastIndexOf('\n');
        require(delimiter > 0);
        String body = value.substring(0, delimiter);
        require(digest(body).equals(value.substring(delimiter + 1)));
        return body;
    }

    private static boolean isFingerprint(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }

    private static String digest(String value) {
        return digest(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String digest(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("Restricted live launch requirement failed");
    }
}
