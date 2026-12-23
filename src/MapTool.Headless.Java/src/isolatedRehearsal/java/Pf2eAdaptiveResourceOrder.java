// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipInputStream;
import net.rptools.maptool.client.functions.MacroJavaScriptBridge;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.MTScriptDataConversion;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;

/** Offline candidate selection from the private native target and the pinned embedded resources. */
final class Pf2eAdaptiveResourceOrder {
    private static final int MAX_RESOURCE_BYTES = 2 * 1024 * 1024;
    private static final int MAX_AGGREGATE_CHARS = 4 * 1024 * 1024;
    private static final int MAX_DEPTH = 32;
    private static final Gson GSON = new Gson();
    private static final String IMAGE = "image_dict";
    private static final String GLOSSARY = "pz2e_glossary";
    private static final String THEMES = "pz2e_themes";

    private record Resources(List<String> png, List<JsonObject> languages, List<JsonObject> themes) {}

    private Pf2eAdaptiveResourceOrder() {}

    static PursuitResourceOrder.Order derive(byte[] archive, DataStoreDto saved, DataStoreDto target) throws Exception {
        IsolatedNetworkGuard.requireMode("offline");
        require("pf2e-pursuit".equals(System.getProperty("isolated.fixture.profile"))
                && NativeConnectedFixtureClient.PF2E_ARCHIVE_SHA256.equals(NativeConnectedFixtureClient.sha256(archive)));
        Pf2eFrameTransfer.verifyTransition(saved, target);
        var resources = resources(archive);
        var savedImage = property(saved, IMAGE);
        var image = property(target, IMAGE);
        require(imageOrder(savedImage, resources.png()).equals(PursuitResourceOrder.fixedPngOrder()));
        var png = imageOrder(image, resources.png());
        var glossary = property(target, GLOSSARY);
        var themes = property(target, THEMES);
        require(sameObject(property(saved, GLOSSARY), glossary) && sameObject(property(saved, THEMES), themes));

        // Only JSON from the verified resource archive enters a small, separate Graal context.
        // The pinned bridge handles JS property enumeration (including integer-like keys) and
        // native HashMap conversion. No campaign scripts or target JSON are evaluated here.
        try (Context context = Context.newBuilder("js").allowAllAccess(false).build()) {
            Value parse = context.eval("js", "JSON.parse");
            var languageOrder = candidate(resources.languages(), glossary, parse, false);
            var themeOrder = candidate(resources.themes(), themes, parse, true);
            return new PursuitResourceOrder.Order(png, languageOrder, themeOrder);
        }
    }

