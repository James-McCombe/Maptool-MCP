// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import javax.swing.Timer;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.model.Asset;
import net.rptools.maptool.model.library.addon.AddOnLibrary;
import net.rptools.maptool.model.library.addon.AddOnLibraryImporter;
import net.rptools.maptool.server.proto.*;
import net.rptools.maptool.transfer.AssetConsumer;
import net.rptools.maptool.transfer.AssetHeader;

/** One bounded native add-on transfer at a time, with static verification off the EDT. */
final class NativeLibraryAssets {
    private static final long MAX_ASSET_BYTES = 64L * 1024 * 1024;
    // Bound all retained identities and prepared archive/resource storage per session.
    private static final int MAX_TRANSFERS = 128;
    private static final int MAX_PREPARED = 4;
    private static boolean verifying;
    private static Thread verificationWorker;
    private static boolean closed;
    private static final int TIMEOUT_MS = 120_000;
    private static final Map<String, Transfer> transfers = new HashMap<>();
    private static Transfer active;

    private static final class Transfer {
        final NativeAddOns.Reference reference;
        final boolean connectedFixture;
        final Timer timer;
        AssetConsumer consumer;
        Path directory;
        long size;
        long received;
        String state = "requested";
        String reason = "";
        NativeLibraryArchive archive;
        AddOnLibrary library;
        Map<MD5Key, Asset> assets;

        Transfer(NativeAddOns.Reference reference) {
            this.reference = reference;
            connectedFixture = net.rptools.maptool.client.MapTool.getClient() instanceof NativeConnectedFixtureClient;
            timer = new Timer(TIMEOUT_MS, ignored -> fail(this, "timeout"));
            timer.setRepeats(false);
        }

        Map<String, Object> status() {
            return Map.of("namespace", reference.namespace(), "version", reference.version(),
                    "assetKey", reference.assetKey(), "state", state, "receivedBytes", received,
                    "size", size, "reason", reason, "registration", "not initialized",
                    "prepared", library != null);
        }
    }

    static Object request(JsonObject parameters, Consumer<MD5Key> send) {
        var reference = resolve(parameters);
        var key = reference.assetKey().toLowerCase(Locale.ROOT);
        var transfer = transfers.get(key);
        if (closed) throw new IllegalStateException("Library session closed");
        if (transfer == null) {
            if (transfers.size() >= MAX_TRANSFERS || transfers.values().stream()
                    .filter(t -> t.library != null).count() >= MAX_PREPARED)
                throw new IllegalStateException("Library session storage limit reached");
            if (verifying) throw new IllegalStateException("Previous verification is finishing");
            if (active != null) throw new IllegalStateException("Another add-on asset is pending");
            transfer = new Transfer(reference);
            transfers.put(key, transfer);
            active = transfer;
            transfer.timer.start();
            try {
                send.accept(new MD5Key(key));
            } catch (RuntimeException error) {
                fail(transfer, "request failed");
            }
        }
        validateReference(transfer, reference);
        var result = new LinkedHashMap<>(transfer.status());
        if (transfer.archive != null) result.put("manifest", transfer.archive.manifest());
        return result;
    }

    static Object inspect(JsonObject parameters) {
        var reference = resolve(parameters);
        var transfer = transfers.get(reference.assetKey().toLowerCase(Locale.ROOT));
        if (transfer == null || transfer.archive == null)
            throw new IllegalStateException("Verified archive unavailable");
        validateReference(transfer, reference);
        return Map.of("namespace", reference.namespace(), "version", reference.version(),
                "assetKey", reference.assetKey(), "registration", "not initialized",
                "script", transfer.archive.inspect(string(parameters, "path")));
    }

