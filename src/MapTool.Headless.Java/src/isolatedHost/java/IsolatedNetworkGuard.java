// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.io.FilePermission;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketPermission;
import java.nio.file.Path;
import java.security.Permission;

/**
 * Additional tripwires for the pinned Java 21 test JVM, installed at VM startup.
 * The host overlay binds explicitly to 127.0.0.1. This guard alone cannot choose
 * a bind address or confine native code. Only reviewed fixtures are admissible.
 */
@SuppressWarnings("removal")
public final class IsolatedNetworkGuard extends SecurityManager {
    private final String mode = System.getProperty("isolated.mode", "");
    private final Path root = Path.of(System.getProperty("isolated.root")).normalize();
    private boolean bound;
    private Thread binding;

    public IsolatedNetworkGuard() {
        if (Runtime.version().feature() != 21 || !(mode.equals("offline") || mode.equals("host"))
                || !root.isAbsolute() || root.getParent() == null
                || !root.equals(Path.of("").toAbsolutePath().normalize())) {
            throw new SecurityException("Invalid isolated runtime");
        }
    }

    public static void requireMode(String expected) {
        if (!(System.getSecurityManager() instanceof IsolatedNetworkGuard guard)
                || !guard.mode.equals(expected)) {
            throw new SecurityException("Isolated JVM guard required");
        }
    }

    @Override public void checkPermission(Permission permission) {
        if (permission instanceof SocketPermission) {
            throw new SecurityException("Network access denied");
        }
        if (permission instanceof RuntimePermission && permission.getName().equals("setSecurityManager")) {
            throw new SecurityException("Guard replacement denied");
        }
        if (permission instanceof java.nio.file.LinkPermission) {
            throw new SecurityException("Links denied");
        }
        if (permission instanceof FilePermission file) {
            String actions = file.getActions();
            if (actions.contains("execute")) throw new SecurityException("Process launch denied");
            if (actions.contains("write") || actions.contains("delete")) {
                Path target;
                try {
                    target = Path.of(file.getName()).toAbsolutePath().normalize();
                } catch (java.nio.file.InvalidPathException invalid) {
                    // Libraries may query wildcard Java FilePermissions, including <<ALL FILES>>.
                    throw new SecurityException("Nonliteral file permission denied");
                }
                if (!target.startsWith(root) || target.toString().toLowerCase(java.util.Locale.ROOT)
                        .endsWith(".cmpgn")) throw new SecurityException("Protected write");
            }
        }
    }

    @Override public void checkPermission(Permission permission, Object context) {
        checkPermission(permission);
    }

    public static ServerSocket openHostSocket() throws IOException {
        requireMode("host");
        var guard = (IsolatedNetworkGuard) System.getSecurityManager();
        synchronized (guard) {
            if (guard.bound) throw new SecurityException("Additional listener denied");
            guard.bound = true;
            guard.binding = Thread.currentThread();
            try {
                return new ServerSocket(0, 50, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}));
            } finally {
                guard.binding = null;
            }
        }
    }

    @Override public synchronized void checkListen(int port) {
        if (binding != Thread.currentThread() || port != 0) throw new SecurityException("Listener denied");
    }

    @Override public void checkAccept(String host, int port) {
        if (!mode.equals("host") || !host.equals("127.0.0.1")) {
            throw new SecurityException("Non-local peer denied");
        }
    }

    @Override public void checkConnect(String host, int port) {
        // A numeric loopback address may be resolved locally for bind/getLocalAddress.
        if (port != -1 || !host.equals("127.0.0.1")) throw new SecurityException("Egress denied");
    }

    @Override public void checkConnect(String host, int port, Object context) {
        checkConnect(host, port);
    }
}
