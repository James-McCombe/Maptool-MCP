// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.MTScriptDataConversion;
import net.rptools.maptool.model.gamedata.data.DataType;
import net.rptools.maptool.model.gamedata.data.DataValue;
import net.rptools.maptool.model.library.Library;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.addon.AddOnLibrary;
import net.rptools.parser.ParserException;

/** Execution authorization and lifecycle for the isolated synthetic sessions. */
public final class NativeExecution {
    enum State { PREPARED, INITIALIZING, READY, FAILED, STALE }
    enum Scope { ORDINARY_ONLY, SYNTHETIC_LIFECYCLE }

    private static final Set<String> LIFECYCLE_PHASES = Set.of("create data namespace", "create data flag",
            "data initial flag", "first initialization required", "first initialization flag");
    private static final Set<String> CALLBACK_PHASES = Set.of("sheets", "onFirstInit JavaScript",
            "onFirstInit MTScript", "onInit JavaScript", "onInit MTScript");

    static final class Authorization {
        private final MapToolClient client;
        private final Campaign campaign;
        private final long generation;
        private final NativeAddOns.Reference reference;
        private final AddOnLibrary library;
        private final Scope scope;
        private final String approvedCampaignId;

        private Authorization(MapToolClient client, NativeAddOns.Reference reference, AddOnLibrary library,
                              Scope scope, String approvedCampaignId) {
            this.client = client;
            this.campaign = client.getCampaign();
            this.generation = StageOne.campaignGeneration();
            this.reference = reference;
            this.library = library;
            this.scope = scope;
            this.approvedCampaignId = approvedCampaignId;
        }

        AddOnLibrary library() { return library; }

        private boolean connectedProbe() { return approvedCampaignId != null; }

        private NativeRehearsalClient rehearsalFixture() {
            return client instanceof NativeRehearsalClient fixture && fixture.rehearsal() != null
                    ? fixture : null;
        }

        private int fixtureAttempts() {
            return client instanceof NativeFixtureClient fixture ? fixture.attempts().size() : 0;
        }
    }

    // All lifecycle transitions occur on the EDT. Entries cannot outlive their prepared resources
    // unless native registration may already have begun, in which case the JVM must be replaced.
    private static final Map<Authorization, Initialization> initializations = new HashMap<>();
    private static volatile boolean freshJvmRequired;
    private static final ThreadLocal<Initialization> activeCallback = new ThreadLocal<>();

    static final class Initialization {
        private final Authorization authorization;
        private final CompletableFuture<Void> completion = new CompletableFuture<>();
        private final List<NativePresentation.Observation> presentation = new ArrayList<>();
        private final List<NativeDispatch.Attempt> dispatchAttempts = Collections.synchronizedList(new ArrayList<>());
        private int initialAttempts;
        private volatile State state = State.PREPARED;
        private volatile String phase = "prepared";
        private volatile boolean uncertain;
        private volatile boolean nativeFinished;
        private Throwable scriptDataFailure;
        private boolean registrationWindow;
        private boolean registrationVerified;
        private boolean callbackAllowed;

        private Initialization(Authorization authorization) {
            this.authorization = authorization;
        }

        CompletableFuture<Void> completion() { return completion.copy(); }
        State state() { return state; }
        String phase() { return phase; }
        boolean uncertain() { return uncertain; }
        boolean nativeFinished() { return nativeFinished; }
        List<NativePresentation.Observation> presentation() { return List.copyOf(presentation); }
        List<NativeDispatch.Attempt> dispatchAttempts() { return List.copyOf(dispatchAttempts); }

        void trackDispatch(NativeDispatch.Attempt attempt) { dispatchAttempts.add(attempt); }

        boolean localOnlyProbe() { return authorization.connectedProbe() && !rehearsal(); }

        boolean rehearsal() { return authorization.rehearsalFixture() != null; }

        private void requireRehearsalPhase() {
            if (activeCallback.get() != this || !"onInit MTScript".equals(phase)
                    || authorization.scope != Scope.ORDINARY_ONLY || !rehearsal())
                throw new IllegalStateException("Rehearsal effect is outside ordinary MTScript initialization");
            requireDispatchPrerequisites();
            if (scriptDataFailure != null) throw new CompletionException(scriptDataFailure);
        }

