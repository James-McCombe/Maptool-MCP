// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.prefs.Preferences;

/** Exercise startup policy without opening a listener, dialing or loading MapTool. */
@SuppressWarnings("removal")
public final class IsolationTests {
    public static void main(String[] args) throws Exception {
        String mode = args[0];
        IsolatedNetworkGuard.requireMode(mode);
        var guard = System.getSecurityManager();
        deny(() -> IsolatedNetworkGuard.requireMode("unrecognized"));
        deny(() -> guard.checkConnect("127.0.0.1", 51234));
        deny(() -> guard.checkConnect("example.invalid", -1));
        deny(() -> guard.checkAccept("192.0.2.1", 12345));
        deny(() -> guard.checkListen(51234));
        deny(() -> guard.checkExec("cmd.exe"));
        deny(() -> guard.checkPermission(new RuntimePermission("setSecurityManager")));
        if (!"offline".equals(mode)) {
            var order = new PursuitResourceOrder.Order(PursuitResourceOrder.fixedPngOrder(),
                    List.of(0, 1, 2, 3), List.of(0, 1, 2, 3));
            deny(PursuitResourceOrder::beginAdaptiveTarget);
            deny(() -> PursuitResourceOrder.beginAdaptiveDerived(order));
        }
        deny(() -> guard.checkWrite("../outside"));
        deny(() -> guard.checkWrite("test.CMPGN"));
        deny(() -> guard.checkWrite("<<ALL FILES>>"));
        deny(() -> guard.checkDelete("../outside"));
        deny(() -> guard.checkListen(0));
        if ("host".equals(mode)) {
            guard.checkAccept("127.0.0.1", 12345);
        } else {
            deny(() -> guard.checkAccept("127.0.0.1", 12345));
        }
        if ("client".equals(mode)) {
            // Dial prevention relies on the second check verified in this JDK's bytecode.
            if (!"Microsoft".equals(System.getProperty("java.vendor"))
                    || !"21.0.13.1+2-LTS".equals(System.getProperty("java.runtime.version"))) {
                throw new AssertionError("Unsupported JDK for offline client socket checks. "
                        + "Expected Microsoft OpenJDK 21.0.13.1+2-LTS");
            }
            // Exercise the real JDK 21 socket constructor, with a one-way guard
            // restriction that aborts at the second accepted check before dialing.
            int port = 61789;
            IsolatedNetworkGuard.abortClientConnectionAfterChecksForTest();
            if (ProxySelector.getDefault() != null) throw new AssertionError("Client proxy selection enabled");
            deny(() -> ProxySelector.setDefault(null));
            denyConnectionOperation(() -> Socket.setSocketImplFactory(null));
            deny(() -> guard.checkConnect("127.0.0.1", port));
            denySocketOpen("127.0.0.1", port);
            IsolatedNetworkGuard.allowClientConnection();
            deny(IsolatedNetworkGuard::allowClientConnection);
            deny(IsolatedNetworkGuard::abortClientConnectionAfterChecksForTest);
            deny(() -> guard.checkConnect("127.0.0.2", port));
            deny(() -> guard.checkConnect("127.0.0.1", port + 1));
            denySocketOpen("127.0.0.2", port);
            denySocketOpen("127.0.0.1", port + 1);
            denyAlternateSocketPaths(port);
            deny(() -> guard.checkListen(0));
            var otherThread = new java.util.concurrent.FutureTask<Void>(() -> {
                deny(() -> guard.checkConnect("127.0.0.1", port));
                denySocketOpen("127.0.0.1", port);
                return null;
            });
            new Thread(otherThread).start();
            otherThread.get(5, java.util.concurrent.TimeUnit.SECONDS);
            guard.checkConnect("127.0.0.1", -1);
            deny(() -> guard.checkConnect("127.0.0.1", port));
            deny(() -> guard.checkConnect("127.0.0.1", port, new Object()));
            acceptChecksWithoutDialing(port);
            deny(() -> guard.checkConnect("127.0.0.1", port));
            denySocketOpen("127.0.0.1", port);
            IsolatedNetworkGuard.closeClientAccess();
            deny(IsolatedNetworkGuard::allowClientConnection);
            deny(() -> guard.checkConnect("127.0.0.1", port, new Object()));
            denySocketOpen("127.0.0.1", port);
        } else {
            deny(IsolatedNetworkGuard::allowClientConnection);
            deny(IsolatedNetworkGuard::abortClientConnectionAfterChecksForTest);
        }
        Path file = Files.createTempFile(Path.of("."), "guard", ".tmp");
        Files.delete(file);
        if (!IsolatedPreferencesFactory.isActive()) throw new AssertionError("Preferences not isolated");
        var user = Preferences.userRoot().node("fixture");
        if (user.get("key", null) != null) throw new AssertionError("Persisted user preference");
        user.put("key", "value");
        user.flush();
        if (Preferences.systemRoot().nodeExists("fixture") || !"value".equals(user.get("key", null))) {
            throw new AssertionError("Incorrect preference isolation");
        }
        user.removeNode();
        if (Preferences.userRoot().nodeExists("fixture")) throw new AssertionError("Removed node retained");
        System.out.println("PASS isolation " + mode);
    }

    private static void denyAlternateSocketPaths(int port) throws IOException {
        InetAddress address = InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
        var endpoint = new InetSocketAddress(address, port);
        denyConnectionOperation(() -> {
            try (var socket = new Socket()) { socket.connect(endpoint); }
        });
        denyConnectionOperation(() -> {
            try (var socket = new Socket(Proxy.NO_PROXY)) { socket.connect(endpoint); }
        });
        denyConnectionOperation(() -> {
            try (var socket = new Socket(new Proxy(Proxy.Type.SOCKS, endpoint))) {
                // The constructor itself checks proxy access, without a connect.
            }
        });
        denyConnectionOperation(() -> {
            try (var socket = new Socket(address, port)) {
                // Only the pinned String/port constructor is authorized.
            }
        });
    }

    private static void acceptChecksWithoutDialing(int port) throws IOException {
        try (var socket = new Socket("127.0.0.1", port)) {
            throw new AssertionError("Pre-connect test restriction failed");
        } catch (IsolatedNetworkGuard.PreConnectTestAbort expected) {
            // Both the outer Socket and nested SocksSocketImpl checks succeeded.
        }
    }

    private static void denySocketOpen(String host, int port) throws IOException {
        denyConnectionOperation(() -> {
            try (var socket = new Socket(host, port)) {
                // The constructor must throw before connecting.
            }
        });
    }

    @FunctionalInterface
    private interface ConnectionOperation {
        void run() throws IOException;
    }

    private static void denyConnectionOperation(ConnectionOperation operation) throws IOException {
        try {
            operation.run();
        } catch (IsolatedNetworkGuard.PreConnectTestAbort unexpected) {
            throw new AssertionError("Unexpected socket permission", unexpected);
        } catch (SecurityException expected) {
            // Denied by ordinary guard policy before reaching the test restriction.
            return;
        }
        throw new AssertionError("Unexpected socket permission");
    }

    private static void deny(Runnable operation) {
        try {
            operation.run();
        } catch (SecurityException expected) {
            return;
        }
        throw new AssertionError("Unexpected access");
    }
}
