// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.io.BufferedReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.Message;

import static net.rptools.maptool.headless.NativeRegistrationTests.*;

/** A real ordinary native callback, real encoder and hosted writer evidence, with no socket. */
public final class IsolatedDatastoreCallbackTests {
    private static final String REORDERED = "{\"beta\":2,\"alpha\":3}";
    private static final String WITHHELD = "[h:execFunction('abs','[]',1,'self')]";

    private IsolatedDatastoreCallbackTests() {}

    public static void main(String[] args) {
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(45_000); }
            catch (InterruptedException stopped) { return; }
            Runtime.getRuntime().halt(2);
        });
        int exit = 1;
        boolean export = args.length == 1 && args[0].equals("export");
        PrintStream output = System.out;
        PrintStream errors = System.err;
        if (export) {
            // Export only the bounded typed synthetic update after successful cleanup.
            System.setErr(new PrintStream(OutputStream.nullOutputStream()));
            System.setOut(System.err);
        }
        try {
            IsolatedNetworkGuard.requireMode("offline");
            require(IsolatedPreferencesFactory.isActive() && Boolean.getBoolean("maptool.stageOne"));
            require(args.length == 1 && List.of("changed", "identical", "wrong-target", "reordered", "duplicate",
                    "late", "delegate-error", "export", "transfer-checks").contains(args[0]));
            if (export) {
                byte[] capturedFrame = run("changed");
                output.println("SYNTHETIC_CALLBACK_FRAME " + DatastoreCallbackTransfer.encode(capturedFrame));
                output.flush();
                require(!output.checkError());
            } else if (args[0].equals("transfer-checks")) {
                transferChecks();
                System.out.println("PASS isolated callback transfer checks");
            } else {
                run(args[0]);
                System.out.println("PASS isolated datastore callback " + args[0]);
            }
            exit = 0;
        } catch (Throwable failure) {
            if (export) errors.println("Synthetic callback export failed");
            else failure.printStackTrace(); // All inputs are fixed synthetic values.
        }
        System.exit(exit);
    }

    private static byte[] run(String scenario) throws Exception {
        var effects = new Effects(scenario);
        var client = startFixture(DatastoreFixture.data(scenario.equals("identical")), new NativeFixtureClient(effects));
        var manager = new DataStoreManager();
        try {
            DatastoreFixture.assertData(manager.toDto().get(5, TimeUnit.SECONDS), scenario.equals("identical"));
            var campaign = new AtomicReference<CampaignDto>();
            EventQueue.invokeAndWait(() -> {
                // A bare Zone has no background paint and cannot serialize until it is set.
                // Use the same synthetic color as the existing gameplay fixture.
                client.getCampaign().getZones().getFirst().setBackgroundPaint(new DrawableColorPaint(0));
                campaign.set(client.getCampaign().toDto());
            });
            String property = scenario.equals("wrong-target") ? "unexpected" : DatastoreFixture.PROPERTY;
            String json = scenario.equals("reordered") ? REORDERED : DatastoreFixture.AFTER_JSON;
            String write = "[h:setLibProperty('" + property + "','" + json + "','" + DatastoreFixture.NAMESPACE + "')]";
            String script = write + (scenario.equals("duplicate") ? write : "") + WITHHELD;
            var archive = archiveEntries(Map.of(
                    "library.json", "{\"namespace\":\"" + DatastoreFixture.NAMESPACE + "\",\"version\":\"1\",\"allowsUriAccess\":true}",
                    "events.json", "{\"events\":[{\"name\":\"onInit\",\"mts\":\"init\"}]}",
                    "library/mtscript/public/init.mts", script));
            var parameters = prepare(DatastoreFixture.NAMESPACE, archive);
            var authorization = new AtomicReference<NativeExecution.Authorization>();
            var initialization = new AtomicReference<NativeExecution.Initialization>();
            EventQueue.invokeAndWait(() -> {
                authorization.set(NativeExecution.authorize(client, parameters, Set.of(NativeAddOns.resolve(
                        DatastoreFixture.NAMESPACE, parameters.get("assetKey").getAsString()))));
                initialization.set(NativeExecution.initialize(authorization.get()));
                require(!NativeExecution.executionReady(authorization.get()));
            });
            var result = initialization.get();
            var evidence = effects.evidence;
            boolean succeeds = List.of("changed", "identical", "late").contains(scenario);
            Throwable callbackFailure = null;
            try { result.completion().get(25, TimeUnit.SECONDS); }
            catch (ExecutionException failure) { callbackFailure = failure.getCause(); }
            if (succeeds && callbackFailure != null) throw new AssertionError("Synthetic callback failed", callbackFailure);
            require(succeeds == (callbackFailure == null) && result.nativeFinished() && !result.uncertain());
            require(result.state() == (succeeds ? NativeExecution.State.READY : NativeExecution.State.FAILED));
            if (succeeds) {
                evidence.scriptReturned();
                evidence.complete();
                require(evidence.completeLocally() && effects.withheld);
                require(result.dispatchAttempts().size() == 1
                        && result.dispatchAttempts().getFirst().state() == NativeDispatch.State.WITHHELD);
            } else require(result.dispatchAttempts().isEmpty() && !effects.withheld);
            EventQueue.invokeAndWait(() -> {
                require(NativeExecution.activeCallbackInitialization() == null
                        && !NativeExecution.executionReady(authorization.get()));
                require(client.getCampaign().toDto().equals(campaign.get()));
            });

            boolean attempted = !List.of("wrong-target", "reordered").contains(scenario);
            boolean returned = attempted && !scenario.equals("delegate-error");
            var report = evidence.report();
            assertFlag(report, "armed", !scenario.equals("wrong-target"));
            assertFlag(report, "notification", !scenario.equals("wrong-target"));
            assertFlag(report, "encoded", !scenario.equals("wrong-target"));
            assertFlag(report, "exactNotification", !scenario.equals("wrong-target"));
            assertFlag(report, "exactBaseline", attempted);
            assertFlag(report, "typedEquivalent", !scenario.equals("wrong-target"));
            assertFlag(report, "delegateEntered", attempted);
            assertFlag(report, "delegateReturned", returned);
            assertFlag(report, "commandReturned", returned);
            assertFlag(report, "scriptReturned", succeeds);
            assertFlag(report, "callbackTransferReturned", false);
            assertFlag(report, "completed", succeeds);
            assertFlag(report, "uncertain", List.of("duplicate", "delegate-error").contains(scenario));
            String expectedFailure = switch (scenario) {
                case "wrong-target" -> "pre-write-target";
                case "reordered" -> "frame-baseline";
                case "duplicate" -> "arm";
                case "delegate-error" -> "delegate-error";
                default -> "none";
            };
            require(report.get("failureStage").getAsString().equals(expectedFailure));
            require(effects.captureAttempts == (scenario.equals("wrong-target") ? 0 : 1));
            require(effects.writeCompletions == (returned ? 1 : 0));
            require(client.attempts().size() == (List.of("reordered", "delegate-error").contains(scenario) ? 1 : 0));
            assertLocalData(manager, scenario);

            if (scenario.equals("late")) {
                // Simulate a native command arriving after the callback's pending write was cleared.
                // The active fixture must reject it before invoking the capture encoder again.
                denied(() -> client.getServerCommand().updateData(DatastoreFixture.TYPE, DatastoreFixture.NAMESPACE,
                        DatastoreFixture.value(true)));
                EventQueue.invokeAndWait(() -> {
                    require(NativeExecution.state(authorization.get()) == NativeExecution.State.STALE
                            && !NativeExecution.executionReady(authorization.get()));
                    require(client.attempts().size() == 1 && effects.captureAttempts == 1);
                });
                assertLocalData(manager, scenario);
            }
        } finally {
            EventQueue.invokeAndWait(NativeLibraryAssets::close);
            NativeLibraryAssets.awaitVerificationCleanup();
            client.close();
            effects.encoder.close();
        }
        return effects.capturedFrame == null ? null : effects.capturedFrame.clone();
    }

    private static void transferChecks() throws Exception {
        byte[] frame = DatastoreFixture.update().toByteArray();
        String encoded = DatastoreCallbackTransfer.encode(frame);
        String control = "RUN " + encoded;
        require(Arrays.equals(frame, DatastoreCallbackTransfer.decodeRun(control, true)));
        require(DatastoreCallbackTransfer.message(frame).equals(DatastoreFixture.update()));
        require(DatastoreCallbackTransfer.readControl(new BufferedReader(new StringReader(control + "\r\n")),
                DatastoreCallbackTransfer.CONTROL_LENGTH).equals(control));
        require(DatastoreCallbackTransfer.readControl(new BufferedReader(new StringReader(control + "\n")),
                DatastoreCallbackTransfer.CONTROL_LENGTH).equals(control));
        for (String malformed : List.of("RUN", control + "=", control + " ", control.substring(0, control.length() - 1),
                "run " + encoded, "RUN " + "!" + encoded.substring(1))) {
            denied(() -> DatastoreCallbackTransfer.decodeRun(malformed, true));
        }
        denied(() -> DatastoreCallbackTransfer.decodeRun(control, false));
        var reordered = DatastoreFixture.update(DatastoreFixture.value(true).toBuilder().setJsonValue(REORDERED).build());
        denied(() -> DatastoreCallbackTransfer.decodeRun("RUN " + Base64.getEncoder().encodeToString(reordered.toByteArray()), true));
        var wrong = DatastoreFixture.update(DatastoreFixture.value(true).toBuilder().setName("other").build());
        denied(() -> DatastoreCallbackTransfer.decodeRun("RUN " + Base64.getEncoder().encodeToString(wrong.toByteArray()), true));
        denied(() -> DatastoreCallbackTransfer.decodeRun("RUN " + Base64.getEncoder().encodeToString(new byte[frame.length]), true));
        for (String malformed : List.of(control, control + "x\n", control + "\rX")) {
            try {
                DatastoreCallbackTransfer.readControl(new BufferedReader(new StringReader(malformed)),
                        DatastoreCallbackTransfer.CONTROL_LENGTH);
                throw new AssertionError("Unexpected incomplete or oversized callback control");
            } catch (IllegalStateException expected) { /* Rejected before any native operation. */ }
        }

        var unarmed = new DatastoreWriteEvidence();
        denied(unarmed::callbackTransferReturned);
        var premature = new DatastoreWriteEvidence();
        premature.arm();
        denied(premature::callbackTransferReturned);

        var evidence = new DatastoreWriteEvidence();
        evidence.arm();
        var message = DatastoreCallbackTransfer.message(DatastoreCallbackTransfer.decodeRun(control, true));
        var update = message.getUpdateDataMsg();
        evidence.acceptNotification(update.getType(), update.getNamespace(), update.getValue());
        evidence.encoded(frame);
        evidence.beforeDelegate(message);
        evidence.afterDelegate(message);
        evidence.commandReturned();
        evidence.callbackTransferReturned();
        evidence.complete();
        require(evidence.completeLocally());
        assertFlag(evidence.report(), "callbackTransferReturned", true);
        assertFlag(evidence.report(), "scriptReturned", false);
        denied(evidence::callbackTransferReturned);
        denied(evidence::scriptReturned);
    }

    private static void assertLocalData(DataStoreManager manager, String scenario) throws Exception {
        var actual = manager.toDto().get(5, TimeUnit.SECONDS);
        if (scenario.equals("reordered")) {
            // Confirm the native local representation separately from the outbound exact rejection.
            var namespace = actual.getData(0).toBuilder();
            for (int i = 0; i < namespace.getValuesCount(); i++) {
                var value = namespace.getValues(i);
                if (value.getName().equals(DatastoreFixture.PROPERTY)) {
                    require(value.equals(DatastoreFixture.value(true).toBuilder().setJsonValue(REORDERED).build()));
                    namespace.setValues(i, DatastoreFixture.value(true));
                }
            }
            actual = actual.toBuilder().setData(0, namespace).build();
        }
        DatastoreFixture.assertData(actual, !scenario.equals("wrong-target"));
    }

    private static final class Effects implements NativeFixtureClient.Rehearsal {
        private final String scenario;
        private final DatastoreWriteEvidence evidence = new DatastoreWriteEvidence();
        private final MapToolClient encoder;
        private byte[] capturedFrame;
        private int captureAttempts, writeCompletions;
        private boolean withheld;

        Effects(String scenario) throws Exception {
            this.scenario = scenario;
            // The unstarted secondary object supplies only the pinned native encoder. The
            // connection can never open and admits only the single exact update to a local sink.
            var capture = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "sendMessage" -> {
                            // Preserve the pinned Connection.sendMessage(byte[]) default, which
                            // delegates to sendMessage(null, bytes) before the sink sees a frame.
                            if (method.isDefault()) yield InvocationHandler.invokeDefault(proxy, method, args);
                            capture(args);
                            yield null;
                        }
                        case "getId" -> "fixture-datastore-callback-encoder";
                        case "isAlive" -> false;
                        case "getError", "close", "addMessageHandler", "removeMessageHandler", "addDisconnectHandler",
                                "removeDisconnectHandler", "addActivityListener", "removeActivityListener" -> null;
                        default -> throw new AssertionError("Capture-only encoder cannot open or receive");
                    });
            encoder = new MapToolClient(new LocalPlayer("fixture-datastore-callback-encoder", "fixture"), capture) {
                @Override public State getState() { return State.Connected; }
            };
        }

        @Override public synchronized void beforeWrite(String type, String namespace, String property) {
            require(EventQueue.isDispatchThread() && NativeExecution.activeCallbackInitialization() != null
                    && MapTool.getClient() != encoder && MapTool.getClient().getState() == MapToolClient.State.New);
            if (!(DatastoreFixture.TYPE.equals(type) && DatastoreFixture.NAMESPACE.equals(namespace)
                    && DatastoreFixture.PROPERTY.equals(property))) throw evidence.fail("pre-write-target");
            evidence.arm();
        }

        @Override public synchronized void acceptWrite(String type, String namespace, GameDataValueDto value) {
            evidence.acceptNotification(type, namespace, value);
            encoder.getServerCommand().updateData(type, namespace, value);
            evidence.commandReturned();
        }

        private synchronized void capture(Object[] args) throws Exception {
            require(args.length == 2 && args[0] == null && args[1] instanceof byte[]);
            captureAttempts++;
            byte[] frame = ((byte[]) args[1]).clone();
            evidence.encoded(frame); // Same byte admission as IsolatedDatastoreTransport.
            var message = Message.parseFrom(frame);
            evidence.beforeDelegate(message);
            if (scenario.equals("delegate-error")) throw evidence.fail("delegate-error");
            // The exact frame merely enters and leaves the capture-only sink.
            evidence.afterDelegate(message);
            capturedFrame = frame;
        }

        @Override public synchronized void afterWrite() {
            require(EventQueue.isDispatchThread() && NativeExecution.activeCallbackInitialization() != null
                    && evidence.commandCompletion().isDone() && !evidence.commandCompletion().isCompletedExceptionally());
            writeCompletions++;
        }

        @Override public synchronized void withholdFunction(String name, List<Object> args, boolean deferred,
                                                             Collection<String> targets) {
            require(writeCompletions == 1 && !withheld && name.equals("abs") && args.isEmpty() && deferred
                    && List.copyOf(targets).equals(List.of("self")));
            withheld = true;
        }
    }

    private static void assertFlag(JsonObject report, String name, boolean expected) {
        check(report.get(name).getAsBoolean() == expected, "Unexpected datastore evidence flag " + name);
    }

    private static void denied(Runnable action) {
        try { action.run(); }
        catch (IllegalStateException expected) { return; }
        throw new AssertionError("Unexpected late native notification admission");
    }

    private static void require(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected isolated datastore callback state");
    }
}
