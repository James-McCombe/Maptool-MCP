// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.*;
import com.google.protobuf.ByteString;
import java.awt.EventQueue;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Arrays;
import java.net.URI;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.*;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.model.gamedata.proto.*;
import net.rptools.maptool.model.library.proto.*;
import net.rptools.maptool.server.proto.*;

/** Isolated native asset-consumer and archive inspection fixtures. */
public final class NativeLibraryAssetTests {
    private static final Gson gson = new Gson();
    private static final String MACRO = "[h:setLibProperty(\"callbackMarker\",1,\"Lib:fixture.lib\")][abort(0)]";
    private static final AtomicInteger sent = new AtomicInteger();

    public static void main(String[] args) {
        int exit = 1;
        try {
            run(args.length > 0 && args[0].equals("replace-ungranted"));
            exit = 0;
        } catch (Throwable error) {
            error.printStackTrace();
        } finally {
            System.exit(exit);
        }
    }

    private static void run(boolean replaceUngranted) throws Exception {
        var client = new NativeFixtureClient();
        net.rptools.maptool.client.MapTool.initializeStageOne(client);
        var registrationEvents = new AtomicInteger();
        var listener = new Object() {
            @com.google.common.eventbus.Subscribe
            public void added(net.rptools.maptool.model.library.AddOnsAddedEvent event) {
                registrationEvents.incrementAndGet();
            }
        };
        new net.rptools.maptool.events.MapToolEventBus().getMainEventBus().register(listener);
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
        check(ready.get("prepared").getAsBoolean(), "native preparation complete");
        var nativeLibrary = new AtomicReference<net.rptools.maptool.model.library.addon.AddOnLibrary>();
        EventQueue.invokeAndWait(() -> {
            nativeLibrary.set(NativeLibraryAssets.prepared(parameters));
            check(Arrays.equals(bytes, NativeLibraryAssets.verifiedArchive(parameters)), "original archive retained");
        });
        var library = nativeLibrary.get();
        check(library.getMTScriptMacroInfo("sample").get().orElseThrow().macro().equals(MACRO), "native public macro lookup");
        try (var input = library.read(URI.create("lib://fixture.lib/image.bin").toURL()).get()) {
            check(Arrays.equals(input.readAllBytes(), BINARY), "native binary resource resolution");
        }
        check(library.readAsString(URI.create("lib://fixture.lib/message.txt").toURL()).get().equals("fixture text"), "native text resolution");
        var value = library.getLibraryData().get().getStaticData("public/sample.js").get();
        var resourceKey = new MD5Key(value.asString());
        check(net.rptools.maptool.model.AssetManager.getAsset(resourceKey) == null, "resource absent from global cache");
        check(value.asAsset().getDataAsString().contains("MTScript.registerMacro"), "scoped script asset conversion");
        var object = library.getLibraryData().get().getStaticData("public/object.json").get();
        var array = library.getLibraryData().get().getStaticData("public/array.json").get();
        check(object.asJsonObject().get("fixture").getAsBoolean(), "scoped JSON object conversion");
        check(array.asJsonArray().get(0).getAsInt() == 42, "scoped JSON array conversion");
        var authorization = new AtomicReference<NativeExecution.Authorization>();
        EventQueue.invokeAndWait(() -> {
            var approved = java.util.Set.of(NativeAddOns.resolve("fixture.lib", key));
            rejects(() -> NativeExecution.authorize(client, parameters, approved));
            client.getPlayer().setRole(net.rptools.maptool.model.player.Player.Role.GM);
            var campaign = new net.rptools.maptool.model.Campaign();
            var zone = new net.rptools.maptool.model.Zone();
            zone.setName("Fixture map");
            zone.setGrid(new net.rptools.maptool.model.SquareGrid());
            zone.setBackgroundPaint(new net.rptools.maptool.model.drawing.DrawableColorPaint(0));
            campaign.putZone(zone);
            client.setCampaign(campaign);
            StageOne.campaignReceived();
            NativeAdapter.selection.reconcile(client);
            rejects(() -> NativeExecution.authorize(client, parameters, approved));
        });
        var flag = GameDataValueDto.newBuilder().setName("internal:needsInit").setBooleanValue(true).build();
        var data = GameDataDto.newBuilder().setType("addon:").setNamespace("fixture.lib").addValues(flag).build();
        var handshake = DataStoreDto.newBuilder().setDataStoreType("default").addData(data).build();
        NativeGameData.receiveHandshake(ConnectionSuccessfulMsg.newBuilder().setGameDataDto(handshake).build());
        EventQueue.invokeAndWait(() -> {
            var approved = java.util.Set.of(NativeAddOns.resolve("fixture.lib", key));
            rejects(() -> NativeExecution.authorize(client, parameters, java.util.Set.of()));
            if (!replaceUngranted) {
                authorization.set(NativeExecution.authorize(client, parameters, approved));
                NativeExecution.requirePrerequisites(authorization.get());
            }
        });
        var initialCampaign = client.getCampaign();
        var initialMap = initialCampaign.getZones().iterator().next();
        // Exercise the actual replacement event with the same campaign, map and advertised library IDs.
        NativeEvents.enqueue(client, Message.newBuilder().setSetCampaignMsg(SetCampaignMsg.newBuilder()
                .setCampaign(initialCampaign.toDto())).build());
        EventQueue.invokeAndWait(() -> {
            check(StageOne.failure.get() == null && StageOne.campaignGeneration() == 2, "replacement received");
            check(client.getCampaign() != initialCampaign && client.getCampaign().getId().equals(initialCampaign.getId()),
                    "campaign object replaced with same ID");
            check(NativeAdapter.selection.hasCurrentMap(client)
                    && NativeAdapter.selection.currentZone() != initialMap
                    && NativeAdapter.selection.currentZone().getId().equals(initialMap.getId()), "map selection reconciled");
            check(NativeGameData.status().equals("ready") && NativeLibraryAssets.prepared(parameters) == library,
                    "data readiness and prepared library survive replacement");
            if (authorization.get() != null) {
                check(NativeExecution.state(authorization.get()) == NativeExecution.State.STALE, "prepared grant stale");
                rejects(() -> NativeExecution.requirePrerequisites(authorization.get()));
            }
            rejectsReplacement(client, parameters, key);
        });
        var store = new net.rptools.maptool.model.gamedata.DataStoreManager().getDefaultDataStoreForRemoteUpdate();
        check(store.getProperty("addon:", "fixture.lib", "internal:needsInit").get().asBoolean(), "original needsInit retained after replacement");
        NativeEvents.enqueue(client, Message.newBuilder().setUpdateDataMsg(UpdateDataMsg.newBuilder()
                .setType("addon:").setNamespace("fixture.lib").setValue(flag.toBuilder().setBooleanValue(false))).build());
        NativeEvents.enqueue(client, Message.newBuilder().setRenameZoneMsg(RenameZoneMsg.newBuilder()
                .setZoneGuid(initialMap.getId().toString()).setName("Replacement map")).build());
        EventQueue.invokeAndWait(() -> {
            check(StageOne.failure.get() == null, "passive updates remain available");
            var maps = gson.toJsonTree(NativeAdapter.execute(client, "list_maps", new JsonObject())).getAsJsonArray();
            check(maps.get(0).getAsJsonObject().get("name").getAsString().equals("Replacement map"), "map update reflected in query");
            var map = gson.toJsonTree(NativeAdapter.execute(client, "get_current_map", new JsonObject())).getAsJsonObject();
            check(map.get("mapId").getAsString().equals(initialMap.getId().toString()), "current map query available");
            rejectsReplacement(client, parameters, key);
        });
        check(!store.getProperty("addon:", "fixture.lib", "internal:needsInit").get().asBoolean(), "passive needsInit update applied");
        // A later ready handshake also cannot make this process eligible for execution again.
        NativeGameData.receiveHandshake(ConnectionSuccessfulMsg.newBuilder().setGameDataDto(handshake).build());
        EventQueue.invokeAndWait(() -> {
            check(NativeGameData.status().equals("ready"), "refreshed data ready");
            rejectsReplacement(client, parameters, key);
        });
        check(store.getProperty("addon:", "fixture.lib", "internal:needsInit").get().asBoolean(), "passive data refresh applied");
        check(!new net.rptools.maptool.model.library.LibraryManager().addOnLibraryExists("fixture.lib"), "no registration");
        check(registrationEvents.get() == 0, "no registration event");
        check(!new net.rptools.maptool.model.gamedata.DataStoreManager().getDefaultDataStoreForRemoteUpdate()
                .hasProperty("addon:", "fixture.lib", "callbackMarker").get(), "no callback marker");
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
            var script = gson.toJsonTree(NativeAdapter.execute(client, "inspect_add_on_script", parameters))
                    .getAsJsonObject().getAsJsonObject("script");
            check(script.get("source").getAsString().equals(MACRO), "exact source returned without execution");
            parameters.addProperty("path", "../secret.txt");
            rejects(() -> NativeLibraryAssets.inspect(parameters));
        });

        EventQueue.invokeAndWait(() -> {
            NativeLibraryAssets.cancel(parameters);
            rejects(() -> NativeLibraryAssets.prepared(parameters));
            rejects(() -> NativeLibraryAssets.verifiedArchive(parameters));
            rejects(value::asAsset);
            rejects(object::asJsonObject);
            rejects(array::asJsonArray);
        });
        if (replaceUngranted) {
            EventQueue.invokeAndWait(NativeLibraryAssets::close);
            NativeLibraryAssets.awaitVerificationCleanup();
            check(client.attempts().isEmpty(), "no outbound native commands after ungranted replacement");
            client.close();
            System.out.println("PASS campaign replacement before any execution grant");
            return;
        }
        // A completed native object becomes unavailable when its advertised version changes.
        byte[] replacement = archive("fixture.lib", "2");
        var replacementKey = new MD5Key(replacement).toString();
        var replacementParameters = advertise(replacementKey, "2");
        request(replacementParameters);
        EventQueue.invokeAndWait(() -> {
            NativeLibraryAssets.header(header(replacementKey, replacement.length));
            NativeLibraryAssets.chunk(chunk(replacementKey, replacement, 0, replacement.length));
        });
        check(awaitTerminal(replacementParameters).get("prepared").getAsBoolean(), "replacement prepared");
        advertise(replacementKey, "3");
        EventQueue.invokeAndWait(() -> rejects(() -> NativeLibraryAssets.prepared(replacementParameters)));
        advertise(replacementKey, "2");
        check(request(replacementParameters).get("state").getAsString().equals("expired"), "old identity remains expired");

        byte[] late = archive("fixture.lib", "4");
        String lateKey = new MD5Key(late).toString();
        var lateParameters = advertise(lateKey, "4");
        request(lateParameters);
        EventQueue.invokeAndWait(() -> {
            NativeLibraryAssets.header(header(lateKey, late.length));
            NativeLibraryAssets.chunk(chunk(lateKey, late, 0, late.length));
            NativeLibraryAssets.cancel(lateParameters);
        });
        NativeLibraryAssets.awaitVerificationCleanup();
        check(request(lateParameters).get("state").getAsString().equals("cancelled"), "late native preparation discarded");
        EventQueue.invokeAndWait(() -> rejects(() -> NativeLibraryAssets.prepared(lateParameters)));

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

        byte[] wrongVersion = archive("fixture.lib", "5");
        String wrongVersionKey = new MD5Key(wrongVersion).toString();
        var versionMismatch = advertise(wrongVersionKey, "6");
        request(versionMismatch);
        EventQueue.invokeAndWait(() -> {
            NativeLibraryAssets.header(header(wrongVersionKey, wrongVersion.length));
            NativeLibraryAssets.chunk(chunk(wrongVersionKey, wrongVersion, 0, wrongVersion.length));
        });
        check(awaitTerminal(versionMismatch).get("state").getAsString().equals("failed"), "archive version mismatch rejected");

        // A small compressed transfer must not permit unbounded native expansion.
        var expanded = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(expanded)) {
            zip.putNextEntry(new ZipEntry("library/public/huge.bin"));
            byte[] block = new byte[1024 * 1024];
            for (int i = 0; i < 65; i++) zip.write(block);
            zip.closeEntry();
        }
        byte[] oversizedArchive = expanded.toByteArray();
        String expandedKey = new MD5Key(oversizedArchive).toString();
        var expandedParameters = advertise(expandedKey);
        request(expandedParameters);
        EventQueue.invokeAndWait(() -> {
            NativeLibraryAssets.header(header(expandedKey, oversizedArchive.length));
            NativeLibraryAssets.chunk(chunk(expandedKey, oversizedArchive, 0, oversizedArchive.length));
        });
        check(awaitTerminal(expandedParameters).get("state").getAsString().equals("failed"), "expanded archive limit");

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
        EventQueue.invokeAndWait(NativeLibraryAssets::close);
        NativeLibraryAssets.awaitVerificationCleanup();
        try (var paths = Files.list(Path.of(System.getProperty("MAPTOOL_DATADIR")))) {
            check(paths.noneMatch(path -> path.getFileName().toString().startsWith("addon-")), "transfer files cleaned");
        }
        check(registrationEvents.get() == 0, "no registration events during preparation");
        check(client.attempts().isEmpty(), "no outbound native commands");
        rejects(() -> client.getServerCommand().getAsset(resourceKey));
        check(client.attempts().size() == 1 && client.attempts().getFirst().operation().equals("getAsset"),
                "fixture records and rejects native command before transmission");
        client.close();
        System.out.println("PASS verified native library preparation and resource resolution");
        System.out.println("PASS read-only native asset transfer, archive source, bounds, digest, cancellation and stale references");
    }

    private static final byte[] BINARY = {0, (byte) 255, 4, 0, (byte) 128};

    private static byte[] archive(String namespace) throws IOException {
        return archive(namespace, "1");
    }

    private static byte[] archive(String namespace, String version) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            for (var item : Map.of("library.json", "{\"namespace\":\"" + namespace + "\",\"version\":\"" + version + "\",\"allowsUriAccess\":true}",
                    "library/mtscript/public/sample.mts", MACRO,
                    "library/public/sample.js", "MTScript.registerMacro('fixture.sample', () => { throw new Error('must never run'); });",
                    "library/public/message.txt", "fixture text",
                    "library/public/object.json", "{\"fixture\":true}",
                    "library/public/array.json", "[42]",
                    "events.json", "{\"events\":[{\"name\":\"onInit\",\"mts\":\"public/sample\"}]}").entrySet()) {
                zip.putNextEntry(new ZipEntry(item.getKey()));
                zip.write(item.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            zip.putNextEntry(new ZipEntry("library/public/image.bin"));
            zip.write(BINARY);
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    private static JsonObject advertise(String key) throws Exception {
        return advertise(key, "1");
    }

    private static JsonObject advertise(String key, String version) throws Exception {
        NativeAddOns.receiveHandshake(AddOnLibraryListDto.newBuilder().addLibraries(
                AddOnLibraryListDto.AddOnLibraryEntryDto.newBuilder().setMd5Hash(key)
                        .setDetails(AddOnLibraryDto.newBuilder().setNamespace("fixture.lib").setVersion(version))).build());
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
        try { action.run(); } catch (IllegalArgumentException | IllegalStateException expected) { return; }
        throw new AssertionError("Expected rejection");
    }

    private static void rejectsReplacement(NativeFixtureClient client, JsonObject parameters, String key) {
        var approved = java.util.Set.of(NativeAddOns.resolve("fixture.lib", key));
        try {
            NativeExecution.authorize(client, parameters, approved);
        } catch (IllegalStateException expected) {
            check(expected.getMessage().equals("Fresh JVM required after campaign replacement"), "campaign replacement rejection reason");
            return;
        }
        throw new AssertionError("Fresh authorization accepted after campaign replacement");
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
