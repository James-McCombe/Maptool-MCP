// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.awt.Window;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.maptool.client.functions.UserDefinedMacroFunctions;
import net.rptools.maptool.client.script.javascript.JSMacro;
import net.rptools.maptool.client.ui.zone.SelectionModel;
import net.rptools.maptool.events.MapToolEventBus;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.InvalidDataOperation;
import net.rptools.maptool.model.gamedata.data.DataValue;
import net.rptools.maptool.model.gamedata.data.DataValueFactory;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.parser.ParserException;

import static net.rptools.maptool.headless.NativeRegistrationTests.*;

/** Actual MTScript datastore calls and controlled-future tests at a native callback boundary. */
public final class NativeDatastoreTests {
    private static final String TYPE = "addon:";
    private static final String DATA_NAMESPACE = "fixture.registration";
    private static final String READ = "data.getData('addon:', 'fixture.registration', 'number')";
    private static final String WRITE = "data.setData('addon:', 'fixture.registration', 'number', 23)";
    private static final String INVALID_WRITE = "data.setData('addon:', 'fixture.registration', 'number', 'not numeric')";
    private static final String NEXT = "data.setData('addon:', 'fixture.registration', 'next', 42)";
    private static final String AFTER = "[h:defineFunction('fixture.afterwrite','target@lib:" + NAMESPACE + "')]";

