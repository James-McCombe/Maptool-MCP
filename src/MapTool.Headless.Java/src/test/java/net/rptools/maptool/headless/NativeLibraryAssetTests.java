// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.*;
import com.google.protobuf.ByteString;
import java.awt.EventQueue;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.*;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.model.library.proto.*;
import net.rptools.maptool.server.proto.*;

/** Isolated native asset-consumer and archive inspection fixtures. */
public final class NativeLibraryAssetTests {
    private static final Gson gson = new Gson();
    private static final AtomicInteger sent = new AtomicInteger();

    public static void main(String[] args) throws Exception {
        byte[] bytes = archive("fixture.lib");
        String key = new MD5Key(bytes).toString();
        var parameters = advertise(key);
        check(request(parameters).get("state").getAsString().equals("requested"), "request accepted");
        request(parameters);
        check(sent.get() == 1, "duplicate request coalesced");
        EventQueue.invokeAndWait(() -> {
            NativeLibraryAssets.header(header(key, bytes.length));
            int half = bytes.length / 2;
            NativeLibraryAssets.chunk(chunk(key, bytes, 0, half));
        });
        check(request(parameters).get("state").getAsString().equals("receiving"), "partial transfer");
        EventQueue.invokeAndWait(() -> NativeLibraryAssets.chunk(chunk(key, bytes, bytes.length / 2,
                bytes.length - bytes.length / 2)));
        var ready = awaitTerminal(parameters);
        check(ready.get("state").getAsString().equals("ready"), "verified transfer");
        var manifest = ready.getAsJsonObject("manifest");
        check(manifest.getAsJsonArray("scripts").size() == 2, "manifest contains scripts only");
        check(manifest.getAsJsonArray("scripts").asList().stream().anyMatch(s ->
                s.getAsJsonObject().get("qualifiedMacroName").getAsString().equals("sample@lib:fixture.lib")),
                "public MTScript qualified location");
        check(manifest.getAsJsonArray("scripts").asList().stream().anyMatch(s ->
                s.getAsJsonObject().getAsJsonArray("literalRegistrationCandidates").asList().stream()
                        .anyMatch(name -> name.getAsString().equals("js.fixture.sample"))), "literal JS declaration candidate");
        parameters.addProperty("path", "library/mtscript/public/sample.mts");
        EventQueue.invokeAndWait(() -> {
            var script = gson.toJsonTree(NativeLibraryAssets.inspect(parameters)).getAsJsonObject().getAsJsonObject("script");
            check(script.get("source").getAsString().equals("[abort(0)]"), "exact source returned without execution");
            parameters.addProperty("path", "../secret.txt");
            rejects(() -> NativeLibraryAssets.inspect(parameters));
        });

        var badDigest = advertise("00000000000000000000000000000001");
        request(badDigest);
        EventQueue.invokeAndWait(() -> {
            String id = badDigest.get("assetKey").getAsString();
            NativeLibraryAssets.header(header(id, bytes.length));
            NativeLibraryAssets.chunk(chunk(id, bytes, 0, bytes.length));
        });
        check(awaitTerminal(badDigest).get("state").getAsString().equals("failed"), "digest mismatch rejected");

        byte[] wrongNamespace = archive("wrong.lib");
        String wrongKey = new MD5Key(wrongNamespace).toString();
        var wrongIdentity = advertise(wrongKey);
        request(wrongIdentity);
        EventQueue.invokeAndWait(() -> {
            NativeLibraryAssets.header(header(wrongKey, wrongNamespace.length));
            NativeLibraryAssets.chunk(chunk(wrongKey, wrongNamespace, 0, wrongNamespace.length));
        });
        check(awaitTerminal(wrongIdentity).get("state").getAsString().equals("failed"), "archive namespace mismatch rejected");

        var cancelled = advertise("00000000000000000000000000000002");
        request(cancelled);
        EventQueue.invokeAndWait(() -> {
            String id = cancelled.get("assetKey").getAsString();
            NativeLibraryAssets.header(header(id, bytes.length));
            NativeLibraryAssets.chunk(chunk(id, bytes, 0, 1));
            NativeLibraryAssets.cancel(cancelled);
            NativeLibraryAssets.chunk(chunk(id, bytes, 1, bytes.length - 1));
        });
        int before = sent.get();
        check(request(cancelled).get("state").getAsString().equals("cancelled") && sent.get() == before,
                "late data discarded and cancelled key not retried");

        var oversized = advertise("00000000000000000000000000000003");
        request(oversized);
        EventQueue.invokeAndWait(() -> NativeLibraryAssets.header(header(oversized.get("assetKey").getAsString(), Long.MAX_VALUE)));
        check(request(oversized).get("state").getAsString().equals("failed"), "oversized header rejected");

        var unavailable = advertise("00000000000000000000000000000004");
        request(unavailable);
        EventQueue.invokeAndWait(() -> NativeLibraryAssets.unavailable(AssetDto.newBuilder()
                .setMd5Key(unavailable.get("assetKey").getAsString()).build()));
        check(request(unavailable).get("state").getAsString().equals("failed"), "server missing-asset response");

        var wrongLength = advertise("00000000000000000000000000000005");
        request(wrongLength);
        EventQueue.invokeAndWait(() -> {
            String id = wrongLength.get("assetKey").getAsString();
            NativeLibraryAssets.header(header(id, 1));
            NativeLibraryAssets.chunk(chunk(id, bytes, 0, 2));
            rejects(() -> NativeLibraryAssets.request(parameters, k -> sent.incrementAndGet()));
        });
        check(request(wrongLength).get("state").getAsString().equals("failed"), "oversized chunk rejected");
        System.out.println("PASS read-only native asset transfer, archive source, bounds, digest, cancellation and stale references");
    }

