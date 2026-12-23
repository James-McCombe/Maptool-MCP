// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonParser;
import java.awt.EventQueue;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.clientserver.ActivityListener;
import net.rptools.clientserver.simple.DisconnectHandler;
import net.rptools.clientserver.simple.MessageHandler;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.data.DataType;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.UpdateDataMsg;

import static net.rptools.maptool.headless.NativeRegistrationTests.*;

/** First-write evidence on a synthetic ordinary callback, with no connected rehearsal grant. */
public final class NativeGameplayReadinessTests {
    private static final String TYPE = "addon:";
    private static final String DATA_NAMESPACE = "fixture.registration";
    private static final String PROPERTY = "first";
    private static final String FLAG = "internal:needsInit";
    private static final String JSON = "{\"alpha\":1,\"beta\":2}";
    private static final String REORDERED = "{\"beta\":2,\"alpha\":1}";
    private static final String ORIGINAL = "{\"prior\":true}";

    public static void main(String[] args) {
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(45_000); } catch (InterruptedException ignored) { return; }
            System.err.println("UNCERTAIN first-write fixture exceeded shutdown deadline");
            Runtime.getRuntime().halt(2);
        });
        int exit = 1;
        try {
            IsolatedNetworkGuard.requireMode("offline");
            check(IsolatedPreferencesFactory.isActive(), "Isolated in-memory preferences required");
            check(args.length == 1, "One fixed diagnostic scenario required");
            run(args[0]);
            System.out.println("PASS first-write " + args[0]);
            exit = 0;
        } catch (Throwable error) {
            error.printStackTrace();
        } finally {
            System.exit(exit);
        }
    }

    private static void run(String scenario) throws Exception {
        check(List.of("success", "pre-write-reject", "reordered-json", "dispatch-error", "post-command-error").contains(scenario),
                "Known first-write diagnostic scenario");
        var effects = new Effects(scenario);
        var client = startFixture("false-flag", new NativeFixtureClient(effects));
        var store = new DataStoreManager().getDefaultDataStoreForRemoteUpdate();
        try {
            store.setJsonObjectProperty(TYPE, DATA_NAMESPACE, PROPERTY, JsonParser.parseString(ORIGINAL).getAsJsonObject())
                    .get(5, TimeUnit.SECONDS);
            store.setStringProperty(TYPE, DATA_NAMESPACE, "preserve", "unchanged").get(5, TimeUnit.SECONDS);
            check(store.getProperty(TYPE, DATA_NAMESPACE, FLAG).get(5, TimeUnit.SECONDS).getDataType() == DataType.BOOLEAN
                    && !store.getProperty(TYPE, DATA_NAMESPACE, FLAG).get(5, TimeUnit.SECONDS).asBoolean(),
                    "Present Boolean false flag before callback");

            String property = scenario.equals("pre-write-reject") ? "unexpected" : PROPERTY;
            String callback = "[h:setLibProperty('" + property + "', '" + JSON + "', '" + NAMESPACE + "')]"
                    + "[h:execFunction('abs','[]',1,'self')]";
            var parameters = prepare(archive(Map.of("library/mtscript/public/init.mts", callback)));
            var initialization = new AtomicReference<NativeExecution.Initialization>();
            var authorization = new AtomicReference<NativeExecution.Authorization>();
            EventQueue.invokeAndWait(() -> {
                authorization.set(NativeExecution.authorize(client, parameters,
                        Set.of(NativeAddOns.resolve(NAMESPACE, parameters.get("assetKey").getAsString()))));
                initialization.set(NativeExecution.initialize(authorization.get()));
                check(!NativeExecution.executionReady(authorization.get()), "Initialization has no execution readiness");
            });

            var result = initialization.get();
            boolean success = scenario.equals("success");
            Throwable failure = null;
            try { result.completion().get(25, TimeUnit.SECONDS); }
            catch (ExecutionException error) { failure = error.getCause(); }
            if (success && failure != null) throw new AssertionError("Synthetic callback failed", failure);
            check(success == (failure == null) && result.nativeFinished(), "Native callback settled");
            check(result.state() == (success ? NativeExecution.State.READY : NativeExecution.State.FAILED),
                    "Expected local initialization state");

            var expected = switch (scenario) {
                case "success" -> List.of("script-write", "armed", "notification", "encoded", "matched",
                        "dispatch-entered", "dispatch-returned", "command-returned", "completed", "withheld");
                case "pre-write-reject" -> List.of("script-write", "pre-write-rejected");
                case "reordered-json" -> List.of("script-write", "armed", "notification", "encoded", "exact-frame-rejected");
                case "dispatch-error" -> List.of("script-write", "armed", "notification", "encoded", "matched", "dispatch-entered");
                case "post-command-error" -> List.of("script-write", "armed", "notification", "encoded", "matched",
                        "dispatch-entered", "dispatch-returned", "command-returned", "completion-rejected");
                default -> throw new AssertionError("Unknown diagnostic scenario");
            };
            check(effects.stages().equals(expected), "Exact bounded first-write stages");
            check(client.attempts().size() == (scenario.equals("reordered-json") || scenario.equals("dispatch-error") ? 1 : 0),
                    "Rejected notification recorded once; no retry or other outbound attempt");
            var local = store.getProperty(TYPE, DATA_NAMESPACE, PROPERTY).get(5, TimeUnit.SECONDS);
            check(local.getDataType() == DataType.JSON_OBJECT && local.asJsonObject().equals(JsonParser.parseString(
                    scenario.equals("pre-write-reject") ? ORIGINAL : JSON)), "Native local value after callback");
            check(!store.hasProperty(TYPE, DATA_NAMESPACE, "unexpected").get(5, TimeUnit.SECONDS), "Unexpected property preserved absent");
            check(store.getProperty(TYPE, DATA_NAMESPACE, "preserve").get(5, TimeUnit.SECONDS).asString().equals("unchanged"),
                    "Unrelated property preserved");
            var flag = store.getProperty(TYPE, DATA_NAMESPACE, FLAG).get(5, TimeUnit.SECONDS);
            check(flag.getDataType() == DataType.BOOLEAN && !flag.asBoolean(), "Native false flag preserved");
            check(result.dispatchAttempts().size() == (success ? 1 : 0), "Failed write stops deferred callback request");
            if (success) {
                check(result.dispatchAttempts().getFirst().state() == NativeDispatch.State.WITHHELD,
                        "Successful write permits only the withheld synthetic self-call");
            }
            EventQueue.invokeAndWait(() -> check(!NativeExecution.executionReady(authorization.get()),
                    "Synthetic completion never opens the execution gate"));

            // A failed delegate return leaves the hypothetical delivery outcome unknown.
            // Even a successful delegate return cannot settle peer application or later callback completion.
            System.out.println("First-write " + scenario + " stages=" + effects.stages()
                    + " nativeState=" + result.state() + " nativeFinished=" + result.nativeFinished()
                    + " nativeUncertain=" + result.uncertain());
        } finally {
            EventQueue.invokeAndWait(NativeLibraryAssets::close);
            NativeLibraryAssets.awaitVerificationCleanup();
            client.close();
            effects.close();
        }
    }

    private static byte[] frame(GameDataValueDto value) {
        return Message.newBuilder().setUpdateDataMsg(UpdateDataMsg.newBuilder().setType(TYPE)
                .setNamespace(DATA_NAMESPACE).setValue(value)).build().toByteArray();
    }

    private static final class Effects implements NativeFixtureClient.Rehearsal {
        private final String scenario;
        private final GameDataValueDto expected;
        private final MapToolClient encoder;
        private final List<String> stages = new ArrayList<>();
        private byte[] armedFrame;

        Effects(String scenario) throws Exception {
            this.scenario = scenario;
            expected = GameDataValueDto.newBuilder().setName(PROPERTY)
                    .setJsonValue(scenario.equals("reordered-json") ? REORDERED : JSON).build();
            // This separate unstarted instance exists only to exercise the pinned native
            // ServerCommandClientImpl encoder. It can never become MapTool's active client.
            // The state stub permits that encoder's synchronous call to a capture-only sink.
            encoder = new MapToolClient(new LocalPlayer("fixture-first-write-encoder", "fixture"), new CaptureConnection(this)) {
                @Override public State getState() { return State.Connected; }
            };
        }

        synchronized List<String> stages() { return List.copyOf(stages); }

        @Override public synchronized void beforeWrite(String type, String namespace, String property) {
            check(EventQueue.isDispatchThread() && stages.isEmpty(), "First script write enters on EDT");
            check(TYPE.equals(type) && DATA_NAMESPACE.equals(namespace), "Fixed fixture address");
            stages.add("script-write");
            if (!PROPERTY.equals(property)) {
                stages.add("pre-write-rejected");
                throw new IllegalStateException("Unexpected first fixture write");
            }
            stages.add("armed");
        }

        @Override public synchronized void acceptWrite(String type, String namespace, GameDataValueDto value) {
            check(stages.equals(List.of("script-write", "armed")), "One paired native notification");
            check(TYPE.equals(type) && DATA_NAMESPACE.equals(namespace) && PROPERTY.equals(value.getName()),
                    "Native notification address matches pending write");
            check(value.getValueCase() == GameDataValueDto.ValueCase.JSON_VALUE,
                    "Native notification preserves JSON type");
            check(JsonParser.parseString(value.getJsonValue()).equals(JsonParser.parseString(expected.getJsonValue())),
                    "Typed JSON values equivalent independently of raw key order");
            stages.add("notification");
            armedFrame = frame(value);
            encoder.getServerCommand().updateData(type, namespace, value);
            stages.add("command-returned");
        }

        synchronized void encoded(byte[] bytes) {
            check(armedFrame != null && Arrays.equals(bytes, armedFrame), "Exact native frame equals armed notification");
            armedFrame = null;
            stages.add("encoded");
            if (!Arrays.equals(bytes, frame(expected))) {
                check(scenario.equals("reordered-json"), "Unexpected native frame mismatch");
                stages.add("exact-frame-rejected");
                throw new IllegalStateException("Exact fixture frame differs despite typed equivalence");
            }
            stages.add("matched");
            stages.add("dispatch-entered");
            if (scenario.equals("dispatch-error")) throw new IllegalStateException("Synthetic delegate failed after entry");
            stages.add("dispatch-returned");
        }

        @Override public synchronized void afterWrite() {
            check(stages.getLast().equals("command-returned") && armedFrame == null, "Completion follows dispatch and command return");
            if (scenario.equals("post-command-error")) {
                stages.add("completion-rejected");
                throw new IllegalStateException("Synthetic completion rejected after command returned");
            }
            stages.add("completed");
        }

        @Override public synchronized void withholdFunction(String name, List<Object> args, boolean deferred,
                                                             Collection<String> targets) {
            check(stages.getLast().equals("completed") && name.equals("abs") && args.isEmpty() && deferred
                    && List.copyOf(targets).equals(List.of("self")), "Only fixed synthetic self-call withheld after completion");
            stages.add("withheld");
        }

        void close() { encoder.close(); }
    }

    /** No start, handshake, socket, delivery receiver or arbitrary frame handling. */
    private static final class CaptureConnection implements Connection {
        private final Effects effects;

        CaptureConnection(Effects effects) { this.effects = effects; }

        @Override public void sendMessage(Object channel, byte[] bytes) {
            check(channel == null && bytes != null, "One native application frame");
            effects.encoded(bytes.clone());
        }

        @Override public void open() { throw new AssertionError("Capture-only transport must never open"); }
        @Override public void close() {}
        @Override public boolean isAlive() { return false; }
        @Override public String getId() { return "fixture-first-write-encoder"; }
        @Override public String getError() { return null; }
        @Override public void addMessageHandler(MessageHandler handler) {}
        @Override public void removeMessageHandler(MessageHandler handler) {}
        @Override public void addDisconnectHandler(DisconnectHandler handler) {}
        @Override public void removeDisconnectHandler(DisconnectHandler handler) {}
        @Override public void addActivityListener(ActivityListener listener) {}
        @Override public void removeActivityListener(ActivityListener listener) {}
    }
}