    public static void main(String[] args) {
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(45_000); } catch (InterruptedException ignored) { return; }
            System.err.println("UNCERTAIN datastore fixture exceeded shutdown deadline");
            Runtime.getRuntime().halt(2);
        });
        int exit = 1;
        try {
            run(args[0]);
            exit = 0;
        } catch (Throwable error) {
            error.printStackTrace();
        } finally {
            System.exit(exit);
        }
    }

    private static void run(String scenario) throws Exception {
        var client = startFixture("false-flag");
        var store = new DataStoreManager().getDefaultDataStoreForRemoteUpdate();
        var delayed = new DelayedValue();
        if (scenario.equals("data-delayed"))
            store.setProperty(TYPE, DATA_NAMESPACE, delayed.value()).get(5, TimeUnit.SECONDS);
        else store.setLongProperty(TYPE, DATA_NAMESPACE, "number", 17).get(5, TimeUnit.SECONDS);
        store.setStringProperty(TYPE, DATA_NAMESPACE, "unrelated", "preserved").get(5, TimeUnit.SECONDS);
        boolean helper = scenario.startsWith("helper-");
        boolean success = scenario.equals("helper-sequential");
        boolean timeout = scenario.equals("helper-timeout");
        boolean caught = Set.of("js-caught", "js-caught-conversion").contains(scenario);
        boolean sends = Set.of("data-rejected", "data-delayed", "lib-rejected", "js-caught").contains(scenario);
        var controlled = new ControlledWrites();
        var overrides = switch (scenario) {
            case "data-rejected" -> Map.of("library/mtscript/public/init.mts",
                    "[h:assert(" + READ + " == 17, 'seeded value', 0)]"
                            + "[h:" + WRITE + "][h:assert(" + READ + " == 23, 'read after write', 0)][h:" + NEXT + "]" + AFTER);
            case "data-delayed" -> Map.of("library/mtscript/public/init.mts",
                    "[h:" + WRITE + "][h:" + NEXT + "]" + AFTER);
            case "lib-rejected" -> Map.of("library/mtscript/public/init.mts",
                    "[h:setLibProperty('number', 23, '" + NAMESPACE + "')][h:" + NEXT + "]" + AFTER);
            case "data-conversion" -> Map.of("library/mtscript/public/init.mts",
                    "[h:" + INVALID_WRITE + "][h:" + NEXT + "]" + AFTER);
            case "lib-conversion" -> Map.of("library/mtscript/public/init.mts",
                    "[h:setLibProperty('number', 'not numeric', '" + NAMESPACE + "')][h:" + NEXT + "]" + AFTER);
            case "data-asset" -> Map.of("library/mtscript/public/init.mts",
                    "[h:data.setData('addon:', 'fixture.registration', 'number', 'asset://00000000000000000000000000000001')][h:" + NEXT + "]" + AFTER);
            case "lib-asset" -> Map.of("library/mtscript/public/init.mts",
                    "[h:setLibProperty('number', 'asset://00000000000000000000000000000001', '" + NAMESPACE + "')][h:" + NEXT + "]" + AFTER);
            case "missing-namespace" -> Map.of("library/mtscript/public/init.mts",
                    "[h:data.setData('addon:', 'fixture.absent', 'number', 23)][h:" + NEXT + "]" + AFTER);
            // js.eval initializes MacroJavaScriptBridge's resolver for the subsequent registered macro.
            case "js-caught", "js-caught-conversion" -> Map.of("library/public/init.js", """
                    MTScript.registerMacro('fixture.writecatch', () => {
                        try { MTScript.execMacro("[h:%s]"); } catch (error) {
                            MTScript.registerMacro('fixture.caughtwrite', () => 1);
                        }
                        try { MTScript.execMacro("[h:%s]"); } catch (error) {
                            MTScript.registerMacro('fixture.caughtretry', () => 1);
                        }
                        return 1;
                    });
                    """.formatted(scenario.equals("js-caught-conversion") ? INVALID_WRITE : WRITE, NEXT),
                    "library/mtscript/public/init.mts", "[h:js.eval('0')][h:js.fixture.writecatch()]" + AFTER);
            case "helper-sequential", "helper-timeout" -> Map.of("library/mtscript/public/init.mts",
                    "[h:deselectTokens()]" + AFTER);
            default -> throw new IllegalArgumentException(scenario);
        };
        var parameters = prepare(archive(overrides));
        var authorization = new AtomicReference<NativeExecution.Authorization>();
        var initialization = new AtomicReference<NativeExecution.Initialization>();
        EventQueue.invokeAndWait(() -> {
            var grant = NativeExecution.authorize(client, parameters,
                    Set.of(NativeAddOns.resolve(NAMESPACE, parameters.get("assetKey").getAsString())));
            authorization.set(grant);
            if (helper) new MapToolEventBus().getMainEventBus().register(controlled);
            initialization.set(NativeExecution.initialize(grant));
        });
        var result = initialization.get();
        if (scenario.equals("data-delayed")) {
            check(delayed.started.await(15, TimeUnit.SECONDS), "native asynchronous write reached typed conversion");
            try {
                check(result.phase().equals("onInit MTScript"), "actual MTScript write pending");
                check(!result.completion().isDone() && !result.nativeFinished()
                        && result.state() == NativeExecution.State.INITIALIZING, "pending native write cannot establish readiness");
                check(client.attempts().isEmpty(), "no outbound update before conversion settles");
            } finally {
                delayed.release.countDown();
            }
        }
        if (helper) {
            check(controlled.firstStarted.await(15, TimeUnit.SECONDS), "native callback entered first completion wait");
            check(result.phase().equals("onInit MTScript"), "controlled future inside actual native MTScript callback");
            check(result.state() == NativeExecution.State.INITIALIZING
                    && !result.completion().isDone() && !result.nativeFinished(), "pending write cannot establish readiness");
            check(controlled.secondStarted.getCount() == 1 && controlled.value.get() == 0, "second write waits for first");
            if (!timeout) {
                controlled.first.complete(23);
                check(controlled.secondStarted.await(3, TimeUnit.SECONDS), "second write starts after first completes");
                check(controlled.firstRead.get() == 23 && controlled.value.get() == 23, "read after first write observes completion");
                check(!result.completion().isDone() && !result.nativeFinished(), "second pending write prevents readiness");
                controlled.second.complete(42);
            }
        }
        Throwable failure = null;
        try { result.completion().get(20, TimeUnit.SECONDS); }
        catch (ExecutionException error) { failure = error.getCause(); }
        if (success && failure != null) throw new AssertionError("Controlled completion fixture failed", failure);
        check(success == (failure == null), "actual completion outcome");
        if (Set.of("data-conversion", "lib-conversion", "missing-namespace", "js-caught-conversion").contains(scenario))
            check(hasCause(failure, InvalidDataOperation.class), "native datastore failure propagated");
        if (Set.of("data-asset", "lib-asset").contains(scenario))
            check(hasCause(failure, IllegalArgumentException.class)
                    && result.presentation().stream().anyMatch(o -> o.kind().equals("failure")
                        && o.details().get("message").toString().contains("Asset references are unsupported")),
                    "scoped asset conversion rejected before native retrieval");
        if (timeout) check(hasCause(failure, TimeoutException.class), "native write deadline propagated");
        check(result.nativeFinished(), "native callback chain settled");
        var expectedState = timeout ? NativeExecution.State.STALE :
                success ? NativeExecution.State.READY : NativeExecution.State.FAILED;
        check(result.state() == expectedState, "execution readiness");
        if (timeout) {
            check(result.uncertain() && controlled.failure.get() != null, "bounded completion wait reports uncertainty even if exception caught");
            check(controlled.secondStarted.getCount() == 1, "caught timeout cannot launch another write");
            check(!controlled.first.isDone(), "timeout does not cancel the pending native-style future");
            controlled.first.complete(23);
            check(controlled.value.get() == 23, "late completion may retain local side effects");
            check(result.uncertain() && result.state() == NativeExecution.State.STALE, "late completion cannot restore readiness");
        } else if (success) {
            check(controlled.failure.get() == null && controlled.secondRead.get() == 42, "read after second write observes completion");
        } else {
            check(!result.uncertain(), "settled exceptional native write reports known completion");
        }

        check(client.attempts().size() == (sends ? 1 : 0), "exact attempted outbound command count");
        if (sends) {
            var attempt = client.attempts().getFirst();
            check(attempt.operation().equals("updateData"), "native data update rejected");
            check(attempt.arguments().get(0).equals(TYPE) && attempt.arguments().get(1).equals(DATA_NAMESPACE), "native update target");
            var property = (GameDataValueDto) attempt.arguments().get(2);
            check(property.getName().equals("number") && property.getLongValue() == 23, "native data update payload");
        }
        check(store.getProperty(TYPE, DATA_NAMESPACE, "number").get().asLong() == (sends ? 23 : 17),
                "rejected outbound write may retain local value, pre-send failure preserves original value");
        check(store.getProperty(TYPE, DATA_NAMESPACE, "unrelated").get().asString().equals("preserved"), "unrelated local data preserved");
        check(!store.hasProperty(TYPE, DATA_NAMESPACE, "next").get(), "subsequent native write did not start");
        check(!store.hasPropertyNamespace(TYPE, "fixture.absent").get(), "missing namespace did not appear");
        EventQueue.invokeAndWait(() -> {
            check(NativeExecution.executionReady(authorization.get()) == success, "execution grant readiness");
            if (caught) {
                check(JSMacro.isFunctionDefined("js.fixture.caughtwrite"), "actual JavaScript caught the write failure");
                check(JSMacro.isFunctionDefined("js.fixture.caughtretry"), "actual JavaScript caught rejection of retry");
            }
            if (!helper || success)
                check(UserDefinedMacroFunctions.getInstance().isFunctionDefined("fixture.afterwrite")
                                == (success || caught),
                        "ordinary callback statements can continue after a caught failure");
            if (!success) {
                check(result.presentation().stream().anyMatch(o -> o.kind().equals("failure")), "structured callback failure");
                try {
                    NativeExecution.authorize(client, parameters,
                            Set.of(NativeAddOns.resolve(NAMESPACE, parameters.get("assetKey").getAsString())));
                    throw new AssertionError("Fresh JVM requirement did not reject authorization");
                } catch (IllegalStateException expected) {
                    check(expected.getMessage().contains("Fresh JVM required"), "fresh JVM required after failed initialization");
                }
            }
            if (helper) new MapToolEventBus().getMainEventBus().unregister(controlled);
            check(Window.getWindows().length == 0, "no windows");
            NativeLibraryAssets.close();
        });
        client.close();
        System.out.println("PASS native datastore completion " + scenario);
    }

    private static boolean hasCause(Throwable error, Class<? extends Throwable> type) {
        for (var cause = error; cause != null; cause = cause.getCause())
            if (type.isInstance(cause)) return true;
        return false;
    }

    /** Delay the native store conversion of one seeded value through its public DataValue contract. */
    private static final class DelayedValue {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        DataValue value() {
            var original = DataValueFactory.fromLong("number", 17);
            return (DataValue) Proxy.newProxyInstance(DataValue.class.getClassLoader(),
                    new Class<?>[]{DataValue.class}, (proxy, method, args) -> {
                        if (method.getName().equals("getDataType")) {
                            started.countDown();
                            if (!release.await(10, TimeUnit.SECONDS))
                                throw new AssertionError("Native conversion gate exceeded deadline");
                        }
                        try {
                            return method.invoke(original, args);
                        } catch (InvocationTargetException error) {
                            throw error.getCause();
                        }
                    });
        }
    }

    /** Controlled futures test the scoped wait itself using isolated local values and no transport. */
    private static final class ControlledWrites {
        final CountDownLatch firstStarted = new CountDownLatch(1);
        final CountDownLatch secondStarted = new CountDownLatch(1);
        final CompletableFuture<Integer> first = new CompletableFuture<>();
        final CompletableFuture<Integer> second = new CompletableFuture<>();
        final AtomicInteger value = new AtomicInteger();
        final AtomicInteger firstRead = new AtomicInteger();
        final AtomicInteger secondRead = new AtomicInteger();
        final AtomicReference<Throwable> failure = new AtomicReference<>();

        @com.google.common.eventbus.Subscribe
        public void selectionChanged(SelectionModel.SelectionChanged event) {
            try {
                NativeExecution.completeScriptDataWrite(() -> {
                    var write = first.thenAccept(value::set);
                    firstStarted.countDown();
                    return write;
                });
                firstRead.set(value.get());
            } catch (ParserException | RuntimeException error) {
                failure.set(error);
            }
            // A caught exception must still prevent a subsequent scoped write from starting.
            try {
                NativeExecution.completeScriptDataWrite(() -> {
                    var write = second.thenAccept(value::set);
                    secondStarted.countDown();
                    return write;
                });
                secondRead.set(value.get());
            } catch (ParserException | RuntimeException error) {
                failure.compareAndSet(null, error);
            }
        }
    }
}
