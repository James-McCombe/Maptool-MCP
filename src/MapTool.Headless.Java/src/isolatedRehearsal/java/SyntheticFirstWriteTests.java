// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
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
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.InvalidDataOperation;
import net.rptools.maptool.model.gamedata.MTScriptDataConversion;
import net.rptools.maptool.model.gamedata.data.DataType;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.gamedata.proto.GameDataDto;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.UpdateDataMsg;

import static net.rptools.maptool.headless.IsolatedPf2eWrites.*;
import static net.rptools.maptool.headless.NativeRegistrationTests.archiveEntries;
import static net.rptools.maptool.headless.NativeRegistrationTests.check;
import static net.rptools.maptool.headless.NativeRegistrationTests.prepare;
import static net.rptools.maptool.headless.NativeRegistrationTests.startFixture;

/** Fixed, invented first writes using the old effect and frame guards in a socket-free JVM. */
public final class SyntheticFirstWriteTests {
    private static final String PROPERTY = "image_dict";
    private static final List<Map.Entry<String, Integer>> ENTRIES = List.of(Map.entry("alpha", 1), Map.entry("beta", 2));
    private static final List<String> CASES = List.of("same-bytes", "permuted-object", "changed-value", "wrong-native-type",
            "wrong-target", "notification-mismatch", "pre-delegate-error", "delegate-error");

    private SyntheticFirstWriteTests() {}

