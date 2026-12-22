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
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.server.ServerCommand;

/** Synthetic session with no socket or transmitting server-command delegate. */
final class NativeFixtureClient extends MapToolClient implements NativeRehearsalClient {
    record Attempt(String operation, List<Object> arguments) {}

    /** Opt-in effect contract for a socket-free, disposable ordinary initialization. */
    interface Rehearsal {
        void beforeWrite(String type, String namespace, String property);
        void acceptWrite(String type, String namespace, GameDataValueDto value);
        void afterWrite();
        void withholdFunction(String name, List<Object> args, boolean deferred, Collection<String> targets);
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
