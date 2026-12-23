// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.lang.reflect.Proxy;
import java.awt.EventQueue;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.ServerCommandClientImpl;
import net.rptools.maptool.model.InitiativeList;
import net.rptools.maptool.model.TextMessage;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.server.ServerCommand;

/** Rehearsal session with no socket or transmitting server-command delegate. */
sealed class NativeFixtureClient extends MapToolClient implements NativeRehearsalClient
        permits NativeFixtureClient.Pursuit {
    record Attempt(String operation, List<Object> arguments) {}

    /** Opt-in effect contract for a socket-free, disposable ordinary initialization. */
    interface Rehearsal {
        void beforeWrite(String type, String namespace, String property);
        void acceptWrite(String type, String namespace, GameDataValueDto value);
        void afterWrite();
        void withholdFunction(String name, List<Object> args, boolean deferred, Collection<String> targets);
    }

    // Only this socket-free profile can enter a bounded token delta scope after ordinary
    // initialization. Retain the default-deny command proxy even then. The stock sender
    // can perform local peer execution before checking whether the connection is alive.
    static final class Pursuit extends NativeFixtureClient implements NativeTokenDeltas.Fixture {
        private volatile ServerCommandClientImpl sink;

        Pursuit(Rehearsal rehearsal) throws java.security.GeneralSecurityException {
            super(java.util.Objects.requireNonNull(rehearsal));
            requireOffline();
        }

        private void requireOffline() {
            if (!"offline".equals(System.getProperty("isolated.mode"))
                    || !"pf2e-pursuit".equals(System.getProperty("isolated.fixture.profile"))
                    || getState() != State.New || getConnection().isAlive() || !attempts().isEmpty())
                throw new IllegalStateException("Offline fixture is not available");
        }

        void bind(ServerCommandClientImpl sender) {
            requireOffline();
            if (!EventQueue.isDispatchThread() || sink != null || sender == null)
                throw new IllegalStateException("Invalid offline command sink");
            sink = sender;
        }

        ServerCommandClientImpl deltaSender() {
            requireOffline();
            return sink;
        }
    }

    private final List<Attempt> attempts;
    private final ServerCommand commands;
    private final Rehearsal rehearsal;
    private record WriteTarget(String type, String namespace, String property) {}
    private WriteTarget pendingWrite;
    private boolean writeAccepted;

    NativeFixtureClient() throws java.security.GeneralSecurityException {
        this((Rehearsal) null);
    }

    NativeFixtureClient(Rehearsal rehearsal) throws java.security.GeneralSecurityException {
        this(new CopyOnWriteArrayList<>(), rehearsal);
    }

    private NativeFixtureClient(List<Attempt> attempts, Rehearsal rehearsal)
            throws java.security.GeneralSecurityException {
        super(new LocalPlayer("native-fixture", "fixture"), failingConnection(attempts));
        this.attempts = attempts;
        this.rehearsal = rehearsal;
        commands = (ServerCommand) Proxy.newProxyInstance(
                ServerCommand.class.getClassLoader(), new Class<?>[]{ServerCommand.class},
                (proxy, method, args) -> {
                    if (this instanceof Pursuit pursuit && pursuit.sink != null) {
                        try {
                            var sink = pursuit.deltaSender();
                            if (method.getName().equals("message") && args.length == 1
                                    && args[0] instanceof TextMessage message) {
                                sink.message(message);
                                return null;
                            }
                            if (method.getName().equals("updateInitiative") && args.length == 2
                                    && args[0] instanceof InitiativeList list && args[1] == null) {
                                sink.updateInitiative(list, null);
                                return null;
                            }
                        } catch (RuntimeException | Error rejected) {
                            record(attempts, method.getName(), null);
                            throw rejected;
                        }
                        record(attempts, method.getName(), null);
                        throw new IllegalStateException("Unexpected offline callback command");
                    }
                    if (rehearsal != null && method.getName().equals("updateData")
                            && args != null && args.length == 3 && args[0] instanceof String type
                            && args[1] instanceof String namespace && args[2] instanceof GameDataValueDto value) {
                        try {
                            // Native datastore writes have already applied locally. There is no
                            // transmitting command delegate and no additional store update here.
                            acceptWrite(type, namespace, value);
                            return null;
                        } catch (RuntimeException rejected) {
                            record(attempts, method.getName(), args);
                            throw rejected;
                        }
                    }
                    record(attempts, method.getName(), args);
                    throw new IllegalStateException("Fixture outbound command rejected: " + method.getName());
                });
    }

    @Override public ServerCommand getServerCommand() {
        return commands;
    }

    List<Attempt> attempts() {
        return List.copyOf(attempts);
    }

    void rejectDispatch() {
        record(attempts, "dispatch", null);
        throw new IllegalStateException("Peer or deferred execution outside initialization");
    }

    @Override public Rehearsal rehearsal() { return rehearsal; }

    @Override public synchronized void beforeWrite(String type, String namespace, String property) {
        if (rehearsal == null || pendingWrite != null || !attempts.isEmpty())
            throw new IllegalStateException("Fixture write cannot be armed");
        rehearsal.beforeWrite(type, namespace, property);
        pendingWrite = new WriteTarget(type, namespace, property);
        writeAccepted = false;
    }

    private synchronized void acceptWrite(String type, String namespace, GameDataValueDto value) {
        if (!attempts.isEmpty() || writeAccepted
                || !new WriteTarget(type, namespace, value.getName()).equals(pendingWrite)) {
            throw new IllegalStateException("Fixture command does not match the pending write");
        }
        rehearsal.acceptWrite(type, namespace, value);
        writeAccepted = true;
    }

    @Override public synchronized void afterWrite() {
        if (pendingWrite == null || !writeAccepted || !attempts.isEmpty())
            throw new IllegalStateException("Fixture native write was not acknowledged exactly once");
        rehearsal.afterWrite();
        cancelPendingWrite();
    }

    @Override public synchronized void cancelPendingWrite() {
        pendingWrite = null;
        writeAccepted = false;
    }

    private static void record(List<Attempt> attempts, String operation, Object[] args) {
        attempts.add(new Attempt(operation, args == null ? List.of()
                : Collections.unmodifiableList(Arrays.asList(args.clone()))));
        EventQueue.invokeLater(NativeExecution::invalidateStale);
    }

    private static Connection failingConnection(List<Attempt> attempts) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getId" -> "native-fixture";
                    case "isAlive" -> false;
                    case "getError", "close", "addMessageHandler", "removeMessageHandler",
                            "addDisconnectHandler", "removeDisconnectHandler",
                            "addActivityListener", "removeActivityListener" -> null;
                    default -> {
                        record(attempts, method.getName(), args);
                        throw new IllegalStateException("Fixture transport rejected: " + method.getName());
                    }
                });
    }
}

/** The scoped ordinary-initialization effect gate shared by the isolated fixture clients. */
interface NativeRehearsalClient {
    NativeFixtureClient.Rehearsal rehearsal();
    void beforeWrite(String type, String namespace, String property);
    void afterWrite();
    void cancelPendingWrite();
}
