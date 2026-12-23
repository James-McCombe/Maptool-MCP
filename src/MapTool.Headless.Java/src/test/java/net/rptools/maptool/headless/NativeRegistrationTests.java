// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import com.google.protobuf.ByteString;
import java.awt.EventQueue;
import java.awt.Window;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.functions.UserDefinedMacroFunctions;
import net.rptools.maptool.client.script.javascript.JSMacro;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.proto.*;
import net.rptools.maptool.model.library.*;
import net.rptools.maptool.model.library.proto.*;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.proto.*;

/** Each scenario owns a fresh isolated JVM and explicitly authorized synthetic archive. */
public final class NativeRegistrationTests {
    static final String NAMESPACE = "Fixture.Registration";
    private static final String DATA_NAMESPACE = "fixture.registration";
    private static final String FLAG = "internal:needsInit";
    private static final String TYPE = "addon:";

    public static void main(String[] args) {
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(45_000); } catch (InterruptedException ignored) { return; }
            System.err.println("UNCERTAIN fixture process exceeded shutdown deadline");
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
        var client = startFixture(scenario);
        var registrations = new AtomicInteger();
        new net.rptools.maptool.events.MapToolEventBus().getMainEventBus().register(new Object() {
            @com.google.common.eventbus.Subscribe
            public void added(AddOnsAddedEvent event) { registrations.incrementAndGet(); }
        });
        var parameters = prepare(archive());
        var initialization = new AtomicReference<NativeExecution.Initialization>();
        var resourceKey = new AtomicReference<MD5Key>();
        EventQueue.invokeAndWait(() -> {
            var identity = NativeAddOns.resolve(NAMESPACE, parameters.get("assetKey").getAsString());
            var authorization = NativeExecution.authorize(client, parameters, Set.of(identity),
                    NativeExecution.Scope.SYNTHETIC_LIFECYCLE);
            var script = authorization.library().getLibraryData().join().getStaticData("public/init.js").join();
            resourceKey.set(new MD5Key(script.asString()));
            check(AssetManager.getAsset(resourceKey.get()) == null, "JS callback resource is not globally cached");
            initialization.set(NativeExecution.initialize(authorization));
            check(new LibraryManager().addOnLibraryExists(NAMESPACE), "native namespace inserted");
            check(!initialization.get().completion().isDone(), "registration is not completion");
        });
        var result = initialization.get();
        Throwable failure = null;
        try {
            result.completion().get(25, TimeUnit.SECONDS);
        } catch (ExecutionException error) {
            failure = error.getCause();
        }
        boolean success = scenario.equals("false-flag");
        if (success && failure != null) throw new AssertionError("Initialization failed in " + result.phase(), failure);
        check(success == (failure == null), "actual completion outcome");
        check(AssetManager.getAsset(resourceKey.get()) == null, "registration did not publish JS callback resources");
        var store = new DataStoreManager().getDefaultDataStoreForRemoteUpdate();
        check(store.hasPropertyNamespace(TYPE, DATA_NAMESPACE).get(), "native lowercase namespace retained");
        check(!store.hasPropertyNamespace(TYPE, NAMESPACE).get(), "no mixed-case datastore namespace");
        check(store.hasProperty(TYPE, DATA_NAMESPACE, FLAG).get() == !scenario.equals("absent-namespace"),
                "partial native flag state");
        if (!scenario.equals("absent-namespace"))
            check(!store.getProperty(TYPE, DATA_NAMESPACE, FLAG).get().asBoolean(), "false flag retained locally");
        check(registrations.get() == (success ? 1 : 0), "registration event follows actual successful completion");
        check(client.attempts().size() == (success ? 0 : 1), "exact outbound attempt count");
        if (!success) {
            var attempt = client.attempts().getFirst();
            if (scenario.equals("absent-namespace")) {
                check(attempt.operation().equals("updateDataNamespace"), "namespace update rejected");
                var namespace = (GameDataDto) attempt.arguments().getFirst();
                check(namespace.getType().equals(TYPE) && namespace.getNamespace().equals(DATA_NAMESPACE), "native namespace payload");
            } else {
                check(attempt.operation().equals("updateData"), "flag update rejected");
                check(attempt.arguments().get(0).equals(TYPE) && attempt.arguments().get(1).equals(DATA_NAMESPACE), "native flag target");
                var property = (GameDataValueDto) attempt.arguments().get(2);
                check(property.getName().equals(FLAG) && !property.getBooleanValue(), "native false flag payload");
            }
        }
        EventQueue.invokeAndWait(() -> {
            boolean first = scenario.equals("true-flag");
            check(JSMacro.isFunctionDefined("js.fixture.firstprobe") == first, "actual first-init JS registration");
            check(JSMacro.isFunctionDefined("js.fixture.initprobe") == success, "actual init JS registration");
            check(JSMacro.isFunctionDefined("js.fixture.unused") == (first || success), "uninvoked JS registration");
            var aliases = UserDefinedMacroFunctions.getInstance();
            check(aliases.isFunctionDefined("fixture.firstalias") == first, "actual first-init MTScript alias");
            check(aliases.isFunctionDefined("fixture.initalias") == success, "actual init MTScript alias");
            if (first || success) check(aliases.getFunctionLocation(first ? "fixture.firstalias" : "fixture.initalias")
                    .equals("target@lib:" + NAMESPACE), "registered alias location");
            check(Window.getWindows().length == 0, "no windows");
            NativeLibraryAssets.close();
        });
        client.close();
        System.out.println("PASS controlled native registration " + scenario);
    }

    static NativeFixtureClient startFixture(String scenario) throws Exception {
        return startFixture(scenario, new NativeFixtureClient());
    }

    static NativeFixtureClient startFixture(String scenario, NativeFixtureClient client) throws Exception {
        var data = DataStoreDto.newBuilder().setDataStoreType("default");
        if (!scenario.equals("absent-namespace")) {
            var namespace = GameDataDto.newBuilder().setType(TYPE).setNamespace(DATA_NAMESPACE);
            if (!scenario.equals("absent-flag")) namespace.addValues(GameDataValueDto.newBuilder()
                    .setName(FLAG).setBooleanValue(scenario.equals("true-flag")));
            data.addData(namespace);
        }
        return startFixture(data.build(), client);
    }

    static NativeFixtureClient startFixture(DataStoreDto data, NativeFixtureClient client) throws Exception {
        MapTool.initializeStageOne(client);
        EventQueue.invokeAndWait(() -> {
            client.getPlayer().setRole(Player.Role.GM);
            var campaign = new Campaign();
            var zone = new Zone();
            zone.setName("Fixture map");
            zone.setGrid(new SquareGrid());
            campaign.putZone(zone);
            client.setCampaign(campaign);
            StageOne.campaignReceived();
            NativeAdapter.selection.reconcile(client);
        });
        NativeGameData.receiveHandshake(ConnectionSuccessfulMsg.newBuilder().setGameDataDto(data).build());
        EventQueue.invokeAndWait(() -> {});

        return client;
    }

    static byte[] archive() throws Exception {
        return archive(Map.of());
    }

    static byte[] archive(Map<String, String> overrides) throws Exception {
        var entries = new java.util.HashMap<>(Map.of(
                    "library.json", "{\"namespace\":\"" + NAMESPACE + "\",\"version\":\"1\",\"allowsUriAccess\":true}",
                    "events.json", "{\"events\":[{\"name\":\"onFirstInit\",\"js\":\"public/first.js\",\"mts\":\"first\"},{\"name\":\"onInit\",\"js\":\"public/init.js\",\"mts\":\"init\"}]}",
                    "library/public/first.js", "MTScript.registerMacro('fixture.firstprobe', () => 42); MTScript.registerMacro('fixture.unused', () => {throw new Error('unused');});",
                    "library/public/init.js", "MTScript.registerMacro('fixture.initprobe', () => 42); MTScript.registerMacro('fixture.unused', () => {throw new Error('unused');});",
                    "library/mtscript/public/first.mts", callback("first"),
                    "library/mtscript/public/init.mts", callback("init"),
                    "library/mtscript/public/target.mts", "[h:assert(0, 'unexpected target invocation', 0)]"));
        entries.putAll(overrides);
        return archiveEntries(entries);
    }

    static byte[] archiveEntries(Map<String, String> entries) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    static String callback(String name) {
        return "[h:assert(js.fixture." + name + "probe() == 42, 'callback order', 0)]"
                + "[h:defineFunction('fixture." + name + "alias','target@lib:" + NAMESPACE + "')]";
    }

    static JsonObject prepare(byte[] bytes) throws Exception {
        return prepare(NAMESPACE, bytes);
    }

    static JsonObject prepare(String namespace, byte[] bytes) throws Exception {
        String key = new MD5Key(bytes).toString();
        NativeAddOns.receiveHandshake(AddOnLibraryListDto.newBuilder().addLibraries(
                AddOnLibraryListDto.AddOnLibraryEntryDto.newBuilder().setMd5Hash(key)
                        .setDetails(AddOnLibraryDto.newBuilder().setNamespace(namespace).setVersion("1"))).build());
        var parameters = new JsonObject();
        parameters.addProperty("namespace", namespace);
        parameters.addProperty("assetKey", key);
        EventQueue.invokeAndWait(() -> {
            NativeLibraryAssets.request(parameters, ignored -> {});
            NativeLibraryAssets.header(AssetTransferHeaderDto.newBuilder().setId(key).setName("fixture")
                    .setSize(bytes.length).build());
            NativeLibraryAssets.chunk(AssetChunkDto.newBuilder().setId(key).setData(ByteString.copyFrom(bytes)).build());
        });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        for (;;) {
            var status = new AtomicReference<Map<?, ?>>();
            EventQueue.invokeAndWait(() -> status.set((Map<?, ?>) NativeLibraryAssets.request(parameters, ignored -> {})));
            if (status.get().get("state").equals("ready")) return parameters;
            if (!status.get().get("state").equals("verifying") || System.nanoTime() >= deadline)
                throw new AssertionError("Fixture preparation failed: " + status.get());
            Thread.sleep(10);
        }
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
