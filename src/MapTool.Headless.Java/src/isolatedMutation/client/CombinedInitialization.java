// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.awt.Window;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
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
    private final DatastoreWriteEvidence evidence;
    private final IsolatedOrdinaryWriter effects;
    private final NativeAddOns.Reference reference = IsolatedOrdinaryWriter.reference(CombinedFixture.advertisement());
    private volatile Phase phase = Phase.NEW;
    private Campaign campaign;
    private long generation;
    private JsonObject parameters;
    private volatile AddOnLibrary registered;

    CombinedInitialization(IsolatedFrameworkPursuitIpc client, IsolatedFrameworkPursuitTransport wire) {
        this.client = client;
        this.wire = wire;
        require(wire.combined());
        evidence = wire.dataEvidence();
        effects = new IsolatedOrdinaryWriter(evidence);
    }

    NativeFixtureClient.Rehearsal rehearsal() { return effects; }

    void beforeWrite(String type, String namespace, String property) {
        requireInitializationContext(client, true);
        if (wire.dataWrites() != 0) throw evidence.fail("combined-pre-write");
        effects.beforeWrite(type, namespace, property);
    }

    void sendData(String type, String namespace, GameDataValueDto value, Runnable delegate) {
        // A rejected late gameplay effect retires the writer without erasing the
        // independently confirmed startup evidence.
        if (phase == Phase.RETAINED && !wire.dataArmed()) throw wire.reject("combined-late-data-command");
        if (phase != Phase.GRANTED || !wire.clean() || !wire.dataArmed() || wire.dataWrites() != 0 || wire.wireWrites() != 0)
            throw evidence.fail("combined-data-command");
        effects.acceptWrite(type, namespace, value);
        try {
            delegate.run();
            evidence.commandReturned();
        } catch (RuntimeException | Error failure) {
            throw evidence.fail("combined-data-command", failure);
        }
    }

    void afterWrite() {
        requireInitializationContext(client, true);
        if (wire.dataWrites() != 1) throw evidence.fail("combined-write-completion");
        effects.afterWrite();
    }

    void cancelPendingWrite() { effects.cancelPendingWrite(); }

    void prepare() throws Exception {
        require(!EventQueue.isDispatchThread() && phase == Phase.NEW);
        try {
            IsolatedDatastoreClient.onEdt(() -> {
                require(phase == Phase.NEW);
                requireClientContext(client);
                require(wire.reads() == 1 && !wire.dataArmed() && wire.dataWrites() == 0 && wire.wireWrites() == 0
                        && evidence.untouched() && !new LibraryManager().addOnLibraryExists(reference.namespace())
                        && !JSMacro.isFunctionDefined("js." + CombinedFixture.FUNCTION));
                campaign = client.getCampaign();
                generation = StageOne.campaignGeneration();
                phase = Phase.PREPARING;
                return null;
            });
            verifyData(false);
            parameters = IsolatedOrdinaryWriter.prepare(CombinedFixture.archive(), reference);
            IsolatedDatastoreClient.onEdt(() -> {
                requireClientContext(client);
                require(phase == Phase.PREPARING && wire.reads() == 1 && !wire.dataArmed() && wire.dataWrites() == 0
                        && wire.wireWrites() == 0 && !new LibraryManager().addOnLibraryExists(reference.namespace())
                        && !JSMacro.isFunctionDefined("js." + CombinedFixture.FUNCTION));
                phase = Phase.PREPARED;
                return null;
            });
        } catch (Exception | Error failure) {
            phase = Phase.FAILED;
            evidence.fail("combined-preparation", failure);
            throw failure;
        }
    }

    void initialize() throws Exception {
        require(!EventQueue.isDispatchThread() && phase == Phase.PREPARED);
        try {
            verifyData(false);
            var run = IsolatedDatastoreClient.onEdt(() -> {
                var authorization = NativeExecution.authorizeCombined(client, this, parameters);
                var initialization = NativeExecution.initialize(authorization);
                require(!NativeExecution.executionReady(authorization));
                return new IsolatedOrdinaryWriter.Run(authorization, initialization);
            });
            run.initialization().await(25, TimeUnit.SECONDS);
            verifyData(true);
            IsolatedDatastoreClient.onEdt(() -> {
                requireInitializationContext(client, true);
                var initialization = run.initialization();
                require(initialization.nativeFinished() && !initialization.uncertain()
                        && initialization.state() == NativeExecution.State.READY && initialization.dispatchAttempts().isEmpty()
                        && initialization.presentation().isEmpty() && NativeExecution.activeCallbackInitialization() == null
                        && MapTool.getParser().getContext() == null && !NativeExecution.executionReady(run.authorization())
                        && effects.completed() && wire.dataWrites() == 1 && !evidence.hasFailure());
                var library = run.authorization().library();
                require(new LibraryManager().getLibrary(reference.namespace()).orElse(null) == library
                        && JSMacro.isFunctionDefined("js." + CombinedFixture.FUNCTION));
                evidence.scriptReturned();
                evidence.complete();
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
            evidence.fail("combined-initialization", failure);
            throw failure;
        }
    }

    /** Used only by the staged NativeExecution grant. */
    void requireInitializationContext(IsolatedFrameworkPursuitIpc expectedClient, boolean granted) {
        requireClientContext(expectedClient);
        require(phase == (granted ? Phase.GRANTED : Phase.PREPARED) && wire.reads() == 1
                && wire.dataArmed() && wire.wireWrites() == 0 && wire.dataWrites() <= (granted ? 1 : 0)
                && !evidence.hasFailure() && !NativeEvents.synchronizing());
        if (!granted) require(evidence.untouched());
    }

    void grant() {
        requireInitializationContext(client, false);
        phase = Phase.GRANTED;
    }

    boolean completed() { return effects.completed() && evidence.completeLocally() && wire.dataWrites() == 1; }

    NativeAddOns.Reference reference() { return reference; }

    AddOnLibrary registered() {
        require(phase == Phase.RETAINED && registered != null);
        return registered;
    }

    /** No initialization authority remains; validate only the retained native registration. */
    void requireRetained() {
        requireClientContext(client);
        require(phase == Phase.RETAINED && !wire.dataArmed() && wire.reads() >= 1 && completed()
                && NativeExecution.activeCallbackInitialization() == null);
        require(NativeLibraryAssets.prepared(parameters) == registered()
                && Arrays.equals(CombinedFixture.archive(), NativeLibraryAssets.verifiedArchive(parameters))
                && new LibraryManager().getLibrary(reference.namespace()).orElse(null) == registered
                && JSMacro.isFunctionDefined("js." + CombinedFixture.FUNCTION));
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

    static void verifyData(boolean changed) throws Exception {
        var store = new DataStoreManager();
        DatastoreFixture.assertData(store.toDto().get(5, TimeUnit.SECONDS), changed);
        DatastoreFixture.assertData(store.toDto().get(5, TimeUnit.SECONDS), changed);
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("Combined initialization scope rejected");
    }
}
