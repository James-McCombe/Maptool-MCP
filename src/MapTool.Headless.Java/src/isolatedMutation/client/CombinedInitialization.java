// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.awt.Window;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.script.javascript.JSMacro;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.addon.AddOnLibrary;
import net.rptools.maptool.model.player.Player;

/** Isolated-only bridge from a single ordinary initializer to its retained native library. */
final class CombinedInitialization {
    private enum Phase { NEW, PREPARING, PREPARED, GRANTED, RETAINED, FAILED }

    private final IsolatedFrameworkPursuitIpc client;
    private final IsolatedFrameworkPursuitTransport wire;
    private final List<IsolatedOrdinaryWriter> effects;
    private final NativeAddOns.Reference reference;
    private volatile int nextEffect;
    private volatile IsolatedOrdinaryWriter pending;
    private volatile Phase phase = Phase.NEW;
    private Campaign campaign;
    private long generation;
    private JsonObject parameters;
    private volatile AddOnLibrary registered;

    CombinedInitialization(IsolatedFrameworkPursuitIpc client, IsolatedFrameworkPursuitTransport wire) {
        this.client = client;
        this.wire = wire;
        require(wire.combined());
        reference = IsolatedOrdinaryWriter.reference(wire.linked()
                ? LinkedFixture.advertisement() : CombinedFixture.advertisement());
        effects = IntStream.range(0, wire.expectedDataWrites())
                .mapToObj(index -> new IsolatedOrdinaryWriter(wire.dataEvidence(index))).toList();
    }

    NativeFixtureClient.Rehearsal rehearsal() { return effects.get(currentIndex()); }

    byte[] archive() { return wire.linked() ? LinkedFixture.archive() : CombinedFixture.archive(); }
    String function() { return wire.linked() ? LinkedFixture.FUNCTION : CombinedFixture.FUNCTION; }

    private int currentIndex() { return Math.min(nextEffect, effects.size() - 1); }
    private DatastoreWriteEvidence evidence() { return wire.dataEvidence(currentIndex()); }

    void beforeWrite(String type, String namespace, String property) {
        requireInitializationContext(client, true);
        if (pending != null || nextEffect >= effects.size() || wire.dataWrites() != nextEffect)
            throw evidence().fail("combined-pre-write");
        pending = effects.get(nextEffect);
        pending.beforeWrite(type, namespace, property);
    }

    void sendData(String type, String namespace, GameDataValueDto value, Runnable delegate) {
        // A rejected late gameplay effect retires the writer without erasing the
        // independently confirmed startup evidence.
        if (phase == Phase.RETAINED && !wire.dataArmed()) throw wire.reject("combined-late-data-command");
        var evidence = evidence();
        var writer = pending;
        if (phase != Phase.GRANTED || !wire.clean() || !wire.dataArmed() || wire.dataWrites() != nextEffect
                || wire.wireWrites() != 0 || nextEffect >= effects.size() || writer != effects.get(nextEffect))
            throw evidence.fail("combined-data-command");
        writer.acceptWrite(type, namespace, value);
        try {
            delegate.run();
            evidence.commandReturned();
        } catch (RuntimeException | Error failure) {
            throw evidence.fail("combined-data-command", failure);
        }
    }

    void afterWrite() {
        requireInitializationContext(client, true);
        var writer = pending;
        if (nextEffect >= effects.size() || wire.dataWrites() != nextEffect + 1 || writer != effects.get(nextEffect))
            throw evidence().fail("combined-write-completion");
        writer.afterWrite();
        nextEffect++;
    }

    void cancelPendingWrite() {
        var writer = pending;
        if (writer != null) writer.cancelPendingWrite();
        pending = null;
    }

    void prepare() throws Exception {
        require(!EventQueue.isDispatchThread() && phase == Phase.NEW);
        try {
            IsolatedDatastoreClient.onEdt(() -> {
                require(phase == Phase.NEW);
                requireClientContext(client);
                require(wire.reads() == wire.startupReads() && !wire.dataArmed() && wire.dataWrites() == 0 && wire.wireWrites() == 0
                        && wire.dataUntouched() && !new LibraryManager().addOnLibraryExists(reference.namespace())
                        && !JSMacro.isFunctionDefined("js." + function()));
                campaign = client.getCampaign();
                generation = StageOne.campaignGeneration();
                phase = Phase.PREPARING;
                return null;
            });
            verifyData(0);
            parameters = IsolatedOrdinaryWriter.prepare(archive(), reference);
            IsolatedDatastoreClient.onEdt(() -> {
                requireClientContext(client);
                require(phase == Phase.PREPARING && wire.reads() == wire.startupReads() && !wire.dataArmed() && wire.dataWrites() == 0
                        && wire.wireWrites() == 0 && !new LibraryManager().addOnLibraryExists(reference.namespace())
                        && !JSMacro.isFunctionDefined("js." + function()));
                phase = Phase.PREPARED;
                return null;
            });
        } catch (Exception | Error failure) {
            phase = Phase.FAILED;
            evidence().fail("combined-preparation", failure);
            throw failure;
        }
    }