    static Object cancel(JsonObject parameters) {
        var reference = resolve(parameters);
        var transfer = transfers.get(reference.assetKey().toLowerCase(Locale.ROOT));
        if (transfer == null) throw new IllegalArgumentException("Unknown transfer");
        validateReference(transfer, reference);
        if (active == transfer) fail(transfer, "cancelled");
        else if (transfer.library != null) invalidate(transfer, "cancelled");
        return transfer.status();
    }

    private static NativeAddOns.Reference resolve(JsonObject parameters) {
        var reference = NativeAddOns.resolve(string(parameters, "namespace"), string(parameters, "assetKey"));
        if (!reference.assetKey().matches("(?i)[0-9a-f]{32}"))
            throw new IllegalArgumentException("Invalid asset key");
        return reference;
    }

    private static String string(JsonObject parameters, String name) {
        var value = parameters.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("Invalid parameter");
        return value.getAsString();
    }

    private static void validateReference(Transfer transfer, NativeAddOns.Reference reference) {
        if (!transfer.reference.namespace().equals(reference.namespace())
                || !transfer.reference.version().equals(reference.version()))
            throw new IllegalArgumentException("Changed add-on identity");
    }

    static AddOnLibrary prepared(JsonObject parameters) {
        var reference = resolve(parameters);
        var transfer = transfers.get(reference.assetKey().toLowerCase(Locale.ROOT));
        if (closed || transfer == null || transfer.library == null)
            throw new IllegalArgumentException("Prepared library unavailable");
        validateReference(transfer, reference);
        return transfer.library;
    }

    static byte[] verifiedArchive(JsonObject parameters) {
        var library = prepared(parameters);
        return transfers.get(library.getAssetKey().toString().toLowerCase(Locale.ROOT))
                .assets.get(library.getAssetKey()).getData().clone();
    }

    private static Transfer find(String id) {
        var transfer = transfers.get(id.toLowerCase(Locale.ROOT));
        // Unknown assets retain the existing conservative unsupported-event behavior.
        if (closed) return null;
        if (transfer == null) throw new IllegalArgumentException("Unexpected asset message");
        return transfer == active ? transfer : null; // Late data for a terminal transfer is discarded.
    }

    static void header(AssetTransferHeaderDto header) {
        var transfer = find(header.getId());
        if (transfer == null) return;
        if (!transfer.state.equals("requested") || header.getSize() <= 0 || header.getSize() > MAX_ASSET_BYTES) {
            fail(transfer, "invalid asset header");
            return;
        }
        try {
            transfer.directory = Files.createTempDirectory(Path.of(System.getProperty("MAPTOOL_DATADIR")), "addon-");
            transfer.consumer = new AssetConsumer(transfer.directory.toFile(), AssetHeader.fromDto(header));
            // Fallback for process shutdown while a verification still owns the file.
            transfer.directory.toFile().deleteOnExit();
            transfer.consumer.getFilename().deleteOnExit();
            transfer.size = header.getSize();
            transfer.state = "receiving";
            changed(transfer);
        } catch (IOException | RuntimeException error) {
            fail(transfer, "asset storage unavailable");
        }
    }

    static void chunk(AssetChunkDto chunk) {
        var transfer = find(chunk.getId());
        if (transfer == null) return;
        int length = chunk.getData().size();
        if (!transfer.state.equals("receiving") || length <= 0 || length > transfer.size - transfer.received) {
            fail(transfer, "invalid asset chunk");
            return;
        }
        try {
            transfer.consumer.update(chunk);
            transfer.received += length;
            if (transfer.consumer.isComplete()) verify(transfer, transfer.consumer.getFilename().toPath());
        } catch (IOException | RuntimeException error) {
            fail(transfer, "asset storage unavailable");
        }
    }

    static void unavailable(AssetDto asset) {
        var transfer = find(asset.getMd5Key());
        if (transfer != null) fail(transfer, "server asset unavailable");
    }

