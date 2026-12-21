// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.awt.Window;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.maptool.client.functions.UserDefinedMacroFunctions;
import net.rptools.maptool.client.script.javascript.JSMacro;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.client.ui.zone.SelectionModel;
import net.rptools.maptool.events.MapToolEventBus;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.library.AddOnsAddedEvent;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.server.proto.TransferableAddOnLibraryDto;
import static net.rptools.maptool.headless.NativeRegistrationTests.*;

/** Lifecycle tests with real native callbacks and an isolated process timeout. */
public final class NativeRegistrationLifecycleTests {
    private static final String INIT_JS = "library/public/init.js";
    private static final String INIT_MTS = "library/mtscript/public/init.mts";
    private static final String PROBE = "MTScript.registerMacro('fixture.initprobe', () => 42);";
    private static final String WAIT = "const deadline = Date.now() + 1000; while (Date.now() < deadline) {}";

    public static void main(String[] args) {
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(45_000); } catch (InterruptedException ignored) { return; }
            System.err.println("UNCERTAIN fixture process exceeded shutdown deadline");
            Runtime.getRuntime().halt(2);
        });
        int exit = 1;
        try {
            if (args[0].equals("timeout")) verifyTimeoutProcess();
            else run(args[0]);
            exit = 0;
        } catch (Throwable error) {
            error.printStackTrace();
        } finally {
            System.exit(exit);
        }
    }

    private static void run(String scenario) throws Exception {
        var client = startFixture("false-flag");
        Map<String, String> overrides = switch (scenario) {
            case "js-failure" -> Map.of(INIT_JS, PROBE + "throw new Error('fixture-js-error');");
            case "mts-failure" -> Map.of(INIT_MTS, callback("init") + "[h:assert(0,'fixture-mts-error',0)]");
            case "exec-rejected" -> Map.of(INIT_MTS, callback("init") + "[h:execFunction('abs','[]',0,'self')]");
            case "deferred-exec" -> Map.of(INIT_MTS, callback("init") + "[h:execFunction('abs','[]',1,'self')]");
            case "cancel-js", "stale-reference" -> Map.of(INIT_JS, WAIT + PROBE);
            case "replace-mts" -> Map.of(INIT_JS, "MTScript.registerMacro('fixture.initprobe', () => {" + WAIT + "return 42;});");
            case "timeout-return" -> Map.of(INIT_MTS, "[h:deselectTokens()]" + callback("init"));
            case "timeout-child" -> Map.of(INIT_JS, "while (true) {}");
            case "ready", "prepared-cancel", "timeout-finish" -> Map.of();
            default -> throw new IllegalArgumentException("Unknown fixture scenario");
        };
        var parameters = prepare(archive(overrides));
        var authorization = new AtomicReference<NativeExecution.Authorization>();
        var initialization = new AtomicReference<NativeExecution.Initialization>();
        boolean timedOut = scenario.equals("timeout-return") || scenario.equals("timeout-finish");
        var pause = new TimeoutPause(scenario.equals("timeout-return"));
        EventQueue.invokeAndWait(() -> {
            var approved = Set.of(NativeAddOns.resolve(NAMESPACE, parameters.get("assetKey").getAsString()));
            var grant = NativeExecution.authorize(client, parameters, approved);
            authorization.set(grant);
            check(NativeExecution.state(grant) == NativeExecution.State.PREPARED, "prepared state");
            check(!NativeExecution.executionReady(grant), "preparation is not execution readiness");
            rejects(() -> new LibraryManager().registerControlledAddOnLibrary(grant.library(), ignored -> {}));
            check(!new LibraryManager().addOnLibraryExists(NAMESPACE), "native registration requires authorization in progress");
            if (scenario.equals("prepared-cancel")) {
                NativeLibraryAssets.cancel(parameters);
                check(NativeExecution.state(grant) == NativeExecution.State.STALE, "cancelled preparation stale");
                rejects(() -> NativeExecution.initialize(grant));
                return;
            }
            // Even an independently posted native added event cannot establish execution readiness.
            var bus = new MapToolEventBus().getMainEventBus();
            bus.post(new AddOnsAddedEvent(Set.of(grant.library().getLibraryInfo().join())));
            check(!NativeExecution.executionReady(grant), "independent registration event is insufficient");
            if (timedOut) bus.register(pause);
            var started = NativeExecution.initialize(grant);
            initialization.set(started);
            check(started.state() == NativeExecution.State.INITIALIZING, "initializing state");
            check(NativeExecution.initialize(grant) == started, "duplicate initialization coalesced");
            check(NativeExecution.authorize(client, parameters, approved) == grant, "duplicate authorization coalesced");
            rejects(() -> {
                try { started.await(1, TimeUnit.SECONDS); }
                catch (InterruptedException | ExecutionException | TimeoutException error) { throw new AssertionError(error); }
            });
            check(!NativeExecution.executionReady(grant), "namespace presence is insufficient");
        });
        if (scenario.equals("prepared-cancel")) {
            client.close();
            System.out.println("PASS lifecycle " + scenario);
            return;
        }

        var started = initialization.get();
        var grant = authorization.get();
        if (scenario.equals("timeout-child")) {
            waitPhase(started, "onInit JavaScript");
            try {
                started.await(2, TimeUnit.SECONDS);
                throw new AssertionError("Non-returning callback completed");
            } catch (TimeoutException expected) {
                check(started.uncertain() && !started.nativeFinished(), "timeout reports uncertain native outcome");
                System.err.println("UNCERTAIN native initialization timeout in " + started.phase() + "; fresh JVM required");
                Runtime.getRuntime().halt(2);
            }
        }
        if (timedOut) pause.verifyTimeout(started);
        boolean delayed = Set.of("cancel-js", "stale-reference", "replace-mts").contains(scenario);
        if (delayed) {
            waitPhase(started, scenario.equals("replace-mts") ? "onInit MTScript" : "onInit JavaScript");
            check(!started.completion().isDone(), "actual delayed native callback still pending");
            EventQueue.invokeAndWait(() -> {
                if (scenario.equals("cancel-js")) NativeLibraryAssets.cancel(parameters);
                else if (scenario.equals("stale-reference")) NativeAddOns.add(java.util.List.of(
                        TransferableAddOnLibraryDto.newBuilder().setNamespace(NAMESPACE).setVersion("2")
                                .setAssetKey("00000000000000000000000000000002").build()));
                else replaceCampaign(client);
                check(started.state() == NativeExecution.State.STALE, "in-flight initialization becomes stale");
                check(started.uncertain(), "in-flight invalidation reports uncertain effects");
            });
        }
        Throwable failure = null;
        try { started.await(20, TimeUnit.SECONDS); }
        catch (ExecutionException error) { failure = error.getCause(); }
        waitNativeFinished(started);
        if (scenario.equals("ready") && failure != null) throw new AssertionError("Ready fixture failed", failure);
        if (!scenario.equals("ready")) check(failure != null, "failed or stale completion is exceptional");
        if (scenario.equals("js-failure")) check(hasCause(failure, org.graalvm.polyglot.PolyglotException.class), "actual JS exception captured");
        if (scenario.equals("mts-failure")) check(hasCause(failure, net.rptools.parser.ParserException.class), "actual MTScript exception captured");
        EventQueue.invokeAndWait(() -> {
            if (scenario.equals("ready")) {
                check(started.state() == NativeExecution.State.READY && NativeExecution.executionReady(grant), "actual native completion establishes readiness");
                check(NativeExecution.initialize(grant) == started, "completed initialization coalesced");
                verifyTrust();
                replaceCampaign(client);
                check(started.state() == NativeExecution.State.STALE && !NativeExecution.executionReady(grant), "same advertised identity across campaign replacement is stale");
                check(!started.uncertain(), "replacement after successful completion has no pending outcome");
            } else {
                check(started.state() == (delayed || timedOut ? NativeExecution.State.STALE : NativeExecution.State.FAILED), "terminal lifecycle state");
                if (timedOut) check(started.uncertain(), "late native completion must preserve timeout uncertainty");
                check(!NativeExecution.executionReady(grant), "failed or late completion cannot establish readiness");
            }
            check(JSMacro.isFunctionDefined("js.fixture.initprobe"), "partial or completed JS registration observed");
            boolean hasAlias = UserDefinedMacroFunctions.getInstance().isFunctionDefined("fixture.initalias");
            check(hasAlias == !Set.of("js-failure", "cancel-js", "stale-reference").contains(scenario), "partial native MTScript state");
            boolean exec = scenario.equals("exec-rejected") || scenario.equals("deferred-exec");
            check(client.attempts().size() == (exec ? 1 : 0), "no unexpected asset or mutation requests");
            if (exec) check(client.attempts().getFirst().operation().equals("execFunction"), "native execution request rejected before local or remote transmission");
            rejects(() -> NativeExecution.initialize(grant));
            try {
                NativeExecution.authorize(client, parameters, Set.of(new NativeAddOns.Reference(
                        NAMESPACE, "1", parameters.get("assetKey").getAsString())));
                throw new AssertionError("Fresh JVM requirement did not reject authorization");
            } catch (IllegalStateException expected) {
                check(expected.getMessage().contains("Fresh JVM required"), "fresh JVM required after partial or stale registration");
            }
            check(Window.getWindows().length == 0, "no windows");
            NativeLibraryAssets.close();
        });
        client.close();
        System.out.println("PASS lifecycle " + scenario);
    }

    /** Hold the EDT at one of two native boundaries while the test thread times out. */
    private static final class TimeoutPause {
        private final boolean duringCallback;
        private final CountDownLatch paused = new CountDownLatch(1);
        private final CompletableFuture<Void> resume = new CompletableFuture<>();

        TimeoutPause(boolean duringCallback) {
            this.duringCallback = duringCallback;
        }

        @com.google.common.eventbus.Subscribe
        public void selectionChanged(SelectionModel.SelectionChanged event) {
            // deselectTokens() posts synchronously, so the timeout queues expiry before callback return.
            if (duringCallback) pause();
        }

        @com.google.common.eventbus.Subscribe
        public void added(AddOnsAddedEvent event) {
            // The added event queues this pause just ahead of finish(), with expiry behind it.
            if (!duringCallback) EventQueue.invokeLater(this::pause);
        }

        private void pause() {
            paused.countDown();
            resume.orTimeout(10, TimeUnit.SECONDS).join();
        }

        void verifyTimeout(NativeExecution.Initialization started) throws Exception {
            check(paused.await(15, TimeUnit.SECONDS), "native timeout boundary reached");
            var finishedAtExpiry = new CompletableFuture<Boolean>();
            try {
                if (duringCallback) check(started.phase().equals("onInit MTScript"), "inside MTScript callback");
                started.await(1, TimeUnit.MILLISECONDS);
                throw new AssertionError("Expected timeout before native completion");
            } catch (TimeoutException expected) {
                check(started.uncertain() && !started.nativeFinished(), "immediate timeout uncertainty");
                // Queue the observation immediately after expiry, then release the EDT.
                EventQueue.invokeLater(() -> finishedAtExpiry.complete(started.nativeFinished()));
            } finally {
                check(resume.complete(null), "native timeout pause exceeded deadline");
            }
            check(finishedAtExpiry.get(10, TimeUnit.SECONDS) == !duringCallback, "native finish and expiry order");
        }
    }

    private static void replaceCampaign(NativeFixtureClient client) {
        var replacement = new Campaign();
        replacement.setId(client.getCampaign().getId());
        client.getCampaign().getZones().forEach(replacement::putZone);
        client.setCampaign(replacement);
        StageOne.campaignReceived();
        NativeAdapter.selection.reconcile(client);
    }

    private static void verifyTrust() {
        var engine = JSScriptEngine.getJSScriptEngine();
        try {
            engine.evalAddOnScript("addon:" + NAMESPACE, "MTScript.registerMacro('fixture.untrusted', () => 0)", false);
            throw new AssertionError("Untrusted invocation of trusted add-on context succeeded");
        } catch (net.rptools.parser.ParserException expected) {
            check(!JSMacro.isFunctionDefined("js.fixture.untrusted"), "untrusted registration rejected");
        } catch (javax.script.ScriptException error) {
            throw new AssertionError(error);
        }
    }

    private static void waitPhase(NativeExecution.Initialization initialization, String phase) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!initialization.phase().equals(phase)) {
            if (initialization.completion().isDone() || System.nanoTime() >= deadline)
                throw new AssertionError("Callback phase unavailable: " + initialization.phase());
            Thread.sleep(5);
        }
    }

    private static void waitNativeFinished(NativeExecution.Initialization initialization) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!initialization.nativeFinished()) {
            if (System.nanoTime() >= deadline) throw new AssertionError("Native completion timed out");
            Thread.sleep(5);
        }
    }

    private static boolean hasCause(Throwable error, Class<?> type) {
        for (var cause = error; cause != null; cause = cause.getCause()) if (type.isInstance(cause)) return true;
        return false;
    }

    private static void rejects(Runnable operation) {
        try { operation.run(); }
        catch (IllegalStateException | IllegalArgumentException expected) { return; }
        throw new AssertionError("Expected rejection");
    }

    private static void verifyTimeoutProcess() throws Exception {
        var directory = Files.createTempDirectory(Path.of(System.getProperty("MAPTOOL_DATADIR")), "timeout-");
        var log = directory.resolve("output.log");
        var java = Path.of(System.getProperty("java.home"), "bin", "java.exe").toString();
        var child = new ProcessBuilder(java, "-Djava.awt.headless=true", "-Dmaptool.stageOne=true",
                "-DMAPTOOL_DATADIR=" + directory, "-DMAPTOOL_LOGDIR=" + directory.resolve("logs"),
                "-cp", System.getProperty("java.class.path"), NativeRegistrationLifecycleTests.class.getName(), "timeout-child")
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            check(child.waitFor(30, TimeUnit.SECONDS), "bounded JVM shutdown");
            check(child.exitValue() == 2, "uncertain native timeout exit code");
            check(Files.readString(log).contains("UNCERTAIN native initialization timeout in onInit JavaScript; fresh JVM required"),
                    "uncertain outcome and fresh JVM requirement recorded");
            System.out.println("PASS lifecycle bounded process shutdown and uncertain outcome");
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly();
                check(child.waitFor(5, TimeUnit.SECONDS), "fixture child exited after forced shutdown");
            }
        }
    }
}
