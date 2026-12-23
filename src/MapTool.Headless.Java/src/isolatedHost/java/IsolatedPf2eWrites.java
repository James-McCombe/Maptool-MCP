// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.Strictness;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.protobuf.CodedOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.model.gamedata.data.DataValue;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.UpdateDataMsg;

/** A separate instance checks each boundary of one ordinary initialization on the pinned host. */
public final class IsolatedPf2eWrites {
    static final String TYPE = "addon:";
    static final String NAMESPACE = "ca.pz2e";
    static final String SOURCES = "pz2e_enabledSources";
    static final String FLAG = "internal:needsInit";
    static final Set<String> STATIC_DATA = Set.of("pz2e_action", "pz2e_ammo", "pz2e_ancestry",
            "pz2e_background", "pz2e_class", "pz2e_condition", "pz2e_effect", SOURCES, "pz2e_feat",
            "pz2e_hazard", "pz2e_heritage", "pz2e_item", "pz2e_kit", "pz2e_npc", "pz2e_publications",
            "pz2e_source", "pz2e_spell", "pz2e_tagData", "pz2e_vehicle");
    static final int WRITE_COUNT = 23;

    // The host has already run ordinary initialization. Limit this connected test to the
    // exact typed values it supplied, including both writes of the enabled-source list.
    private final Map<String, byte[]> frames = new HashMap<>();
    private final Map<String, GameDataValueDto> expectedValues = new HashMap<>();
    private final Set<String> imported = new HashSet<>();
    private int count;
    private boolean failed;

    public IsolatedPf2eWrites(DataStoreDto baseline) {
        var data = properties(baseline);
        for (String name : STATIC_DATA) addFrame(data.get(name));
        for (String name : Set.of("image_dict", "pz2e_glossary", "pz2e_themes")) addFrame(data.get(name));
    }

    private void addFrame(GameDataValueDto value) {
        if (value == null || !nativeJsonShape(value)) throw new IllegalStateException("Invalid framework baseline");
        // ServerCommandClientImpl.updateData uses this exact, unchannelled envelope.
        var update = UpdateDataMsg.newBuilder().setType(TYPE).setNamespace(NAMESPACE).setValue(value);
        frames.put(value.getName(), Message.newBuilder().setUpdateDataMsg(update).build().toByteArray());
        expectedValues.put(value.getName(), value);
    }

    static boolean expectedProperty(int count, Set<String> imported, String name) {
        // library.getContents need not list the static files in the same order across JVMs.
        return switch (count) {
            case 0 -> "image_dict".equals(name);
            case 20 -> "pz2e_glossary".equals(name);
            case 21 -> "pz2e_themes".equals(name);
            case 22 -> SOURCES.equals(name);
            default -> count > 0 && count < 20 && name != null && STATIC_DATA.contains(name)
                    && !imported.contains(name);
        };
    }

    public synchronized void accept(byte[] bytes) {
        if (!failed) {
            for (var frame : frames.entrySet()) {
                String name = frame.getKey();
                if (expectedProperty(count, imported, name) && Arrays.equals(frame.getValue(), bytes)) {
                    if (count > 0 && count < 20) imported.add(name);
                    count++;
                    return;
                }
            }
        }
        failed = true;
        throw new IllegalStateException("Unrehearsed framework update");
    }

    public synchronized int count() { return count; }

    /** Bounded metadata about a rejected candidate. JSON equality never grants admission. */
    public synchronized FrameComparison compare(byte[] bytes, Message message) {
        if (!message.hasUpdateDataMsg()) return new FrameComparison(null, false, false, false, false, false);
        var update = message.getUpdateDataMsg();
        var candidate = update.getValue();
        var expected = expectedValues.get(candidate.getName());
        boolean expectedEnvelope = TYPE.equals(update.getType()) && NAMESPACE.equals(update.getNamespace());
        if (expected == null) return new FrameComparison(null, expectedEnvelope, false, false, false, false);
        String property = expected.getName();
        return new FrameComparison(property, expectedEnvelope, expectedProperty(count, imported, property),
                Arrays.equals(frames.get(property), bytes), expected.equals(candidate),
                sameJsonContent(expected, candidate));
    }

