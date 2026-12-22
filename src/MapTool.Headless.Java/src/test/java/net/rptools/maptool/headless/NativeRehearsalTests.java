// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.model.library.LibraryManager;

import static net.rptools.maptool.headless.NativeRegistrationTests.*;

/** Socket-free native callback integration, with one disposable JVM per scenario. */
public final class NativeRehearsalTests {
    private static final String TYPE = "addon:";
    private static final String DATA_NAMESPACE = "fixture.registration";
    private static final String LIB_WRITE = "[h:setLibProperty('number', 23, '" + NAMESPACE + "')]";
    private static final String DATA_WRITE = "[h:data.setData('addon:', 'fixture.registration', 'next', 42)]";
    private static final String CHECK_WRITES =
            "[h:assert(data.getData('addon:', 'fixture.registration', 'number') == 23, 'first value', 0)]"
            + "[h:assert(data.getData('addon:', 'fixture.registration', 'next') == 42, 'second value', 0)]";

    public static void main(String[] args) {
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(45_000); } catch (InterruptedException ignored) { return; }
            System.err.println("UNCERTAIN rehearsal fixture exceeded shutdown deadline");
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
        var effects = new Effects();
        var client = startFixture("false-flag", new NativeFixtureClient(effects));
        var store = new DataStoreManager().getDefaultDataStoreForRemoteUpdate();
        store.setLongProperty(TYPE, DATA_NAMESPACE, "number", 17).get(5, TimeUnit.SECONDS);
        store.setLongProperty(TYPE, DATA_NAMESPACE, "next", 5).get(5, TimeUnit.SECONDS);
        String defer = "[h:execFunction('abs','[]',1,'self')]";
        var callback = switch (scenario) {
            case "success" -> LIB_WRITE + DATA_WRITE + CHECK_WRITES + defer;
            case "early-write" -> DATA_WRITE + LIB_WRITE + defer;
            case "immediate-dispatch" -> LIB_WRITE + DATA_WRITE + CHECK_WRITES
                    + "[h:execFunction('abs','[]',0,'self')]";
            default -> throw new IllegalArgumentException(scenario);
        };
        var parameters = prepare(archive(Map.of("library/mtscript/public/init.mts", callback)));
        var initialization = new AtomicReference<NativeExecution.Initialization>();
        EventQueue.invokeAndWait(() -> {
            effects.grant = NativeExecution.authorize(client, parameters,
                    Set.of(NativeAddOns.resolve(NAMESPACE, parameters.get("assetKey").getAsString())));
            initialization.set(NativeExecution.initialize(effects.grant));
            check(!initialization.get().completion().isDone(), "native initialization pending");
            check(!NativeExecution.executionReady(effects.grant), "preflight is not execution-ready");
        });
        var result = initialization.get();
        Throwable failure = null;
        try { result.completion().get(25, TimeUnit.SECONDS); }
        catch (ExecutionException error) { failure = error.getCause(); }
        boolean success = scenario.equals("success");
        boolean early = scenario.equals("early-write");
        if (success && failure != null) throw new AssertionError("Rehearsal failed in " + result.phase(), failure);
        check(success == (failure == null) && result.nativeFinished() && !result.uncertain(),
                "native callback chain settled with expected completion");
        check(result.state() == (success ? NativeExecution.State.READY : NativeExecution.State.FAILED),
                "rehearsal initialization state");
        check(client.attempts().isEmpty(), "no server command or transport attempt, including peer delivery");
        var expected = early ? List.of() : List.of("number", "next");
        check(effects.writes.equals(expected) && effects.completed == expected.size(), "exact matched native writes");
        check(effects.refused == (early ? 1 : 0), "unexpected write refused before supplier");
        check(effects.withheld == success, "only approved deferred request withheld");
        check(store.getProperty(TYPE, DATA_NAMESPACE, "number").get().asLong() == (early ? 17 : 23),
                "first local value");
        check(store.getProperty(TYPE, DATA_NAMESPACE, "next").get().asLong() == (early ? 5 : 42),
                "early refused write preserves original local value");
        var dispatches = result.dispatchAttempts();
        check(dispatches.size() == (early ? 0 : 1), "exact native dispatch attempts");
        if (!early) {
            var dispatch = dispatches.getFirst();
            check(dispatch.operation().equals("execFunction") && dispatch.name().equals("abs")
                    && dispatch.phase().equals("onInit MTScript") && dispatch.targets().equals(List.of("self"))
                    && dispatch.deferred() == success, "native dispatch identity");
            check(dispatch.state() == (success ? NativeDispatch.State.WITHHELD : NativeDispatch.State.REJECTED),
                    "native dispatch disposition");
            if (!success) check(dispatch.rejection() == NativeDispatch.Rejection.EFFECT_NOT_AUTHORIZED,
                    "immediate dispatch rejected");
        }
        EventQueue.invokeAndWait(() -> {
            check(!NativeExecution.executionReady(effects.grant), "rehearsal never grants execution readiness");
            check(new LibraryManager().addOnLibraryExists(NAMESPACE), "native registration occurred");
            check(client.attempts().isEmpty(), "no queued peer delivery after native completion");
            NativeLibraryAssets.close();
        });
        client.close();
        System.out.println("PASS native rehearsal " + scenario);
    }

    private static final class Effects implements NativeFixtureClient.Rehearsal {
        private NativeExecution.Authorization grant;
        private final List<String> writes = new ArrayList<>();
        private String armed;
        private int completed;
        private int refused;
        private boolean withheld;

        @Override public synchronized void beforeWrite(String type, String namespace, String property) {
            check(EventQueue.isDispatchThread(), "native write enters contract on EDT");
            check(new LibraryManager().addOnLibraryExists(NAMESPACE), "already registered before native write");
            check(!NativeExecution.executionReady(grant), "native registration does not grant execution readiness");
            check(TYPE.equals(type) && DATA_NAMESPACE.equals(namespace) && armed == null && !withheld,
                    "write address and order");
            if (completed >= 2 || !List.of("number", "next").get(completed).equals(property)) {
                refused++;
                throw new IllegalStateException("Unexpected fixture write order");
            }
            armed = property;
        }

        @Override public synchronized void acceptWrite(String type, String namespace, GameDataValueDto value) {
            check(TYPE.equals(type) && DATA_NAMESPACE.equals(namespace) && value.getName().equals(armed)
                    && writes.size() == completed, "native write matches armed address");
            check(value.getValueCase() == GameDataValueDto.ValueCase.LONG_VALUE
                    && value.getLongValue() == (completed == 0 ? 23 : 42), "native write value");
            writes.add(value.getName());
        }

        @Override public synchronized void afterWrite() {
            check(armed != null && writes.size() == completed + 1, "native write completed after acknowledgement");
            completed++;
            armed = null;
        }

        @Override public synchronized void withholdFunction(String name, List<Object> args, boolean deferred,
                                                             Collection<String> targets) {
            if (!"abs".equals(name) || !args.isEmpty() || !deferred || !List.copyOf(targets).equals(List.of("self"))
                    || completed != 2 || armed != null || withheld)
                throw new IllegalStateException("Unexpected fixture deferred call");
            withheld = true;
        }
    }
}