    private static byte[] archive(String namespace) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            for (var item : Map.of("library.json", "{\"namespace\":\"" + namespace + "\",\"version\":\"1\"}",
                    "library/mtscript/public/sample.mts", "[abort(0)]",
                    "library/public/sample.js", "MTScript.registerMacro('fixture.sample', () => { throw new Error('must never run'); });",
                    "library/public/image.bin", "not a script").entrySet()) {
                zip.putNextEntry(new ZipEntry(item.getKey()));
                zip.write(item.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static JsonObject advertise(String key) throws Exception {
        NativeAddOns.receiveHandshake(AddOnLibraryListDto.newBuilder().addLibraries(
                AddOnLibraryListDto.AddOnLibraryEntryDto.newBuilder().setMd5Hash(key)
                        .setDetails(AddOnLibraryDto.newBuilder().setNamespace("fixture.lib").setVersion("1"))).build());
        EventQueue.invokeAndWait(() -> {});
        var parameters = new JsonObject();
        parameters.addProperty("namespace", "fixture.lib");
        parameters.addProperty("assetKey", key);
        return parameters;
    }

    private static JsonObject request(JsonObject parameters) throws Exception {
        var result = new AtomicReference<JsonObject>();
        EventQueue.invokeAndWait(() -> result.set(gson.toJsonTree(NativeLibraryAssets.request(parameters,
                key -> sent.incrementAndGet())).getAsJsonObject()));
        return result.get();
    }

    private static JsonObject awaitTerminal(JsonObject parameters) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < deadline) {
            var result = request(parameters);
            if (!result.get("state").getAsString().equals("verifying")) return result;
            Thread.sleep(10);
        }
        throw new AssertionError("verification timeout");
    }

    private static AssetTransferHeaderDto header(String key, long size) {
        return AssetTransferHeaderDto.newBuilder().setId(key).setName("fixture").setSize(size).build();
    }

    private static AssetChunkDto chunk(String key, byte[] bytes, int offset, int length) {
        return AssetChunkDto.newBuilder().setId(key).setData(ByteString.copyFrom(bytes, offset, length)).build();
    }

    private static void rejects(Runnable action) {
        try { action.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("Expected rejection");
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