        void withholdRehearsalFunction(String name, List<Object> arguments, boolean deferred,
                                       Collection<String> targets) {
            requireRehearsalPhase();
            if (dispatchAttempts.size() != 1 || !deferred || !List.copyOf(targets).equals(List.of("self")))
                throw new IllegalStateException("Rehearsal only permits one deferred self-call request");
            authorization.rehearsalFixture().rehearsal().withholdFunction(name, arguments, deferred, targets);
        }

        void retainRehearsalFailure(RuntimeException failure) {
            if (scriptDataFailure == null) scriptDataFailure = failure;
        }

        void requireDispatchPrerequisites() {
            if (state != State.INITIALIZING || !registrationVerified)
                throw new IllegalStateException("Dispatch authorization expired");
            requirePrerequisites(authorization);
        }

        void await(long timeout, TimeUnit unit) throws InterruptedException, ExecutionException, TimeoutException {
            if (EventQueue.isDispatchThread()) throw new IllegalStateException("Cannot await initialization on EDT");
            try {
                completion.get(timeout, unit);
            } catch (TimeoutException error) {
                // A timeout cannot undo native effects or interrupt a blocked interpreter safely.
                uncertain = true;
                freshJvmRequired = true;
                EventQueue.invokeLater(this::stale);
                throw error;
            }
        }

        private void advance(String next) {
            if (state != State.INITIALIZING) throw new IllegalStateException("Initialization no longer eligible");
            if (scriptDataFailure != null) throw new CompletionException(scriptDataFailure);
            requirePrerequisites(authorization);
            if (dispatchAttempts.stream().anyMatch(attempt -> attempt.state() != NativeDispatch.State.WITHHELD))
                throw new IllegalStateException("Native peer execution attempted");
            if (authorization.fixtureAttempts() != initialAttempts)
                throw new IllegalStateException("Outbound fixture command attempted");
            if (presentation.stream().anyMatch(NativePresentation.Observation::blocksReadiness))
                throw new IllegalStateException("Unresolved native presentation or interaction");
            phase = next;
            if (authorization.scope == Scope.ORDINARY_ONLY && (LIFECYCLE_PHASES.contains(next)
                    || next.startsWith("onFirstInit ")))
                throw new IllegalStateException("Ordinary initialization does not authorize lifecycle operations");
            callbackAllowed = CALLBACK_PHASES.contains(next);
        }

        private void preflight() {
            phase = "ordinary initialization preflight";
            try {
                var store = new DataStoreManager().getDefaultDataStoreForRemoteUpdate();
                // Match the namespace normalization in native AddOnLibrary.getLibraryData().
                store.getProperty("addon:", authorization.reference.namespace().toLowerCase(), "internal:needsInit")
                        .orTimeout(5, TimeUnit.SECONDS)
                        .whenCompleteAsync(this::finishPreflight, EventQueue::invokeLater);
            } catch (RuntimeException error) {
                finish(error);
            }
        }

        private void finishPreflight(DataValue flag, Throwable error) {
            if (state != State.INITIALIZING) {
                nativeFinished = true;
                return;
            }
            try {
                requirePrerequisites(authorization);
                if (error != null) throw new CompletionException(error);
                if (flag == null || flag.isUndefined() || flag.getDataType() != DataType.BOOLEAN || flag.asBoolean())
                    throw new IllegalStateException("Ordinary initialization requires a native boolean false flag");
            } catch (RuntimeException failure) {
                finish(failure);
                return;
            }
            beginNativeRegistration();
        }

        private void beginNativeRegistration() {
            try {
                advance("register"); // Revalidate the grant after the async preflight.
                registrationWindow = true;
                new LibraryManager().registerControlledAddOnLibrary(authorization.library(), this::advance)
                        .whenCompleteAsync((ignored, error) -> finish(error), EventQueue::invokeLater);
            } catch (RuntimeException error) {
                finish(error);
            } finally {
                registrationWindow = false;
            }
        }

