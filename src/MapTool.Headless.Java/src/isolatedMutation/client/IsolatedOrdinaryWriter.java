// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import com.google.protobuf.ByteString;
import java.awt.EventQueue;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.proto.AddOnLibraryListDto;
import net.rptools.maptool.server.proto.AssetChunkDto;
import net.rptools.maptool.server.proto.AssetTransferHeaderDto;

/** One invented onInit effect. The native command and transport are guarded separately. */
final class IsolatedOrdinaryWriter implements NativeFixtureClient.Rehearsal {
    private final DatastoreWriteEvidence evidence;
    private boolean pending, accepted;
    private volatile boolean completed;

    IsolatedOrdinaryWriter(DatastoreWriteEvidence evidence) {
        this.evidence = evidence;
    }

    record Run(NativeExecution.Authorization authorization, NativeExecution.Initialization initialization) {}

    static NativeAddOns.Reference reference() {
        return reference(OrdinaryFixture.advertisement());
    }

    static NativeAddOns.Reference reference(AddOnLibraryListDto advertisement) {
        require(advertisement.getLibrariesCount() == 1);
        var entry = advertisement.getLibraries(0);
        return new NativeAddOns.Reference(entry.getDetails().getNamespace(), entry.getDetails().getVersion(), entry.getMd5Hash());
    }

    static JsonObject parameters() {
        return parameters(reference());
    }

    static JsonObject parameters(NativeAddOns.Reference reference) {
        var parameters = new JsonObject();
        parameters.addProperty("namespace", reference.namespace());
        parameters.addProperty("assetKey", reference.assetKey());
        return parameters;
    }

    /** Feed only the fixed, already advertised fixture bytes through native preparation. */
    static JsonObject prepare() throws Exception {
        return prepare(OrdinaryFixture.archive(), reference());
    }

    static JsonObject prepare(byte[] bytes, NativeAddOns.Reference reference) throws Exception {
        String key = new MD5Key(bytes).toString();
        require(reference.namespace().equals(DatastoreFixture.NAMESPACE) && reference.version().equals("1")
                && key.equals(reference.assetKey()));
        var parameters = parameters(reference);
        IsolatedDatastoreClient.onEdt(() -> {
            require(NativeAddOns.isOnlyReference(reference));
            NativeLibraryAssets.request(parameters, ignored -> {});
            NativeLibraryAssets.header(AssetTransferHeaderDto.newBuilder().setId(key).setName("fixture")
                    .setSize(bytes.length).build());
            NativeLibraryAssets.chunk(AssetChunkDto.newBuilder().setId(key).setData(ByteString.copyFrom(bytes)).build());
            return null;
        });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        for (;;) {
            boolean prepared = IsolatedDatastoreClient.onEdt(() -> {
                require(NativeAddOns.isOnlyReference(reference));
                var status = (Map<?, ?>) NativeLibraryAssets.request(parameters, ignored -> {});
                if ("ready".equals(status.get("state"))) {
                    require(Arrays.equals(bytes, NativeLibraryAssets.verifiedArchive(parameters)));
                    return true;
                }
                require("verifying".equals(status.get("state")));
                return false;
            });
            if (prepared) return parameters;
            require(System.nanoTime() < deadline);
            Thread.sleep(10);
        }
    }

    static Run begin(IsolatedDatastoreClient.DatastoreClient client, JsonObject parameters) {
        return begin(client, parameters, ready -> {});
    }

    static Run begin(IsolatedDatastoreClient.DatastoreClient client, JsonObject parameters,
                     java.util.function.Consumer<Boolean> observeReadiness) {
        var authorization = NativeExecution.authorizeOrdinaryDatastore(client, parameters);
        var initialization = NativeExecution.initialize(authorization);
        boolean ready = NativeExecution.executionReady(authorization);
        observeReadiness.accept(ready);
        require(!ready);
        return new Run(authorization, initialization);
    }

    static void verifyCompleted(IsolatedDatastoreClient.DatastoreClient client, Run run, DatastoreWriteEvidence evidence) {
        var initialization = run.initialization();
        require(initialization.nativeFinished() && !initialization.uncertain()
                && initialization.state() == NativeExecution.State.READY
                && initialization.presentation().isEmpty() && initialization.dispatchAttempts().isEmpty()
                && NativeExecution.activeCallbackInitialization() == null && MapTool.getParser().getContext() == null
                && !NativeExecution.executionReady(run.authorization()) && client.ordinaryWriteCompleted());
        require(new LibraryManager().getLibrary(DatastoreFixture.NAMESPACE).orElse(null) == run.authorization().library());
        evidence.scriptReturned();
    }

    @Override public synchronized void beforeWrite(String type, String namespace, String property) {
        if (!EventQueue.isDispatchThread() || NativeExecution.activeCallbackInitialization() == null || pending || completed
                || !DatastoreFixture.TYPE.equals(type) || !DatastoreFixture.NAMESPACE.equals(namespace)
                || !DatastoreFixture.PROPERTY.equals(property)) throw evidence.fail("ordinary-pre-write");
        evidence.arm();
        pending = true;
    }

    @Override public synchronized void acceptWrite(String type, String namespace, GameDataValueDto value) {
        if (!pending || accepted || completed) throw evidence.fail("ordinary-notification-order");
        evidence.acceptNotification(type, namespace, value);
        accepted = true;
    }

    @Override public synchronized void afterWrite() {
        var command = evidence.commandCompletion();
        if (!EventQueue.isDispatchThread() || NativeExecution.activeCallbackInitialization() == null
                || !pending || !accepted || completed || !command.isDone() || command.isCompletedExceptionally())
            throw evidence.fail("ordinary-write-completion");
        completed = true;
    }

    synchronized void cancelPendingWrite() {
        pending = false;
        accepted = false;
    }

    boolean completed() { return completed; }

    @Override public void withholdFunction(String name, List<Object> args, boolean deferred, Collection<String> targets) {
        throw evidence.fail("ordinary-unapproved-dispatch");
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("Synthetic ordinary fixture rejected");
    }
}