    void initialize() throws Exception {
        require(!EventQueue.isDispatchThread() && phase == Phase.PREPARED);
        try {
            verifyData(0);
            var run = IsolatedDatastoreClient.onEdt(() -> {
                var authorization = NativeExecution.authorizeCombined(client, this, parameters);
                var initialization = NativeExecution.initialize(authorization);
                require(!NativeExecution.executionReady(authorization));
                return new IsolatedOrdinaryWriter.Run(authorization, initialization);
            });
            run.initialization().await(25, TimeUnit.SECONDS);
            verifyData(wire.expectedDataWrites());
            IsolatedDatastoreClient.onEdt(() -> {
                requireInitializationContext(client, true);
                var initialization = run.initialization();
                require(initialization.nativeFinished() && !initialization.uncertain()
                        && initialization.state() == NativeExecution.State.READY && initialization.dispatchAttempts().isEmpty()
                        && initialization.presentation().isEmpty() && NativeExecution.activeCallbackInitialization() == null
                        && MapTool.getParser().getContext() == null && !NativeExecution.executionReady(run.authorization())
                        && nextEffect == effects.size() && pending == null
                        && effects.stream().allMatch(IsolatedOrdinaryWriter::completed)
                        && wire.dataWrites() == wire.expectedDataWrites() && !wire.hasDataFailure());
                var library = run.authorization().library();
                require(new LibraryManager().getLibrary(reference.namespace()).orElse(null) == library
                        && JSMacro.isFunctionDefined("js." + function()));
                for (int index = 0; index < effects.size(); index++) {
                    var evidence = wire.dataEvidence(index);
                    evidence.scriptReturned();
                    evidence.complete();
                }
                // The native library and scoped assets stay registered. Only its completed
                // initialization permission is retired before any gameplay map refresh.
                registered = NativeExecution.retireCombined(run.authorization(), initialization, this);
                require(registered == library && NativeExecution.state(run.authorization()) == NativeExecution.State.STALE
                        && !NativeExecution.executionReady(run.authorization()));
                phase = Phase.RETAINED;
                return null;
            });
        } catch (Exception | Error failure) {
            phase = Phase.FAILED;
            evidence().fail("combined-initialization", failure);
            throw failure;
        }
    }

    /** Used only by the staged NativeExecution grant. */
    void requireInitializationContext(IsolatedFrameworkPursuitIpc expectedClient, boolean granted) {
        requireClientContext(expectedClient);
        require(phase == (granted ? Phase.GRANTED : Phase.PREPARED) && wire.reads() == wire.startupReads()
                && wire.dataArmed() && wire.wireWrites() == 0 && wire.dataWrites() <= (granted ? wire.expectedDataWrites() : 0)
                && !wire.hasDataFailure() && !NativeEvents.synchronizing());
        if (!granted) require(wire.dataUntouched());
    }

    void grant() {
        requireInitializationContext(client, false);
        phase = Phase.GRANTED;
    }

    boolean completed() {
        return nextEffect == effects.size() && effects.stream().allMatch(IsolatedOrdinaryWriter::completed)
                && wire.dataComplete() && wire.dataWrites() == wire.expectedDataWrites();
    }

    NativeAddOns.Reference reference() { return reference; }

    AddOnLibrary registered() {
        require(phase == Phase.RETAINED && registered != null);
        return registered;
    }

    /** No initialization authority remains; validate only the retained native registration. */
    void requireRetained() {
        requireClientContext(client);
        require(phase == Phase.RETAINED && !wire.dataArmed() && wire.reads() >= wire.startupReads() && completed()
                && NativeExecution.activeCallbackInitialization() == null);
        require(NativeLibraryAssets.prepared(parameters) == registered()
                && Arrays.equals(archive(), NativeLibraryAssets.verifiedArchive(parameters))
                && new LibraryManager().getLibrary(reference.namespace()).orElse(null) == registered
                && JSMacro.isFunctionDefined("js." + function()));
    }

    private void requireClientContext(IsolatedFrameworkPursuitIpc expectedClient) {
        require(EventQueue.isDispatchThread() && expectedClient == client && client.ownsCombined(this)
                && wire.combined() && wire.clean() && wire.wireDataVerified() && wire.wireAddOnsVerified()
                && client == MapTool.getClient() && client.getConnection().isAlive() && wire.isAlive()
                && client.getState() == MapToolClient.State.Connected && client.getPlayer().isGM()
                && IsolatedFixtureTransport.WRITER.equals(client.getPlayer().getName())
                && "client".equals(System.getProperty("isolated.mode")) && Boolean.getBoolean("maptool.stageOne")
                && StageOne.passiveRuntimeReady() && StageOne.campaignGeneration() == 1
                && StageOne.failure.get() == null && StageOne.stopping.getCount() != 0
                && Window.getWindows().length == 0 && "ready".equals(NativeGameData.status())
                && client.getCampaign().getId().toString().equals(VanillaFixture.CAMPAIGN_ID)
                && NativeContext.currentZone() == client.getCampaign().getZone(GUID.valueOf(VanillaFixture.MAP_ID))
                && NativeAddOns.isOnlyReference(reference) && client.getPlayerList().size() == 2
                && client.getPlayerList().stream().collect(Collectors.toMap(Player::getName, Player::getRole))
                        .equals(Map.of(IsolatedFixtureTransport.HOST, Player.Role.GM, IsolatedFixtureTransport.WRITER, Player.Role.GM)));
        if (campaign != null) require(client.getCampaign() == campaign && StageOne.campaignGeneration() == generation);
    }

    void verifyData(int writes) throws Exception {
        if (!wire.linked()) {
            verifyData(writes != 0);
            return;
        }
        var store = new DataStoreManager();
        var first = store.toDto().get(5, TimeUnit.SECONDS);
        var second = store.toDto().get(5, TimeUnit.SECONDS);
        LinkedFixture.assertData(first, writes);
        LinkedFixture.assertData(second, writes);
        wire.recordDataSnapshot(second, writes);
    }

    static void verifyData(boolean changed) throws Exception {
        var store = new DataStoreManager();
        DatastoreFixture.assertData(store.toDto().get(5, TimeUnit.SECONDS), changed);
        DatastoreFixture.assertData(store.toDto().get(5, TimeUnit.SECONDS), changed);
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("Combined initialization scope rejected");
    }
}