        private void stale() {
            if (state == State.FAILED || state == State.STALE) return;
            if (state == State.INITIALIZING || state == State.READY) {
                freshJvmRequired = true;
                // A late native return cannot resolve effects already marked uncertain by await().
                if (!nativeFinished) uncertain = true;
            }
            state = State.STALE;
            if (scriptDataFailure != null) recordFailure(scriptDataFailure);
            completion.completeExceptionally(new IllegalStateException("Execution eligibility expired", scriptDataFailure));
        }

        private void finish(Throwable error) {
            nativeFinished = true;
            if (state != State.INITIALIZING) return; // Late completion cannot resurrect an expired authorization.
            try {
                requirePrerequisites(authorization);
            } catch (RuntimeException expired) {
                stale();
                return;
            }
            try {
                if (scriptDataFailure != null) throw new CompletionException(scriptDataFailure);
                if (error != null) throw new java.util.concurrent.CompletionException(error);
                advance("complete");
                state = State.READY;
                completion.complete(null);
            } catch (RuntimeException failure) {
                state = State.FAILED;
                freshJvmRequired = true;
                recordFailure(failure);
                completion.completeExceptionally(failure);
            }
        }

        private void recordFailure(Throwable cause) {
            while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
            presentation.add(new NativePresentation.Observation("failure", Map.of(
                    "phase", phase, "type", cause.getClass().getName(),
                    "message", Objects.toString(cause.getMessage(), "")), true));
        }
    }

    static Initialization initialize(Authorization authorization) {
        invalidateStale();
        requirePrerequisites(authorization);
        var initialization = initializations.get(authorization);
        if (initialization.state == State.INITIALIZING || initialization.state == State.READY) return initialization;
        if (initialization.state != State.PREPARED) throw new IllegalStateException("Initialization unavailable");
        if (authorization.fixtureAttempts() != 0)
            throw new IllegalStateException("Fixture has prior outbound attempts");
        initialization.state = State.INITIALIZING;
        initialization.initialAttempts = authorization.fixtureAttempts();
        if (authorization.scope == Scope.ORDINARY_ONLY) initialization.preflight();
        else initialization.beginNativeRegistration();
        return initialization;
    }

    /** Called by the native registration overlay before touching its namespace map. */
    public static void verifyNativeRegistration(AddOnLibrary library) {
        if (!EventQueue.isDispatchThread()) throw new IllegalStateException("Registration must run on EDT");
        for (var entry : initializations.entrySet()) {
            var initialization = entry.getValue();
            if (entry.getKey().library == library && initialization.state == State.INITIALIZING
                    && initialization.registrationWindow && !initialization.registrationVerified) {
                requirePrerequisites(entry.getKey());
                initialization.registrationVerified = true;
                return;
            }
        }
        throw new IllegalStateException("Native registration is not authorized");
    }

    public static final class CallbackScope implements AutoCloseable {
        private final NativePresentation.Scope observation;

        private CallbackScope(Initialization initialization) {
            if (activeCallback.get() != null) throw new IllegalStateException("Nested controlled callback");
            observation = new NativePresentation.Scope(initialization.authorization.library,
                    initialization.presentation, initialization.phase);
            activeCallback.set(initialization);
        }

        @Override public void close() {
            activeCallback.remove();
            observation.close();
        }
    }

    /** Called at the native synchronous callback boundary, after its phase gate. */
    public static CallbackScope observeCallback(AddOnLibrary library) {
        if (!EventQueue.isDispatchThread()) throw new IllegalStateException("Callback must run on EDT");
        for (var entry : initializations.entrySet()) {
            var initialization = entry.getValue();
            if (entry.getKey().library == library && initialization.state == State.INITIALIZING
                    && initialization.registrationVerified && initialization.callbackAllowed) {
                requirePrerequisites(entry.getKey());
                initialization.callbackAllowed = false;
                return new CallbackScope(initialization);
            }
        }
        throw new IllegalStateException("Native callback is not authorized");
    }

    static Initialization activeCallbackInitialization() { return activeCallback.get(); }

    /** Retain native value conversion, except for asset references that can wait for a server. */
    public static DataValue parseScriptDataValue(String name, Object value) {
        if (activeCallback.get() != null && value instanceof String text && text.startsWith("asset://"))
            throw new IllegalArgumentException("Asset references are unsupported in controlled datastore writes");
        return new MTScriptDataConversion().parseMTScriptString(name, value);
    }