    public static void main(String[] args) {
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(45_000); } catch (InterruptedException stopped) { return; }
            System.err.println("UNCERTAIN synthetic first-write fixture exceeded shutdown deadline");
            Runtime.getRuntime().halt(2);
        });
        int exit = 1;
        try {
            IsolatedNetworkGuard.requireMode("offline");
            check(IsolatedPreferencesFactory.isActive() && Boolean.getBoolean("maptool.stageOne"), "Isolated stage-one JVM required");
            check(args.length == 1 && CASES.contains(args[0]), "One fixed first-write scenario required");
            run(args[0]);
            System.out.println("PASS synthetic first-write " + args[0]);
            exit = 0;
        } catch (Throwable failure) {
            // The test supplies only fixed values. Report assertion labels and failure classes.
            System.err.println("Synthetic first-write test failed: " + failure.getClass().getSimpleName());
            if (failure instanceof AssertionError) System.err.println(failure.getMessage());
        }
        System.exit(exit);
    }

    private static void run(String scenario) throws Exception {
        var image = converted(PROPERTY, objectText(ENTRIES));
        var permuted = converted(PROPERTY, objectText(ENTRIES.reversed()));
        var changed = converted(PROPERTY, objectText(List.of(Map.entry("alpha", 1), Map.entry("beta", 3))));
        var wrongType = converted(PROPERTY, "[1,2]");
        check(image.getValueCase() == GameDataValueDto.ValueCase.JSON_VALUE && nativeJsonShape(image), "Native JSON object");
        check(keyOrder(image).equals(List.of("alpha", "beta")) && keyOrder(permuted).equals(List.of("beta", "alpha")),
                "Native conversion preserves distinct insertion orders");
        check(typedEqual(image, permuted) && !Arrays.equals(frame(image), frame(permuted)),
                "Object enumeration changes exact frame only");
        check(!typedEqual(image, changed) && !Arrays.equals(frame(image), frame(changed)), "Changed object value changes typed value and frame");
        check(wrongType.getValueCase() == GameDataValueDto.ValueCase.STRING_VALUE && !nativeJsonShape(wrongType),
                "Native array text cannot satisfy the first object's type contract");

        var baseline = baseline(image);
        var baselineDigest = normalizedDigest(baseline);
        check(baselineDigest.equals(normalizedDigest(baseline.toBuilder().setData(0, baseline.getData(0).toBuilder()
                        .clearValues().addAllValues(baseline.getData(0).getValuesList().reversed())).build())),
                "Datastore property enumeration alone preserves normalized digest");
        check(!baselineDigest.equals(normalizedDigest(replaceImage(baseline, permuted)))
                && !baselineDigest.equals(normalizedDigest(replaceImage(baseline, changed)))
                && !baselineDigest.equals(normalizedDigest(replaceImage(baseline, wrongType))),
                "Normalized digest retains raw JSON and native types");

        var scriptValue = switch (scenario) {
            case "permuted-object" -> objectText(ENTRIES.reversed());
            case "changed-value" -> objectText(List.of(Map.entry("alpha", 1), Map.entry("beta", 3)));
            case "wrong-native-type" -> "[1,2]";
            default -> objectText(ENTRIES);
        };
        var expectedValue = converted(PROPERTY, scriptValue);
        var effects = new Effects(scenario, baseline, expectedValue, changed);
        var client = startFixture(baseline, new NativeFixtureClient(effects));
        var manager = new DataStoreManager();
        try {
            check(normalizedDigest(manager.toDto().get(5, TimeUnit.SECONDS)).equals(baselineDigest), "Authoritative fixture import matches baseline");
            var campaign = new AtomicReference<CampaignDto>();
            EventQueue.invokeAndWait(() -> {
                client.getCampaign().getZones().getFirst().setBackgroundPaint(new DrawableColorPaint(0));
                campaign.set(client.getCampaign().toDto());
                effects.contract.begin(baseline, campaign.get());
            });

            String property = scenario.equals("wrong-target") ? "unexpected" : PROPERTY;
            // The archive and script are invented here. The namespace and first property are
            // the fixed addresses of the existing guards, with no actual framework code or data.
            String callback = "[h:setLibProperty('" + property + "','" + scriptValue + "','"
                    + IsolatedPf2eWrites.NAMESPACE + "')]";
            var archive = archiveEntries(Map.of(
                    "library.json", "{\"namespace\":\"" + IsolatedPf2eWrites.NAMESPACE + "\",\"version\":\"1\",\"allowsUriAccess\":true}",
                    "events.json", "{\"events\":[{\"name\":\"onInit\",\"mts\":\"init\"}]}",
                    "library/mtscript/public/init.mts", callback));
            var parameters = prepare(IsolatedPf2eWrites.NAMESPACE, archive);
            var authorization = new AtomicReference<NativeExecution.Authorization>();
            var initialization = new AtomicReference<NativeExecution.Initialization>();
            EventQueue.invokeAndWait(() -> {
                authorization.set(NativeExecution.authorize(client, parameters, Set.of(NativeAddOns.resolve(
                        IsolatedPf2eWrites.NAMESPACE, parameters.get("assetKey").getAsString()))));
                initialization.set(NativeExecution.initialize(authorization.get()));
                check(!NativeExecution.executionReady(authorization.get()), "No general execution grant");
            });
            var result = initialization.get();
            Throwable failure = null;
            try { result.completion().get(25, TimeUnit.SECONDS); }
            catch (ExecutionException rejected) { failure = rejected.getCause(); }
            boolean success = scenario.equals("same-bytes");
            check(success == (failure == null) && result.nativeFinished() && !result.uncertain(), "Synthetic callback settled");
            check(result.state() == (success ? NativeExecution.State.READY : NativeExecution.State.FAILED), "Local callback state");
            if (scenario.equals("wrong-native-type")) {
                // The existing property is typed JSON_OBJECT. MemoryDataStore.setData converts to
                // the existing type before changing it or notifying clients. Array text arrives
                // as a native STRING, which cannot be converted to a JSON object by the pin.
                check(failure instanceof InvalidDataOperation invalid
                        && invalid.getErrorType() == InvalidDataOperation.Type.INVALID_CONVERSION,
                        "Native local datastore explicitly rejects incompatible type conversion");
                effects.nativeConversionRejected();
            }
            check(result.dispatchAttempts().isEmpty(), "No deferred or peer callback request");
            EventQueue.invokeAndWait(() -> {
                check(!NativeExecution.executionReady(authorization.get()) && NativeExecution.activeCallbackInitialization() == null,
                        "Initialization never grants execution readiness");
                check(client.getCampaign().toDto().equals(campaign.get()), "Campaign preservation");
            });

            boolean rejectedLocally = List.of("wrong-target", "wrong-native-type").contains(scenario);
            var expectedData = rejectedLocally ? baseline : replaceImage(baseline, expectedValue);
            check(normalizedDigest(manager.toDto().get(5, TimeUnit.SECONDS)).equals(normalizedDigest(expectedData)),
                    "Native local value and unrelated datastore preserved");
            var store = manager.getDefaultDataStoreForRemoteUpdate();
            var flag = store.getProperty(TYPE, IsolatedPf2eWrites.NAMESPACE, FLAG).get(5, TimeUnit.SECONDS);
            check(flag.getDataType() == DataType.BOOLEAN && !flag.asBoolean(), "Native Boolean false flag preserved");
            check(!store.hasProperty(TYPE, IsolatedPf2eWrites.NAMESPACE, "unexpected").get(5, TimeUnit.SECONDS), "Unarmed property remains absent");
            for (String name : List.of(SOURCES, "pz2e_publications")) {
                var value = store.getProperty(TYPE, IsolatedPf2eWrites.NAMESPACE, name).get(5, TimeUnit.SECONDS);
                check(value.getDataType() == DataType.STRING && nativeJsonShape(store.toDto(value).get(5, TimeUnit.SECONDS)),
                        "Native array remains JSON text in a string");
            }
            effects.verify();
            check(client.attempts().size() == (success || rejectedLocally ? 0 : 1),
                    "Exactly the expected rejected native notification; no retry");
            System.out.println("Synthetic first-write " + scenario + " " + effects.report() + " nativeState=" + result.state()
                    + " nativeFinished=" + result.nativeFinished() + " nativeUncertain=" + result.uncertain());
        } finally {
            EventQueue.invokeAndWait(NativeLibraryAssets::close);
            NativeLibraryAssets.awaitVerificationCleanup();
            client.close();
            effects.encoder.close();
        }
    }

    private static String objectText(List<Map.Entry<String, Integer>> entries) {
        var result = new JsonObject();
        for (var entry : entries) result.addProperty(entry.getKey(), entry.getValue());
        return result.toString();
    }

    private static GameDataValueDto converted(String name, String text) throws Exception {
        var value = new MTScriptDataConversion().parseMTScriptString(name, text);
        return new DataStoreManager().getDefaultDataStoreForRemoteUpdate().toDto(value).get(5, TimeUnit.SECONDS);
    }

    private static List<String> keyOrder(GameDataValueDto value) {
        return List.copyOf(JsonParser.parseString(value.getJsonValue()).getAsJsonObject().keySet());
    }

    private static boolean typedEqual(GameDataValueDto first, GameDataValueDto second) {
        return first.getValueCase() == second.getValueCase() && first.getValueCase() == GameDataValueDto.ValueCase.JSON_VALUE
                && JsonParser.parseString(first.getJsonValue()).equals(JsonParser.parseString(second.getJsonValue()));
    }

    private static DataStoreDto baseline(GameDataValueDto image) throws Exception {
        var data = GameDataDto.newBuilder().setType(TYPE).setNamespace(IsolatedPf2eWrites.NAMESPACE).addValues(image);
        for (String name : STATIC_DATA.stream().sorted().toList()) {
            var value = converted(name, name.equals(SOURCES) || name.equals("pz2e_publications") ? "[1,2]" : "{}");
            check(nativeJsonShape(value), "Native type of fixed baseline data");
            data.addValues(value);
        }
        data.addValues(converted("pz2e_glossary", "{}")).addValues(converted("pz2e_themes", "{}"))
                .addValues(GameDataValueDto.newBuilder().setName(FLAG).setBooleanValue(false))
                .addValues(GameDataValueDto.newBuilder().setName("unrelated").setStringValue("synthetic"));
        return DataStoreDto.newBuilder().setDataStoreType("default").addData(data).build();
    }

    private static DataStoreDto replaceImage(DataStoreDto input, GameDataValueDto value) {
        check(input.getData(0).getValues(0).getName().equals(PROPERTY) && value.getName().equals(PROPERTY), "Fixed first property");
        return input.toBuilder().setData(0, input.getData(0).toBuilder().setValues(0, value)).build();
    }

    private static byte[] frame(GameDataValueDto value) {
        return Message.newBuilder().setUpdateDataMsg(UpdateDataMsg.newBuilder().setType(TYPE)
                .setNamespace(IsolatedPf2eWrites.NAMESPACE).setValue(value)).build().toByteArray();
    }

    private static final class Effects implements NativeFixtureClient.Rehearsal {
        private final String scenario;
        private final Pf2eEffects contract = new Pf2eEffects();
        private final IsolatedPf2eWrites frames;
        private final GameDataValueDto baselineImage, expectedValue, changed;
        private final MapToolClient encoder;
        private final List<String> stages = new ArrayList<>();
        private byte[] notificationFrame;
        private int armedWrites, simulatedWireWrites;

        Effects(String scenario, DataStoreDto baseline, GameDataValueDto expectedValue, GameDataValueDto changed) throws Exception {
            this.scenario = scenario;
            this.frames = new IsolatedPf2eWrites(baseline);
            this.baselineImage = baseline.getData(0).getValues(0);
            this.expectedValue = expectedValue;
            this.changed = changed;
            // Only the unstarted secondary client's stock ServerCommandClientImpl encoder is
            // used. Its state stub cannot grant network access or become the active client.
            encoder = new MapToolClient(new LocalPlayer("fixture-synthetic-first-write-encoder", "fixture"), new CaptureConnection(this)) {
                @Override public State getState() { return State.Connected; }
            };
        }

        @Override public synchronized void beforeWrite(String type, String namespace, String property) {
            check(EventQueue.isDispatchThread() && NativeExecution.activeCallbackInitialization() != null
                    && MapTool.getClient() != encoder && MapTool.getClient().getState() == MapToolClient.State.New
                    && stages.isEmpty(), "One initial native script write");
            stages.add("script-write");
            contract.beforeWrite(type, namespace, property);
            armedWrites++;
            stages.add("armed");
        }

        @Override public synchronized void acceptWrite(String type, String namespace, GameDataValueDto value) {
            check(stages.equals(List.of("script-write", "armed")) && value.equals(expectedValue), "Paired native notification and exact local value");
            stages.add("notification");
            contract.acceptWrite(type, namespace, value);
            stages.add("effect-accepted");
            notificationFrame = frame(value);
            if (scenario.equals("pre-delegate-error")) {
                stages.add("pre-encoder-error");
                throw new IllegalStateException("Synthetic error before native encoder entry");
            }
            // Only a fixed invented alternate value can inject an exact notification mismatch.
            // The original notification is preserved and the capture guard must reject it.
            encoder.getServerCommand().updateData(type, namespace, scenario.equals("notification-mismatch") ? changed : value);
            check(notificationFrame == null && simulatedWireWrites == 1, "Command returned after one exact matching capture");
            stages.add("command-returned");
        }

        synchronized void encoded(byte[] bytes) {
            check(notificationFrame != null, "One armed notification frame");
            stages.add("encoded");
            if (!Arrays.equals(bytes, notificationFrame)) {
                stages.add("notification-frame-rejected");
                throw new IllegalStateException("Encoded frame differs from notification");
            }
            notificationFrame = null;
            stages.add("notification-frame-matched");
            try { frames.accept(bytes); }
            catch (IllegalStateException rejected) {
                stages.add("baseline-frame-rejected");
                throw rejected;
            }
            stages.add("baseline-frame-matched");
            captureDelegate();
            // The connected guard increments its wire count only after delegate return.
            simulatedWireWrites++;
        }

        private void captureDelegate() {
            stages.add("delegate-entered");
            if (scenario.equals("delegate-error")) throw new IllegalStateException("Synthetic error after capture delegate entry");
            stages.add("delegate-returned");
        }

        @Override public synchronized void afterWrite() {
            check(EventQueue.isDispatchThread() && stages.getLast().equals("command-returned"), "Native write completion follows command return");
            contract.afterWrite();
            stages.add("completed");
        }

        @Override public void withholdFunction(String name, List<Object> args, boolean deferred, Collection<String> targets) {
            throw new IllegalStateException("No additional synthetic callback is authorized");
        }

        synchronized void nativeConversionRejected() {
            check(stages.equals(List.of("script-write", "armed")), "Native conversion rejected before notification");
            stages.add("local-conversion-rejected");
        }

        synchronized void verify() {
            var expectedStages = new ArrayList<>(List.of("script-write"));
            if (!scenario.equals("wrong-target")) expectedStages.add("armed");
            if (!List.of("wrong-target", "wrong-native-type").contains(scenario)) expectedStages.addAll(List.of("notification", "effect-accepted"));
            switch (scenario) {
                case "wrong-native-type" -> expectedStages.add("local-conversion-rejected");
                case "pre-delegate-error" -> expectedStages.add("pre-encoder-error");
                case "notification-mismatch" -> expectedStages.addAll(List.of("encoded", "notification-frame-rejected"));
                case "permuted-object", "changed-value" -> expectedStages.addAll(List.of("encoded", "notification-frame-matched", "baseline-frame-rejected"));
                case "same-bytes", "delegate-error" -> {
                    expectedStages.addAll(List.of("encoded", "notification-frame-matched", "baseline-frame-matched", "delegate-entered"));
                    if (scenario.equals("same-bytes")) expectedStages.addAll(List.of("delegate-returned", "command-returned", "completed"));
                }
                default -> { }
            }
            check(stages.equals(expectedStages), "Exact synthetic first-write stage sequence");
            boolean success = scenario.equals("same-bytes");
            var summary = contract.summary();
            check(armedWrites == (scenario.equals("wrong-target") ? 0 : 1)
                    && summary.get("acceptedWrites").getAsInt() == (stages.contains("effect-accepted") ? 1 : 0)
                    && simulatedWireWrites == (success ? 1 : 0) && summary.get("completedWrites").getAsInt() == (success ? 1 : 0)
                    && frames.count() == (success || scenario.equals("delegate-error") ? 1 : 0), "Historical counter boundaries");
            String failureStage = scenario.equals("wrong-target") ? "write-order" : "none";
            check(summary.get("failureStage").getAsString().equals(failureStage) && !summary.get("verified").getAsBoolean(),
                    "Existing effect guard failure stage; a first-write test does not certify the complete contract");
        }

        synchronized String report() {
            var summary = contract.summary();
            boolean notified = stages.contains("notification");
            String notificationBaselineExact = notified ? Boolean.toString(Arrays.equals(frame(baselineImage), frame(expectedValue))) : "not-observed";
            String typedEquivalent = notified ? Boolean.toString(typedEqual(baselineImage, expectedValue)) : "not-observed";
            return "stages=" + stages + " armedWrites=" + armedWrites + " acceptedWrites=" + summary.get("acceptedWrites").getAsInt()
                    + " simulatedWireWrites=" + simulatedWireWrites + " completedWrites=" + summary.get("completedWrites").getAsInt()
                    + " notificationBaselineExact=" + notificationBaselineExact + " typedEquivalent=" + typedEquivalent
                    + " baselineFramesAccepted=" + frames.count() + " effectFailureStage=" + summary.get("failureStage").getAsString();
        }
    }

    /** Capture-only transport. There is no receiver, network, or application frame outside the fixture. */
    private static final class CaptureConnection implements Connection {
        private final Effects effects;
        CaptureConnection(Effects effects) { this.effects = effects; }

        @Override public void sendMessage(Object channel, byte[] bytes) {
            check(channel == null && bytes != null, "One native unchannelled application frame");
            effects.encoded(bytes.clone());
        }
        @Override public void open() { throw new AssertionError("Capture connection cannot open"); }
        @Override public void close() {}
        @Override public boolean isAlive() { return false; }
        @Override public String getId() { return "fixture-synthetic-first-write-encoder"; }
        @Override public String getError() { return null; }
        @Override public void addMessageHandler(MessageHandler handler) {}
        @Override public void removeMessageHandler(MessageHandler handler) {}
        @Override public void addDisconnectHandler(DisconnectHandler handler) {}
        @Override public void removeDisconnectHandler(DisconnectHandler handler) {}
        @Override public void addActivityListener(ActivityListener listener) {}
        @Override public void removeActivityListener(ActivityListener listener) {}
    }
}