    private static Resources resources(byte[] archive) throws IOException {
        var paths = new ArrayList<String>();
        var json = new HashMap<String, JsonObject>();
        var names = new HashSet<String>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(archive), StandardCharsets.UTF_8)) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                require(names.add(entry.getName()));
                if (!entry.isDirectory()) {
                    String path = entry.getName().startsWith("library/") ? entry.getName().substring("library/".length())
                            : "metadata/" + entry.getName();
                    paths.add(path);
                    if (language(path) || theme(path)) {
                        byte[] content = zip.readNBytes(MAX_RESOURCE_BYTES + 1);
                        require(content.length > 0 && content.length <= MAX_RESOURCE_BYTES);
                        String source = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
                        require(json.putIfAbsent(path, strictObject(source)) == null);
                    }
                }
                zip.closeEntry();
            }
        }
        PursuitResourceOrder.verifyMembership(paths, 361, PursuitResourceOrder.ALL_PATHS_SHA256);
        var png = paths.stream().filter(path -> path.endsWith(".png")).sorted().toList();
        var languages = paths.stream().filter(Pf2eAdaptiveResourceOrder::language).sorted().toList();
        var themes = paths.stream().filter(Pf2eAdaptiveResourceOrder::theme).sorted().toList();
        PursuitResourceOrder.verifyMembership(png, 83, PursuitResourceOrder.PNG_PATHS_SHA256);
        PursuitResourceOrder.verifyMembership(languages, 4, PursuitResourceOrder.LANGUAGE_PATHS_SHA256);
        PursuitResourceOrder.verifyMembership(themes, 4, PursuitResourceOrder.THEME_PATHS_SHA256);
        require(json.size() == 8 && json.keySet().containsAll(languages) && json.keySet().containsAll(themes));
        return new Resources(png, languages.stream().map(json::get).toList(), themes.stream().map(json::get).toList());
    }

    private static boolean language(String path) {
        return path.contains("/lang_data/") && !path.contains("sf2e-overrides");
    }

    private static boolean theme(String path) {
        return path.contains("/themes/");
    }

    private static GameDataValueDto property(DataStoreDto data, String name) {
        var matches = data.getData(0).getValuesList().stream().filter(value -> name.equals(value.getName())).toList();
        require(matches.size() == 1 && matches.getFirst().getValueCase() == GameDataValueDto.ValueCase.JSON_VALUE);
        return matches.getFirst();
    }

    private static boolean sameObject(GameDataValueDto saved, GameDataValueDto target) throws IOException {
        return saved.toBuilder().clearJsonValue().build().equals(target.toBuilder().clearJsonValue().build())
                && strictObject(saved.getJsonValue()).equals(strictObject(target.getJsonValue()));
    }

    static List<Integer> imageOrder(GameDataValueDto target, List<String> sorted) throws Exception {
        require(IMAGE.equals(target.getName()) && target.getValueCase() == GameDataValueDto.ValueCase.JSON_VALUE);
        var expected = new HashMap<String, Integer>();
        for (int i = 0; i < sorted.size(); i++) {
            String path = sorted.get(i);
            require(path.startsWith("public/") && path.endsWith(".png"));
            String filename = path.substring(path.lastIndexOf('/') + 1);
            String key = filename.substring(0, filename.indexOf('.'));
            require(!key.isEmpty() && expected.putIfAbsent(key, i) == null);
        }
        var object = strictObject(target.getJsonValue());
        require(object.keySet().equals(expected.keySet()));
        var order = new ArrayList<Integer>();
        for (var entry : object.entrySet()) {
            int index = expected.get(entry.getKey());
            require(entry.getValue().isJsonPrimitive() && entry.getValue().getAsJsonPrimitive().isString()
                    && entry.getValue().getAsString().equals("lib://ca.pz2e/" + sorted.get(index).substring("public/".length())));
            order.add(index);
        }
        require(target.equals(nativeValue(IMAGE, object)));
        return List.copyOf(order);
    }

    static List<Integer> candidate(List<JsonObject> resources, GameDataValueDto target, Value parse,
                                    boolean themes) throws Exception {
        require(resources.size() == 4);
        var targetObject = strictObject(target.getJsonValue());
        // Lexically enumerate the 24 candidate orders. Multiple matches are possible and the
        // first exact candidate is reproducible; it need not be the original host traversal.
        for (var order : permutations()) {
            var aggregate = aggregate(resources, order, themes);
            require(aggregate.equals(targetObject));
            Object converted = MacroJavaScriptBridge.getInstance().JavaScriptToMTScriptType(parse.execute(GSON.toJson(aggregate)));
            require(converted instanceof String);
            if (target.equals(nativeValue(target.getName(), converted))) return order;
        }
        throw new IllegalStateException("No exact pursuit resource order candidate");
    }

    private static GameDataValueDto nativeValue(String name, Object converted) throws Exception {
        // These native conversion functions encode a detached value. They do not write it or
        // notify any model listener; only the later guarded initializer may change its fixture.
        var value = new MTScriptDataConversion().parseMTScriptString(name, converted);
        return new DataStoreManager().getDefaultDataStoreForRemoteUpdate().toDto(value).get(5, TimeUnit.SECONDS);
    }

    static List<List<Integer>> permutations() {
        var orders = new ArrayList<List<Integer>>();
        for (int first = 0; first < 4; first++) {
            for (int second = 0; second < 4; second++) {
                if (second == first) continue;
                for (int third = 0; third < 4; third++) {
                    if (third == first || third == second) continue;
                    orders.add(List.of(first, second, third, 6 - first - second - third));
                }
            }
        }
        return orders;
    }

    static JsonObject aggregate(List<JsonObject> resources, List<Integer> order, boolean themes) {
        var result = new JsonObject();
        for (int index : order) {
            var source = resources.get(index);
            if (themes) {
                var name = source.get("themeName");
                require(name != null && name.isJsonPrimitive() && name.getAsJsonPrimitive().isString()
                        && !name.getAsString().isEmpty() && !result.has(name.getAsString()));
                result.add(name.getAsString(), source.deepCopy());
            } else {
                merge(result, source);
            }
        }
        return result;
    }

    private static void merge(JsonObject target, JsonObject source) {
        for (var entry : source.entrySet()) {
            var current = target.get(entry.getKey());
            var incoming = entry.getValue();
            if (current == null) target.add(entry.getKey(), incoming.deepCopy());
            else if (current.isJsonObject() && incoming.isJsonObject()) {
                merge(current.getAsJsonObject(), incoming.getAsJsonObject());
            } else if (current.isJsonObject()) {
                // The pinned glossary has a reviewed object/nonempty-string overlap. Native
                // merge replaces an object with the incoming string, preserving its key slot.
                require(incoming.isJsonPrimitive() && incoming.getAsJsonPrimitive().isString() && !incoming.getAsString().isEmpty());
                target.add(entry.getKey(), incoming.deepCopy());
            } else if (incoming.isJsonObject()) {
                // In the reverse order the native merger recurses only on objects, so the
                // existing truthy string is retained. Empty strings are outside this fixture.
                require(current.isJsonPrimitive() && current.getAsJsonPrimitive().isString() && !current.getAsString().isEmpty());
            } else require(current.equals(incoming));
        }
    }

    static JsonObject strictObject(String json) throws IOException {
        require(json.length() > 0 && json.length() <= MAX_AGGREGATE_CHARS);
        try (var reader = new JsonReader(new StringReader(json))) {
            reader.setStrictness(Strictness.STRICT);
            var result = object(reader, 1);
            require(reader.peek() == JsonToken.END_DOCUMENT);
            return result;
        }
    }

    private static JsonObject object(JsonReader reader, int depth) throws IOException {
        require(depth <= MAX_DEPTH && reader.peek() == JsonToken.BEGIN_OBJECT);
        var result = new JsonObject();
        reader.beginObject();
        while (reader.hasNext()) {
            String key = reader.nextName();
            require(!result.has(key));
            if (reader.peek() == JsonToken.BEGIN_OBJECT) result.add(key, object(reader, depth + 1));
            else {
                require(reader.peek() == JsonToken.STRING);
                result.addProperty(key, reader.nextString());
            }
        }
        reader.endObject();
        return result;
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalStateException("Unreviewed pursuit adaptive resource target");
    }
}
