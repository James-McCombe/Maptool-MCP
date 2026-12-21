// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.addon.AddOnLibrary;

/** Execution authorization exists exclusively in the isolated synthetic session. */
final class NativeExecution {
    record Authorization(NativeFixtureClient client, Campaign campaign, long generation,
                         NativeAddOns.Reference reference, AddOnLibrary library) {}

    static final class Initialization {
        private final Authorization authorization;
        private final CompletableFuture<Void> completion = new CompletableFuture<>();
        private final int initialAttempts;
        private String phase = "prepared";

        private Initialization(Authorization authorization) {
            this.authorization = authorization;
            initialAttempts = authorization.client().attempts().size();
        }

        CompletableFuture<Void> completion() { return completion; }

        String phase() { return phase; }

        private void advance(String next) {
            requireReady(authorization);
            if (authorization.client().attempts().size() != initialAttempts)
                throw new IllegalStateException("Outbound fixture command attempted");
            phase = next;
        }
    }

    static Initialization initialize(Authorization authorization) {
        requireReady(authorization);
        var initialization = new Initialization(authorization);
        try {
            new LibraryManager().registerControlledAddOnLibrary(authorization.library(), initialization::advance)
                    .whenCompleteAsync((ignored, error) -> {
                        try {
                            if (error != null) throw new java.util.concurrent.CompletionException(error);
                            initialization.advance("complete");
                            initialization.completion.complete(null);
                        } catch (RuntimeException failure) {
                            initialization.completion.completeExceptionally(failure);
                        }
                    }, EventQueue::invokeLater);
        } catch (RuntimeException error) {
            initialization.completion.completeExceptionally(error);
        }
        return initialization;
    }

    static Authorization authorize(NativeFixtureClient client, JsonObject parameters,
                                   Set<NativeAddOns.Reference> approved) {
        requireContext(client);
        var reference = NativeAddOns.resolve(parameters.get("namespace").getAsString(),
                parameters.get("assetKey").getAsString());
        if (!approved.contains(reference)) throw new IllegalStateException("Library identity not authorized");
        return new Authorization(client, client.getCampaign(), StageOne.campaignGeneration(),
                reference, NativeLibraryAssets.prepared(parameters));
    }

    static void requireReady(Authorization authorization) {
        requireContext(authorization.client());
        if (authorization.generation() != StageOne.campaignGeneration()
                || authorization.campaign() != authorization.client().getCampaign())
            throw new IllegalStateException("Campaign authorization expired");
        var reference = authorization.reference();
        var parameters = new JsonObject();
        parameters.addProperty("namespace", reference.namespace());
        parameters.addProperty("assetKey", reference.assetKey());
        if (!reference.equals(NativeAddOns.resolve(reference.namespace(), reference.assetKey()))
                || NativeLibraryAssets.prepared(parameters) != authorization.library())
            throw new IllegalStateException("Prepared library authorization expired");
    }

    private static void requireContext(NativeFixtureClient client) {
        if (!EventQueue.isDispatchThread() || !Boolean.getBoolean("maptool.stageOne")
                || MapTool.getClient() != client || !StageOne.passiveRuntimeReady()
                || StageOne.campaignGeneration() == 0 || StageOne.failure.get() != null
                || StageOne.stopping.getCount() == 0 || NativeEvents.synchronizing()
                || !"ready".equals(NativeGameData.status()) || !client.getPlayer().isGM()
                || !NativeAdapter.selection.hasCurrentMap(client))
            throw new IllegalStateException("Native execution prerequisites unavailable");
    }
}