    /** Complete only native script writes whose future can settle without a queued EDT callback. */
    public static void completeScriptDataWrite(Supplier<CompletableFuture<?>> start) throws ParserException {
        completeScriptDataWrite(null, null, null, null, start);
    }

    /** Carries the native datastore address into the opt-in rehearsal's pre-write gate. */
    public static void completeScriptDataWrite(String type, String namespace, String property,
                                               Supplier<CompletableFuture<?>> start) throws ParserException {
        completeScriptDataWrite(type, namespace, property, null, start);
    }

    /** A library-property write uses the resolved native library object, including legacy token libraries. */
    public static void completeScriptDataWrite(Library library, String property,
                                               Supplier<CompletableFuture<?>> start) throws ParserException {
        completeScriptDataWrite(null, null, property, library, start);
    }

    private static void completeScriptDataWrite(String type, String namespace, String property, Library library,
                                                Supplier<CompletableFuture<?>> start) throws ParserException {
        var initialization = activeCallback.get();
        if (initialization == null) {
            start.get(); // Preserve the ordinary native asynchronous call.
            return;
        }
        // A script can catch a ParserException. Retain the first failure for the phase gate
        // and refuse further writes through these call sites even if the interpreter resumes.
        if (initialization.scriptDataFailure != null)
            throw new ParserException(initialization.scriptDataFailure);
        var rehearsal = initialization.authorization.rehearsalFixture();
        try {
            requirePrerequisites(initialization.authorization);
            if (initialization.localOnlyProbe())
                throw new IllegalStateException("Connected synthetic probe does not authorize datastore writes");
            if (rehearsal != null) {
                initialization.requireRehearsalPhase();
                if (!initialization.dispatchAttempts.isEmpty())
                    throw new IllegalStateException("Rehearsal write after deferred self-call request");
                if (library != null) {
                    if (library != initialization.authorization.library())
                        throw new IllegalStateException("Rehearsal write targets an unauthorized library");
                    type = "addon:";
                    namespace = initialization.authorization.reference.namespace().toLowerCase(Locale.ROOT);
                }
                if (!"addon:".equals(type) || property == null || property.equals("internal:needsInit")
                        || !initialization.authorization.reference.namespace().toLowerCase(Locale.ROOT).equals(namespace))
                    throw new IllegalStateException("Rehearsal write targets an unauthorized datastore property");
                rehearsal.beforeWrite(type, namespace, property);
            }
            start.get().get(5, TimeUnit.SECONDS);
            requirePrerequisites(initialization.authorization);
            if (rehearsal != null) rehearsal.afterWrite();
        } catch (TimeoutException | InterruptedException error) {
            initialization.scriptDataFailure = error;
            initialization.uncertain = true;
            freshJvmRequired = true;
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new ParserException(error);
        } catch (ExecutionException | RuntimeException error) {
            Throwable cause = error;
            while ((cause instanceof ExecutionException || cause instanceof CompletionException)
                    && cause.getCause() != null) cause = cause.getCause();
            initialization.scriptDataFailure = cause;
            throw new ParserException(cause);
        } finally {
            if (rehearsal != null) rehearsal.cancelPendingWrite();
        }
    }

    static Authorization authorize(NativeFixtureClient client, JsonObject parameters,
                                   Set<NativeAddOns.Reference> approved) {
        return authorize(client, parameters, approved, Scope.ORDINARY_ONLY);
    }

    static Authorization authorize(NativeFixtureClient client, JsonObject parameters,
                                   Set<NativeAddOns.Reference> approved, Scope scope) {
        if (client == null || parameters == null || approved == null || scope == null)
            throw new IllegalArgumentException("Complete library authorization is required");
        if (client.rehearsal() != null && scope != Scope.ORDINARY_ONLY)
            throw new IllegalStateException("Rehearsal authorizes ordinary initialization only");
        requireContext(client);
        invalidateStale();
        requireContext(client);
        var library = NativeLibraryAssets.prepared(parameters);
        var reference = NativeAddOns.resolve(parameters.get("namespace").getAsString(),
                parameters.get("assetKey").getAsString());
        if (!approved.contains(reference)) throw new IllegalStateException("Library identity not authorized");
        for (var existing : initializations.keySet()) {
            if (existing.library == library && existing.reference.equals(reference)) {
                if (existing.scope != scope) throw new IllegalStateException("Library authorization scope changed");
                return existing;
            }
        }
        var authorization = new Authorization(client, reference, library, scope, null);
        initializations.put(authorization, new Initialization(authorization));
        return authorization;
    }

