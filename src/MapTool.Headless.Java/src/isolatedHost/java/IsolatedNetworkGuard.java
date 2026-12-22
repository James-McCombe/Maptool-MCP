// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.io.FilePermission;
import java.io.IOException;
import java.net.InetAddress;
import java.net.NetPermission;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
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
    private final int clientPort;
    private boolean clientArmed;
    private Thread connecting;
    private boolean clientConnectChecked;
    private boolean abortClientConnectionForTest;
    private boolean bound;
    private Thread binding;

    private static final class ClientSocketPath {
        private static final StackWalker STACK = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
        private static final Class<?> SOCKS_SOCKET_IMPL = Class.forName(Socket.class.getModule(), "java.net.SocksSocketImpl");
    }

    public IsolatedNetworkGuard() {
        if (Runtime.version().feature() != 21 || !(mode.equals("offline") || mode.equals("host") || mode.equals("client"))
                || !root.isAbsolute() || root.getParent() == null
                || !root.equals(Path.of("").toAbsolutePath().normalize())) {
            throw new SecurityException("Invalid isolated runtime");
        }
        String port = System.getProperty("isolated.port");
        if ("client".equals(mode)) {
            if (ClientSocketPath.SOCKS_SOCKET_IMPL == null) throw new SecurityException("Unsupported isolated socket runtime");
            if (port == null || !port.matches("[1-9][0-9]{0,4}") || Integer.parseInt(port) > 65535) {
                throw new SecurityException("Isolated client port required");
            }
            clientPort = Integer.parseInt(port);
            // The JDK's SOCKS implementation can dial a selected proxy after checking only the
            // original destination. Force direct connections and suppress system proxy discovery
            // before ProxySelector initializes and this guard is installed.
            System.setProperty("java.net.useSystemProxies", "false");
            ProxySelector.setDefault(null);
        } else {
            if (port != null) throw new SecurityException("Unexpected isolated client port");
            clientPort = -1;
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
        if ("client".equals(mode) && permission instanceof NetPermission && permission.getName().equals("setProxySelector")) {
            throw new SecurityException("Proxy selector replacement denied");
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

    @Override public void checkSetFactory() {
        // Keep the default Socket implementation that performs the nested check. Other
        // factories, including MapTool's native URL handlers, retain their existing policy.
        if ("client".equals(mode) && ClientSocketPath.STACK.getCallerClass() == Socket.class) {
            throw new SecurityException("Socket factory replacement denied");
        }
        super.checkSetFactory();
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

    /** Permit one synchronous native SocketConnection.open on the supervisor's loopback endpoint. */
    public static void allowClientConnection() {
        requireMode("client");
        var guard = (IsolatedNetworkGuard) System.getSecurityManager();
        synchronized (guard) {
            if (guard.clientArmed) throw new SecurityException("Additional client connection denied");
            if (ProxySelector.getDefault() != null) throw new SecurityException("Direct client connection required");
            guard.clientArmed = true;
            guard.connecting = Thread.currentThread();
        }
    }

    /** Additional one-way restriction for the offline check-sequence test. */
    static void abortClientConnectionAfterChecksForTest() {
        requireMode("client");
        var guard = (IsolatedNetworkGuard) System.getSecurityManager();
        synchronized (guard) {
            if (guard.clientArmed) throw new SecurityException("Client connection already armed");
            guard.abortClientConnectionForTest = true;
        }
    }

    static final class PreConnectTestAbort extends SecurityException {
        PreConnectTestAbort() { super("Offline pre-connect stop"); }
    }

    public static void closeClientAccess() {
        requireMode("client");
        var guard = (IsolatedNetworkGuard) System.getSecurityManager();
        synchronized (guard) {
            guard.connecting = null;
        }
    }

    @Override public synchronized void checkConnect(String host, int port) {
        // A numeric loopback address may be resolved locally for bind/getLocalAddress.
        if (!"127.0.0.1".equals(host)) throw new SecurityException("Egress denied");
        if (port == -1) return;
        if (connecting != Thread.currentThread() || port != clientPort) throw new SecurityException("Egress denied");

        // Java 21's Socket(String,int) checks once in Socket.connect and once in the
        // adjacent SocksSocketImpl.connect. A second outer check or another socket API
        // must not spend the grant. Match the actual JDK classes and overloads in order.
        var frames = ClientSocketPath.STACK.walk(stack -> stack.skip(1).limit(5).toList());
        int start = clientConnectChecked ? 1 : 0;
        if (frames.size() < start + 4
                || (clientConnectChecked && !matches(frames.get(0), ClientSocketPath.SOCKS_SOCKET_IMPL, "connect", "(Ljava/net/SocketAddress;I)V"))
                || !matches(frames.get(start), Socket.class, "connect", "(Ljava/net/SocketAddress;I)V")
                || !matches(frames.get(start + 1), Socket.class, "connect", "(Ljava/net/SocketAddress;)V")
                || !matches(frames.get(start + 2), Socket.class, "<init>", "(Ljava/net/SocketAddress;Ljava/net/SocketAddress;Z)V")
                || !matches(frames.get(start + 3), Socket.class, "<init>", "(Ljava/lang/String;I)V")) {
            throw new SecurityException("Egress denied");
        }
        if (clientConnectChecked) {
            connecting = null;
            if (abortClientConnectionForTest) throw new PreConnectTestAbort();
        } else {
            clientConnectChecked = true;
        }
    }

    private static boolean matches(StackWalker.StackFrame frame, Class<?> type, String method, String descriptor) {
        return frame.getDeclaringClass() == type && frame.getMethodName().equals(method)
                && frame.getDescriptor().equals(descriptor);
    }

    @Override public void checkConnect(String host, int port, Object context) {
        checkConnect(host, port);
    }
}