    private static void verify(Transfer transfer, Path file) {
        transfer.state = "verifying";
        verifying = true;
        changed(transfer);
        verificationWorker = Thread.ofVirtual().start(() -> {
            NativeLibraryArchive archive = null;
            AddOnLibrary library = null;
            var assets = new java.util.concurrent.ConcurrentHashMap<MD5Key, Asset>();
            try {
                if (Files.size(file) == transfer.size) {
                    if (transfer.connectedFixture) {
                        byte[] expected = NativeProbeLibrary.archive();
                        // Check the assembled file itself before any native importer runs.
                        if (transfer.size != expected.length || !Arrays.equals(expected, Files.readAllBytes(file)))
                            throw new IOException("Unexpected connected fixture archive bytes");
                    }
                    archive = NativeLibraryArchive.read(file, transfer.reference);
                    library = new AddOnLibraryImporter(assets).importFromFile(file.toFile());
                    if (!library.getAssetKey().toString().equalsIgnoreCase(transfer.reference.assetKey())
                            || !library.getNamespace().join().equals(transfer.reference.namespace())
                            || !library.getVersion().join().equals(transfer.reference.version()))
                        library = null;
                }
            } catch (IOException | RuntimeException ignored) {
                // Return a bounded error without leaking paths or source text.
            } finally {
                cleanup(transfer);
            }
            var verified = archive;
            var imported = library;
            EventQueue.invokeLater(() -> {
                verifying = false;
                if (active != transfer || closed) {
                    assets.clear();
                    return;
                }
                if (verified == null || imported == null) {
                    assets.clear();
                    fail(transfer, "asset or archive verification failed");
                    return;
                }
                transfer.archive = verified;
                transfer.library = imported;
                transfer.assets = assets;
                transfer.state = "ready";
                finish(transfer);
            });
        });
    }

    private static void fail(Transfer transfer, String reason) {
        if (active != transfer) return;
        if (!transfer.state.equals("verifying")) cleanup(transfer);
        transfer.reason = reason;
        transfer.state = reason.equals("cancelled") ? "cancelled" : "failed";
        finish(transfer);
    }

    private static void finish(Transfer transfer) {
        transfer.timer.stop();
        active = null;
        changed(transfer);
    }

    private static void cleanup(Transfer transfer) {
        try {
            if (transfer.consumer != null) Files.deleteIfExists(transfer.consumer.getFilename().toPath());
            if (transfer.directory != null) Files.deleteIfExists(transfer.directory);
        } catch (IOException ignored) {
            // Isolated session files are never reused as verified content.
        }
    }

    private static void invalidate(Transfer transfer, String state) {
        transfer.archive = null;
        transfer.library = null;
        if (transfer.assets != null) transfer.assets.clear();
        transfer.assets = null;
        transfer.state = state;
        transfer.reason = state.equals("expired") ? "advertised identity changed or session closed" : state;
        NativeExecution.invalidateStale();
        changed(transfer);
    }

    static void close() {
        closed = true;
        if (active != null) fail(active, "cancelled");
        for (var transfer : transfers.values()) {
            if (transfer.library != null) invalidate(transfer, "expired");
        }
        transfers.clear();
    }

    // Call outside the EDT after close or cancellation so the worker can finish cleanup.
    static void awaitVerificationCleanup() throws InterruptedException {
        var worker = verificationWorker;
        if (worker != null && !worker.join(java.time.Duration.ofSeconds(5)))
            throw new IllegalStateException("Library verification cleanup timed out");
    }

    static void referencesChanged() {
        for (var transfer : transfers.values()) {
            try {
                validateReference(transfer, NativeAddOns.resolve(transfer.reference.namespace(), transfer.reference.assetKey()));
            } catch (IllegalArgumentException error) {
                if (active == transfer) fail(transfer, "advertised identity changed");
                if (transfer.archive != null) {
                    invalidate(transfer, "expired");
                }
            }
        }
    }

    private static void changed(Transfer transfer) {
        NativeAdapter.event("add_on_archive_changed", transfer.status());
    }
}
