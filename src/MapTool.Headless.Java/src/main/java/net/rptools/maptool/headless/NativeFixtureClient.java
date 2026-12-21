// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.lang.reflect.Proxy;
import java.awt.EventQueue;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.server.ServerCommand;

/** Synthetic session with no socket or transmitting server-command delegate. */
final class NativeFixtureClient extends MapToolClient {
    record Attempt(String operation, List<Object> arguments) {}
    private final List<Attempt> attempts;
    private final ServerCommand commands;

    NativeFixtureClient() throws java.security.GeneralSecurityException {
        this(new CopyOnWriteArrayList<>());
    }

    private NativeFixtureClient(List<Attempt> attempts) throws java.security.GeneralSecurityException {
        super(new LocalPlayer("native-fixture", "fixture"), failingConnection(attempts));
        this.attempts = attempts;
        commands = (ServerCommand) Proxy.newProxyInstance(
                ServerCommand.class.getClassLoader(), new Class<?>[]{ServerCommand.class},
                (proxy, method, args) -> {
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
