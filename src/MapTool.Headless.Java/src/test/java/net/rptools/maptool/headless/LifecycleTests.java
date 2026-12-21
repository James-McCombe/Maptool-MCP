// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import net.rptools.clientserver.simple.connection.SocketConnection;
import net.rptools.maptool.server.proto.HandshakeMsg;
import net.rptools.maptool.server.proto.HandshakeResponseCodeMsg;

/** Exercises the real native transport against isolated loopback fixtures. */
final class LifecycleTests {
    public static void main(String[] args) throws Exception {
        runFixture(true);
        runFixture(false);
        System.out.println("PASS cancellation and native authentication rejection");
    }

    private static void runFixture(boolean cancel) throws Exception {
        Path directory = Files.createTempDirectory(Path.of(System.getProperty("MAPTOOL_DATADIR")),
                "lifecycle-");
        Path output = directory.resolve("child.log");
        try (var listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            listener.setSoTimeout(30_000);
            var builder = new ProcessBuilder(
                    Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(),
                    "-Djava.awt.headless=true", "-Dmaptool.stageOne=true",
                    "-DMAPTOOL_DATADIR=" + directory,
                    "-DMAPTOOL_LOGDIR=" + directory.resolve("logs"),
                    "-cp", System.getProperty("java.class.path"),
                    StageOne.class.getName(), "--host", listener.getInetAddress().getHostAddress(),
                    "--port", Integer.toString(listener.getLocalPort()),
                    "--username", "isolated-fixture", "--timeout", "25", "--observe", "1");
            builder.environment().put("MAPTOOL_GM_PASSWORD", "synthetic-fixture");
            builder.redirectErrorStream(true).redirectOutput(output.toFile());
            Process process = builder.start();
            try (var socket = listener.accept()) {
                if (cancel) {
                    var writer = new OutputStreamWriter(process.getOutputStream());
                    writer.write("STOP\n");
                    writer.flush();
                } else {
                    // Let the native transport frame a real handshake rejection.
                    var server = new SocketConnection("isolated-fixture", socket);
                    server.addMessageHandler((id, bytes) -> server.sendMessage(
                            HandshakeMsg.newBuilder().setHandshakeResponseCodeMsg(
                                    HandshakeResponseCodeMsg.INVALID_PASSWORD).build().toByteArray()));
                    if (!process.waitFor(30, TimeUnit.SECONDS)) {
                        throw new AssertionError("Authentication rejection did not terminate");
                    }
                    server.close();
                }
                if (!process.waitFor(30, TimeUnit.SECONDS)) {
                    throw new AssertionError("Child process did not terminate");
                }
                String text = Files.readString(output);
                String expected = cancel ? "CANCELLED" : "Authentication rejected: INVALID_PASSWORD";
                if (process.exitValue() != (cancel ? 0 : 1)
                        || !text.contains(expected)
                        || !text.contains("DISCONNECTED state=Closed transportAlive=false")
                        || text.contains("READY role=")) {
                    throw new AssertionError("Unexpected lifecycle outcome; inspect " + output);
                }
            } finally {
                if (process.isAlive()) {
                    process.destroyForcibly();
                    process.waitFor(10, TimeUnit.SECONDS);
                }
            }
        }
    }
}