    /** The connected synthetic runner has one fixed, local-only ordinary initializer. */
    static Authorization authorizeConnectedSynthetic(NativeConnectedFixtureClient client, String approvedCampaignId) {
        requireConnectedContext(client, approvedCampaignId);
        invalidateStale();
        requireConnectedContext(client, approvedCampaignId);
        var reference = NativeProbeLibrary.reference();
        var parameters = NativeProbeLibrary.parameters();
        if (!NativeAddOns.isOnlyReference(reference))
            throw new IllegalStateException("Unexpected connected probe add-on identity");
        var library = NativeLibraryAssets.prepared(parameters);
        // Bind exact approved bytes in addition to the native asset key, which is MD5.
        if (!Arrays.equals(NativeProbeLibrary.archive(), NativeLibraryAssets.verifiedArchive(parameters)))
            throw new IllegalStateException("Unexpected connected probe archive");
        for (var existing : initializations.keySet()) {
            if (existing.library == library && existing.reference.equals(reference)) {
                if (existing.client != client || !approvedCampaignId.equals(existing.approvedCampaignId)
                        || existing.scope != Scope.ORDINARY_ONLY)
                    throw new IllegalStateException("Connected probe authorization changed");
                return existing;
            }
        }
        var authorization = new Authorization(client, reference, library, Scope.ORDINARY_ONLY, approvedCampaignId);
        initializations.put(authorization, new Initialization(authorization));
        return authorization;
    }

    /** One pinned, supervised ordinary initializer in the isolated PF2E runner. */
    static Authorization authorizeConnectedRehearsal(NativeConnectedFixtureClient client, String approvedCampaignId) {
        requireConnectedRehearsalContext(client, approvedCampaignId, false);
        invalidateStale();
        requireConnectedRehearsalContext(client, approvedCampaignId, false);
        var reference = NativeConnectedFixtureClient.PF2E_REFERENCE;
        var parameters = new JsonObject();
        parameters.addProperty("namespace", reference.namespace());
        parameters.addProperty("assetKey", reference.assetKey());
        var library = NativeLibraryAssets.prepared(parameters);
        if (!NativeConnectedFixtureClient.PF2E_ARCHIVE_SHA256.equals(
                NativeConnectedFixtureClient.sha256(NativeLibraryAssets.verifiedArchive(parameters)))
                || new LibraryManager().addOnLibraryExists(reference.namespace()) || !initializations.isEmpty())
            throw new IllegalStateException("Connected rehearsal library authorization unavailable");
        client.grantRehearsal();
        var authorization = new Authorization(client, reference, library, Scope.ORDINARY_ONLY, approvedCampaignId);
        initializations.put(authorization, new Initialization(authorization));
        return authorization;
    }

    static State state(Authorization authorization) {
        var initialization = initializations.get(authorization);
        return initialization == null ? State.STALE : initialization.state();
    }

    static boolean executionReady(Authorization authorization) {
        invalidateStale();
        return authorization != null && authorization.rehearsalFixture() == null && !freshJvmRequired
                && state(authorization) == State.READY;
    }

