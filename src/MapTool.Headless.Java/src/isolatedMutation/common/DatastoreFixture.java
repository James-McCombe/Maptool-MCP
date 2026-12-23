// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.gamedata.proto.GameDataDto;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.UpdateDataMsg;

/** Synthetic changed-value oracle shared by isolated host and client. */
public final class DatastoreFixture {
    public static final String TYPE = "addon:";
    public static final String NAMESPACE = "fixture.datastore";
    public static final String PROPERTY = "value";
    public static final String BEFORE_JSON = "{\"alpha\":1,\"beta\":2}";
    public static final String AFTER_JSON = "{\"alpha\":3,\"beta\":2}";
    private static final String FLAG = "internal:needsInit";

    private DatastoreFixture() {}

    static GameDataValueDto value(boolean changed) {
        return GameDataValueDto.newBuilder().setName(PROPERTY).setJsonValue(changed ? AFTER_JSON : BEFORE_JSON).build();
    }

    public static DataStoreDto data(boolean changed) {
        return DataStoreDto.newBuilder().setDataStoreType("default")
                .addData(GameDataDto.newBuilder().setType(TYPE).setNamespace(NAMESPACE)
                        .addValues(GameDataValueDto.newBuilder().setName(FLAG).setBooleanValue(false))
                        .addValues(GameDataValueDto.newBuilder().setName("preserve").setStringValue("unchanged"))
                        .addValues(value(changed))).build();
    }

    public static Message update() { return update(value(true)); }

    static Message update(GameDataValueDto value) {
        return Message.newBuilder().setUpdateDataMsg(UpdateDataMsg.newBuilder().setType(TYPE)
                .setNamespace(NAMESPACE).setValue(value)).build();
    }

    public static void assertData(DataStoreDto actual, boolean changed) {
        var expected = data(changed);
        require(actual.getDataCount() == expected.getDataCount(), "Unexpected datastore entries");
        require(actual.toBuilder().clearData().build().equals(expected.toBuilder().clearData().build()),
                "Unexpected datastore type or metadata");
        var namespace = actual.getData(0);
        require(namespace.toBuilder().clearValues().build().equals(expected.getData(0).toBuilder().clearValues().build()),
                "Unexpected datastore namespace");
        var values = new HashMap<String, GameDataValueDto>();
        for (var entry : namespace.getValuesList()) {
            require(values.putIfAbsent(entry.getName(), entry) == null, "Duplicate native datastore property");
        }
        for (var expectedValue : expected.getData(0).getValuesList()) {
            require(expectedValue.equals(values.remove(expectedValue.getName())), "Unexpected native value or type");
        }
        require(values.isEmpty(), "Unexpected additional native value");
    }

    public static void assertUpdate(byte[] frame) {
        require(Arrays.equals(update().toByteArray(), frame), "Unexpected exact datastore update frame");
    }

    public static String digest(boolean changed) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data(changed).toByteArray())); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    /** Diagnostic only. The typed comparison never admits a frame. */
    static boolean typedEquivalent(byte[] frame) {
        if (frame == null || frame.length > 4096) return false;
        try {
            var actual = Message.parseFrom(frame);
            if (!actual.hasUpdateDataMsg()) return false;
            var update = actual.getUpdateDataMsg();
            var value = update.getValue();
            if (!update.hasValue() || !TYPE.equals(update.getType()) || !NAMESPACE.equals(update.getNamespace())
                    || !PROPERTY.equals(value.getName()) || value.getValueCase() != GameDataValueDto.ValueCase.JSON_VALUE) return false;
            if (!actual.toBuilder().setUpdateDataMsg(update.toBuilder().setValue(value.toBuilder().setJsonValue(AFTER_JSON)))
                    .build().equals(update())) return false;
            return equivalentObject(value.getJsonValue());
        } catch (IOException | RuntimeException failure) {
            return false;
        }
    }

    private static boolean equivalentObject(String json) throws IOException {
        if (json.length() > 128) return false;
        try (var reader = new JsonReader(new StringReader(json))) {
            reader.setStrictness(Strictness.STRICT);
            reader.beginObject();
            var values = new HashMap<String, BigDecimal>();
            while (reader.hasNext()) {
                var key = reader.nextName();
                if (!(key.equals("alpha") || key.equals("beta")) || reader.peek() != JsonToken.NUMBER
                        || values.putIfAbsent(key, new BigDecimal(reader.nextString())) != null) return false;
            }
            reader.endObject();
            return reader.peek() == JsonToken.END_DOCUMENT && values.size() == 2
                    && values.get("alpha").compareTo(BigDecimal.valueOf(3)) == 0
                    && values.get("beta").compareTo(BigDecimal.valueOf(2)) == 0;
        }
    }

    static void require(boolean valid, String message) {
        if (!valid) throw new IllegalStateException(message);
    }
}
