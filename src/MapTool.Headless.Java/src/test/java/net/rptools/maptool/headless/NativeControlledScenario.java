// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.awt.Window;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.maptool.client.functions.UserDefinedMacroFunctions;
import net.rptools.maptool.client.script.javascript.JSMacro;
import net.rptools.maptool.client.ui.zone.SelectionModel;
import net.rptools.maptool.events.MapToolEventBus;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.data.DataType;
import net.rptools.maptool.model.gamedata.data.DataValue;
import net.rptools.maptool.model.gamedata.data.DataValueFactory;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.gamedata.proto.GameDataDto;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.model.library.AddOnsAddedEvent;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.server.proto.ConnectionSuccessfulMsg;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.UpdateDataMsg;
import static net.rptools.maptool.headless.NativeRegistrationTests.*;

/** Fixed native registration scenarios run separately by NativeControlledTests. */
public final class NativeControlledScenario {
    private static final String TYPE = "addon:";
    private static final String DATA_NAMESPACE = "fixture.registration";
    private static final String FLAG = "internal:needsInit";
    private static final String INIT_MTS = "library/mtscript/public/init.mts";
    private static final String LINK = "macro://target@lib:" + NAMESPACE + "/none/Impersonated?";

    public static void main(String[] args) {
        // Secondary defense if the external supervisor is itself abandoned.
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(65_000); }
            catch (InterruptedException ignored) { return; }
            Runtime.getRuntime().halt(2);
        });
        try {
            if (args.length != 1) throw new IllegalArgumentException("One scenario required");
            run(args[0]);
            NativeControlledTests.reportCompletion(args[0]);
            System.exit(0);
        } catch (Throwable error) {
            error.printStackTrace();
            System.exit(1);
        }
    }

    private static void run(String scenario) throws Exception {
        String fixture = switch (scenario) {
            case "ordinary", "deferred-self", "deferred-all", "deferred-expired", "watchdog-blocked" -> "false-flag";
            case "true-flag", "absent-namespace", "absent-flag" -> scenario;
            case "nonboolean-flag", "flag-drift" -> "absent-flag";
            default -> throw new IllegalArgumentException("Unknown controlled scenario");
        };
        var client = startFixture(fixture);
        if (scenario.equals("nonboolean-flag")) seedNonBooleanFlag();
        var driftScheduled = new AtomicBoolean();
        var driftArmed = new AtomicBoolean();
        if (scenario.equals("flag-drift")) seedDriftingFlag(client, driftArmed, driftScheduled);
        boolean deferred = scenario.startsWith("deferred-");
        boolean watchdog = scenario.equals("watchdog-blocked");
        boolean denied = Set.of("true-flag", "absent-namespace", "absent-flag", "nonboolean-flag", "flag-drift").contains(scenario);
        String callbackSuffix = switch (scenario) {
            case "deferred-self", "deferred-expired" -> "[h:execFunction('abs','[]',1,'self')][h:deselectTokens()]";
            case "deferred-all" -> "[h:execLink('" + LINK + "',1,'all')][h:deselectTokens()]";
            case "watchdog-blocked" -> "[h:deselectTokens()]";
            default -> "";
        };
        var parameters = prepare(archive(Map.of(INIT_MTS, callback("init") + callbackSuffix)));
        var registrations = new AtomicInteger();
        var authorization = new AtomicReference<NativeExecution.Authorization>();
        var initialization = new AtomicReference<NativeExecution.Initialization>();
        var probe = new CallbackProbe(scenario, parameters, client, initialization);
        EventQueue.invokeAndWait(() -> {
            var bus = new MapToolEventBus().getMainEventBus();
            bus.register(new Object() {
                @com.google.common.eventbus.Subscribe
                public void added(AddOnsAddedEvent event) { registrations.incrementAndGet(); }
            });
            var approved = Set.of(NativeAddOns.resolve(NAMESPACE, parameters.get("assetKey").getAsString()));
            var grant = NativeExecution.authorize(client, parameters, approved);
            authorization.set(grant);
            check(NativeExecution.authorize(client, parameters, approved) == grant, "same scope coalesces");
            rejects(() -> NativeExecution.authorize(client, parameters, approved, NativeExecution.Scope.SYNTHETIC_LIFECYCLE));
            check(NativeExecution.state(grant) == NativeExecution.State.PREPARED, "scope escalation leaves original grant prepared");
            if (deferred || watchdog) bus.register(probe);
            if (scenario.equals("flag-drift")) driftArmed.set(true);
            var started = NativeExecution.initialize(grant);
            initialization.set(started);
            check(started.state() == NativeExecution.State.INITIALIZING, "ordinary preflight pending");
            check(!started.completion().isDone(), "preflight is asynchronous");
            check(NativeExecution.initialize(grant) == started, "duplicate initialization coalesces");
            rejects(() -> new LibraryManager().registerControlledAddOnLibrary(grant.library(), ignored -> {}));
            check(!new LibraryManager().addOnLibraryExists(NAMESPACE), "pending preflight cannot register directly");
            check(!NativeExecution.executionReady(grant), "pending preflight is not ready");
        });

        var started = initialization.get();
        Throwable failure = null;
        try { started.await(watchdog ? 60 : 25, TimeUnit.SECONDS); }
        catch (ExecutionException error) { failure = error.getCause(); }
        check(!watchdog, "blocked native callback returned unexpectedly");
        if (!denied && !deferred && failure != null) throw new AssertionError("Ordinary initialization failed", failure);
        check((denied || deferred) == (failure != null), "expected initialization completion outcome");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!started.nativeFinished()) {
            check(System.nanoTime() < deadline, "native initialization did not settle");
            Thread.sleep(5);
        }
        EventQueue.invokeAndWait(() -> {
            var bus = new MapToolEventBus().getMainEventBus();
            if (deferred) bus.unregister(probe);
            check(NativeExecution.executionReady(authorization.get()) == (!denied && !deferred), "readiness follows native completion");
            check(!JSMacro.isFunctionDefined("js.fixture.firstprobe"), "no first-init JS callback");
            check(!UserDefinedMacroFunctions.getInstance().isFunctionDefined("fixture.firstalias"), "no first-init MTScript callback");
            check(JSMacro.isFunctionDefined("js.fixture.initprobe") == !denied, "ordinary callback execution");
            check(UserDefinedMacroFunctions.getInstance().isFunctionDefined("fixture.initalias") == !denied, "ordinary callback alias");
            if (denied) verifyDenial(scenario, started, registrations.get(), client, driftScheduled.get());
            else if (deferred) verifyDeferred(scenario, started, probe, client);
            else {
                check(started.state() == NativeExecution.State.READY, "ordinary initialization ready");
                check(new LibraryManager().addOnLibraryExists(NAMESPACE), "native library registered");
                check(registrations.get() == 1 && client.attempts().isEmpty(), "one registration event without outbound work");
                check(started.dispatchAttempts().isEmpty(), "no dispatch attempted");
                check(UserDefinedMacroFunctions.getInstance().getFunctionLocation("fixture.initalias")
                        .equals("target@lib:" + NAMESPACE), "native alias location");
            }
            check(Window.getWindows().length == 0, "no windows created");
            NativeLibraryAssets.close();
        });
        verifyFlag(scenario);
        client.close();
    }

    private static void seedNonBooleanFlag() throws Exception {
        var flag = GameDataValueDto.newBuilder().setName(FLAG).setStringValue("false");
        var namespace = GameDataDto.newBuilder().setType(TYPE).setNamespace(DATA_NAMESPACE).addValues(flag);
        var store = DataStoreDto.newBuilder().setDataStoreType("default").addData(namespace);
        NativeGameData.receiveHandshake(ConnectionSuccessfulMsg.newBuilder().setGameDataDto(store).build());
        EventQueue.invokeAndWait(() -> check(NativeGameData.status().equals("ready"), "nonboolean flag synchronized"));
    }

    /** Enqueue a remote update during the preflight's own native boolean read. */
    private static void seedDriftingFlag(NativeFixtureClient client, AtomicBoolean driftArmed,
                                         AtomicBoolean driftScheduled) throws Exception {
        var original = DataValueFactory.fromBoolean(FLAG, false);
        var flag = (DataValue) Proxy.newProxyInstance(DataValue.class.getClassLoader(), new Class<?>[]{DataValue.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("asBoolean") && EventQueue.isDispatchThread() && driftArmed.get()
                            && driftScheduled.compareAndSet(false, true)) {
                        NativeEvents.enqueue(client, Message.newBuilder().setUpdateDataMsg(UpdateDataMsg.newBuilder()
                                .setType(TYPE).setNamespace(DATA_NAMESPACE).setValue(GameDataValueDto.newBuilder()
                                        .setName(FLAG).setBooleanValue(true))).build());
                    }
                    try { return method.invoke(original, args); }
                    catch (InvocationTargetException error) { throw error.getCause(); }
                });
        var store = new DataStoreManager().getDefaultDataStoreForRemoteUpdate();
        store.setProperty(TYPE, DATA_NAMESPACE, flag).get(5, TimeUnit.SECONDS);
    }

    private static void verifyDenial(String scenario, NativeExecution.Initialization started,
                                     int registrations, NativeFixtureClient client, boolean driftScheduled) {
        check(started.state() == NativeExecution.State.FAILED && !started.uncertain(), "confirmed preflight denial");
        boolean drift = scenario.equals("flag-drift");
        check(started.phase().equals(drift ? "first initialization required" : "ordinary initialization preflight"),
                "exact refusal phase retained");
        if (drift) check(driftScheduled && StageOne.failure.get() == null, "native remote flag drift synchronized");
        check(started.presentation().stream().anyMatch(observation -> observation.kind().equals("failure")
                && observation.details().get("phase").equals(started.phase())), "preflight failure recorded");
        if (!drift) check(!new LibraryManager().addOnLibraryExists(NAMESPACE), "preflight denial has no library");
        check(!JSMacro.isFunctionDefined("js.fixture.unused"), "denied registration has no unused JS callback");
        check(registrations == 0 && client.attempts().isEmpty(), "denied registration has no event or outbound effects");
        check(started.dispatchAttempts().isEmpty(), "no dispatch attempted on denial");
    }

    private static void verifyFlag(String scenario) throws Exception {
        var store = new DataStoreManager().getDefaultDataStoreForRemoteUpdate();
        check(store.hasPropertyNamespace(TYPE, DATA_NAMESPACE).get(5, TimeUnit.SECONDS)
                != scenario.equals("absent-namespace"), "namespace preserved");
        boolean flagPresent = !Set.of("absent-namespace", "absent-flag").contains(scenario);
        check(store.hasProperty(TYPE, DATA_NAMESPACE, FLAG).get(5, TimeUnit.SECONDS) == flagPresent, "flag presence preserved");
        if (!flagPresent) return;
        var flag = store.getProperty(TYPE, DATA_NAMESPACE, FLAG).get(5, TimeUnit.SECONDS);
        if (scenario.equals("nonboolean-flag")) {
            check(flag.getDataType() == DataType.STRING && flag.asString().equals("false"), "nonboolean flag preserved");
        } else {
            check(flag.getDataType() == DataType.BOOLEAN
                    && flag.asBoolean() == Set.of("true-flag", "flag-drift").contains(scenario), "native boolean flag preserved");
        }
    }

    private static void verifyDeferred(String scenario, NativeExecution.Initialization started,
                                       CallbackProbe probe, NativeFixtureClient client) {
        if (probe.failure.get() != null) throw new AssertionError("Native callback probe failed", probe.failure.get());
        check(probe.observations.get() == 1, "pending dispatch observed in callback");
        boolean expired = scenario.equals("deferred-expired");
        check(started.state() == (expired ? NativeExecution.State.STALE : NativeExecution.State.FAILED), "exact deferred terminal state");
        check(started.uncertain() == expired, "deferred outcome uncertainty after native completion");
        if (!expired) check(started.presentation().stream().anyMatch(observation -> observation.kind().equals("failure")),
                "deferred failure recorded");
        var attempt = verifyMetadata(scenario, started);
        check(attempt.state() == NativeDispatch.State.REJECTED, "dispatch terminal rejection");
        check(attempt.rejection() == (expired ? NativeDispatch.Rejection.AUTHORIZATION : NativeDispatch.Rejection.DISPATCH_FAILED),
                "exact dispatch rejection category");
        check(client.attempts().size() == (expired ? 0 : 1), "exact native outbound attempts");
        if (expired) return;
        var outbound = client.attempts().getFirst();
        check(outbound.operation().equals(attempt.operation()), "proxy operation matches dispatch evidence");
        List<?> expectedArguments = scenario.equals("deferred-all")
                ? List.of(LINK, "all", "native-fixture")
                : List.of("self", "native-fixture", "abs", List.of());
        check(outbound.arguments().equals(expectedArguments), "exact native dispatch payload");
    }

    private static NativeDispatch.Attempt verifyMetadata(String scenario, NativeExecution.Initialization started) {
        check(started.dispatchAttempts().size() == 1, "one dispatch observation");
        var attempt = started.dispatchAttempts().getFirst();
        boolean all = scenario.equals("deferred-all");
        check(attempt.operation().equals(all ? "execLink" : "execFunction"), "native dispatch operation");
        check(attempt.phase().equals("onInit MTScript") && attempt.deferred(), "native dispatch phase and deferred status");
        check(attempt.targets().equals(List.of(all ? "all" : "self")), "native dispatch targets");
        return attempt;
    }

    private static void rejects(Runnable operation) {
        try { operation.run(); }
        catch (IllegalStateException expected) { return; }
        throw new AssertionError("Expected unauthorized operation to be rejected");
    }

    private record CallbackProbe(String scenario, JsonObject parameters, NativeFixtureClient client,
                                 AtomicReference<NativeExecution.Initialization> initialization,
                                 AtomicInteger observations, AtomicReference<Throwable> failure) {
        CallbackProbe(String scenario, JsonObject parameters, NativeFixtureClient client,
                      AtomicReference<NativeExecution.Initialization> initialization) {
            this(scenario, parameters, client, initialization, new AtomicInteger(), new AtomicReference<>());
        }

        @com.google.common.eventbus.Subscribe
        public void selectionChanged(SelectionModel.SelectionChanged event) {
            try {
                check(observations.incrementAndGet() == 1, "callback selection probe reached once");
                var started = initialization.get();
                check(started.phase().equals("onInit MTScript") && EventQueue.isDispatchThread(), "inside native MTScript callback");
                if (scenario.equals("watchdog-blocked")) {
                    NativeControlledTests.reportCallbackStarted(scenario);
                    new CountDownLatch(1).await();
                    return;
                }
                var attempt = verifyMetadata(scenario, started);
                check(attempt.state() == NativeDispatch.State.PENDING && attempt.rejection() == null, "deferred attempt pending during callback");
                check(client.attempts().isEmpty(), "deferred dispatch has not reached proxy");
                if (scenario.equals("deferred-expired")) NativeLibraryAssets.cancel(parameters);
            } catch (Throwable error) {
                failure.compareAndSet(null, error); // The event bus can swallow subscriber exceptions.
            }
        }
    }
}