    static void invalidateStale() {
        if (!EventQueue.isDispatchThread()) throw new IllegalStateException("Lifecycle must run on EDT");
        var iterator = initializations.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            var initialization = entry.getValue();
            if (initialization.state == State.FAILED || initialization.state == State.STALE) continue;
            try {
                requirePrerequisites(entry.getKey());
                if (initialization.state == State.READY
                        && entry.getKey().fixtureAttempts() != initialization.initialAttempts)
                    throw new IllegalStateException("Deferred outbound fixture command attempted");
            } catch (RuntimeException expired) {
                boolean prepared = initialization.state == State.PREPARED;
                initialization.stale();
                if (prepared) iterator.remove();
            }
        }
    }

    static void requirePrerequisites(Authorization authorization) {
        if (authorization == null) throw new IllegalArgumentException("Missing library authorization");
        if (authorization.connectedProbe()) {
            var client = (NativeConnectedFixtureClient) authorization.client;
            if (authorization.rehearsalFixture() != null)
                requireConnectedRehearsalContext(client, authorization.approvedCampaignId, true);
            else requireConnectedContext(client, authorization.approvedCampaignId);
        } else requireContext((NativeFixtureClient) authorization.client);
        if (!initializations.containsKey(authorization)
                || authorization.generation != StageOne.campaignGeneration()
                || authorization.campaign != authorization.client.getCampaign())
            throw new IllegalStateException("Campaign authorization expired");
        var reference = authorization.reference;
        if (authorization.connectedProbe() && !NativeAddOns.isOnlyReference(reference))
            throw new IllegalStateException("Connected probe add-on identity changed");
        var parameters = new JsonObject();
        parameters.addProperty("namespace", reference.namespace());
        parameters.addProperty("assetKey", reference.assetKey());
        if (!reference.equals(NativeAddOns.resolve(reference.namespace(), reference.assetKey()))
                || NativeLibraryAssets.prepared(parameters) != authorization.library())
            throw new IllegalStateException("Prepared library authorization expired");
    }

    private static void requireContext(NativeFixtureClient client) {
        requireRuntimeContext(client);
        if (client.getState() != MapToolClient.State.New)
            throw new IllegalStateException("Native fixture execution prerequisites unavailable");
    }

    private static void requireConnectedContext(NativeConnectedFixtureClient client, String approvedCampaignId) {
        requireRuntimeContext(client);
        if (approvedCampaignId == null || !approvedCampaignId.equals(client.getCampaign().getId().toString())
                || !NativeConnectedFixtureClient.RUNNER.equals(client.getPlayer().getName())
                || client.getState() != MapToolClient.State.Connected || !client.getConnection().isAlive()
                || !client.clean() || !client.assetRequested() || !client.rosterMatches()
                || client.getPlayerList().stream().noneMatch(player ->
                        player.getName().equals(client.getPlayer().getName()) && player.isGM()))
            throw new IllegalStateException("Connected synthetic probe execution prerequisites unavailable");
    }

    private static void requireConnectedRehearsalContext(NativeConnectedFixtureClient client,
                                                          String approvedCampaignId, boolean granted) {
        requireRuntimeContext(client);
        if (!"client".equals(System.getProperty("isolated.mode")) || approvedCampaignId == null
                || !approvedCampaignId.equals(client.getCampaign().getId().toString())
                || !client.rehearsalCampaignMatches() || client.rehearsal() == null
                || client.rehearsalGranted() != granted
                || !NativeConnectedFixtureClient.PF2E_RUNNER.equals(client.getPlayer().getName())
                || client.getState() != MapToolClient.State.Connected || !client.getConnection().isAlive()
                || !client.clean() || !client.assetRequested() || !client.assetCompletelyReceived()
                || !client.rosterMatches() || !NativeAddOns.isOnlyReference(NativeConnectedFixtureClient.PF2E_REFERENCE)
                || !NativeConnectedFixtureClient.PF2E_REFERENCE.equals(client.expectedReference()))
            throw new IllegalStateException("Connected rehearsal execution prerequisites unavailable");
    }

    private static void requireRuntimeContext(MapToolClient client) {
        if (StageOne.campaignGeneration() > 1)
            throw new IllegalStateException("Fresh JVM required after campaign replacement");
        if (!EventQueue.isDispatchThread() || !Boolean.getBoolean("maptool.stageOne")
                || client == null || MapTool.getClient() != client
                || !StageOne.passiveRuntimeReady()
                || StageOne.campaignGeneration() == 0 || StageOne.failure.get() != null
                || StageOne.stopping.getCount() == 0 || NativeEvents.synchronizing()
                || !"ready".equals(NativeGameData.status()) || !client.getPlayer().isGM()
                || !NativeAdapter.selection.hasCurrentMap(client))
            throw new IllegalStateException("Native execution prerequisites unavailable");
        if (freshJvmRequired) throw new IllegalStateException("Fresh JVM required after native initialization");
    }
}