    public record FrameComparison(String property, boolean expectedEnvelope, boolean expectedOrder,
                                  boolean exactFrame, boolean exactNativeValue, boolean jsonContentEqual) {}

    /** The pinned MemoryDataStore replaces the actual DataValue even on a same-value import. */
    public static boolean verifiedReplacement(DataValue before, DataValue after,
                                              GameDataValueDto expected, GameDataValueDto observed) {
        return before != null && after != null && before != after && expected.equals(observed);
    }

    private static boolean sameJsonContent(GameDataValueDto expected, GameDataValueDto candidate) {
        if (expected.getValueCase() != candidate.getValueCase() || !nativeJsonShape(candidate)) return false;
        boolean array = expected.getValueCase() == GameDataValueDto.ValueCase.STRING_VALUE;
        String left = array ? expected.getStringValue() : expected.getJsonValue();
        String right = array ? candidate.getStringValue() : candidate.getJsonValue();
        try {
            return JsonParser.parseString(left).equals(JsonParser.parseString(right));
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    public synchronized void requireComplete() {
        if (failed || count != WRITE_COUNT || !imported.equals(STATIC_DATA)) {
            failed = true;
            throw new IllegalStateException("Incomplete framework update sequence");
        }
    }

    private static Map<String, GameDataValueDto> properties(DataStoreDto data) {
        if (!"default".equals(data.getDataStoreType()) || data.getDataCount() != 1
                || !TYPE.equals(data.getData(0).getType()) || !NAMESPACE.equals(data.getData(0).getNamespace()))
            throw new IllegalStateException("Unexpected isolated datastore");
        var values = new TreeMap<String, GameDataValueDto>();
        for (var value : data.getData(0).getValuesList()) {
            if (value.getName().isEmpty() || values.putIfAbsent(value.getName(), value) != null)
                throw new IllegalStateException("Invalid isolated datastore key");
        }
        var flag = values.get(FLAG);
        if (flag == null || flag.getValueCase() != GameDataValueDto.ValueCase.BOOLEAN_VALUE || flag.getBooleanValue())
            throw new IllegalStateException("Ordinary initialization requires a false native flag");
        return values;
    }

    /** Property enumeration order can vary. Preserve native types, raw JSON and all other fields. */
    public static String normalizedDigest(DataStoreDto data) {
        var values = properties(data);
        var sorted = data.getData(0).toBuilder().clearValues().addAllValues(values.values());
        var normalized = data.toBuilder().setData(0, sorted).build();
        var bytes = new byte[normalized.getSerializedSize()];
        var output = CodedOutputStream.newInstance(bytes);
        output.useDeterministicSerialization();
        try {
            normalized.writeTo(output);
            output.checkNoSpaceLeft();
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (IOException | NoSuchAlgorithmException error) {
            throw new IllegalStateException("Cannot fingerprint isolated datastore", error);
        }
    }

    static boolean nativeJsonShape(GameDataValueDto value) {
        // MTScriptDataConversion stores both reviewed arrays as strings containing JSON.
        boolean array = SOURCES.equals(value.getName()) || "pz2e_publications".equals(value.getName());
        var type = array ? GameDataValueDto.ValueCase.STRING_VALUE : GameDataValueDto.ValueCase.JSON_VALUE;
        if (value.getValueCase() != type) return false;
        try (var reader = new JsonReader(new StringReader(array ? value.getStringValue() : value.getJsonValue()))) {
            reader.setStrictness(Strictness.STRICT);
            if (reader.peek() != (array ? JsonToken.BEGIN_ARRAY : JsonToken.BEGIN_OBJECT)) return false;
            reader.skipValue();
            return reader.peek() == JsonToken.END_DOCUMENT;
        } catch (IOException | IllegalStateException invalid) {
            return false;
        }
    }
}
