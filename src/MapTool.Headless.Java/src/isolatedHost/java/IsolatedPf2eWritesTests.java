// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.GameDataImporter;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.gamedata.proto.GameDataDto;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.UpdateDataMsg;

/** Synthetic, independent checks at the actual native wire boundary. */
public final class IsolatedPf2eWritesTests {
    private static final String SOURCES = "pz2e_enabledSources";
    private static final String FLAG = "internal:needsInit";

    public static void main(String[] args) throws Exception {
        IsolatedNetworkGuard.requireMode("offline");
        var values = new ArrayList<GameDataValueDto>();
        values.add(value("image_dict"));
        IsolatedPf2eWrites.STATIC_DATA.stream().sorted().map(IsolatedPf2eWritesTests::value).forEach(values::add);
        values.add(value("pz2e_glossary"));
        values.add(value("pz2e_themes"));
        values.add(GameDataValueDto.newBuilder().setName(FLAG).setBooleanValue(false).build());
        values.add(value("unrelated"));
        var baseline = store(values);
        var ordered = new ArrayList<>(values.subList(0, 22));
        ordered.add(value(SOURCES));
        var first = frame(ordered.getFirst());
        var reversed = new ArrayList<>(ordered);
        Collections.reverse(reversed.subList(1, 20));
        for (var sequence : List.of(ordered, reversed)) {
            var writes = new IsolatedPf2eWrites(baseline);
            sequence.forEach(v -> writes.accept(frame(v)));
            writes.requireComplete();
            if (writes.count() != 23) throw new AssertionError("Wrong write count");
            denied(() -> writes.accept(frame(value(SOURCES))));
            denied(writes::requireComplete);
        }

        for (var invalid : List.of(new byte[0], Arrays.copyOf(first, first.length + 1),
                frame(value("image_dict").toBuilder().setJsonValue("{\"other\":1}").build()),
                frame(value("image_dict").toBuilder().setJsonValue("{ }").build()),
                frame(value("image_dict").toBuilder().setStringValue("{}").build()),
                frame(value("unrelated")), frame(values.get(22)), frame(value(SOURCES)),
                Message.newBuilder().setUpdateDataMsg(UpdateDataMsg.newBuilder().setType("addon:")
                        .setNamespace("other").setValue(ordered.getFirst())).build().toByteArray())) {
            var writes = new IsolatedPf2eWrites(baseline);
            denied(() -> writes.accept(invalid));
            denied(() -> writes.accept(first));
        }
        var duplicate = new IsolatedPf2eWrites(baseline);
        duplicate.accept(first);
        duplicate.accept(frame(value(SOURCES)));
        denied(() -> duplicate.accept(frame(value(SOURCES))));
        var incomplete = new IsolatedPf2eWrites(baseline);
        ordered.subList(0, 22).forEach(v -> incomplete.accept(frame(v)));
        denied(incomplete::requireComplete);
        var wrongRestoration = new IsolatedPf2eWrites(baseline);
        ordered.subList(0, 22).forEach(v -> wrongRestoration.accept(frame(v)));
        denied(() -> wrongRestoration.accept(frame(value(SOURCES).toBuilder().setStringValue("[1]").build())));

        String digest = IsolatedPf2eWrites.normalizedDigest(baseline);
        if (!digest.equals(IsolatedPf2eWrites.normalizedDigest(store(values.reversed()))))
            throw new AssertionError("Property enumeration changed digest");
        var originalImage = values.getFirst();
        values.set(0, originalImage.toBuilder().setJsonValue("{\"a\":1,\"b\":2}").build());
        var orderedJson = IsolatedPf2eWrites.normalizedDigest(store(values));
        values.set(0, originalImage.toBuilder().setJsonValue("{\"b\":2,\"a\":1}").build());
        if (orderedJson.equals(IsolatedPf2eWrites.normalizedDigest(store(values))))
            throw new AssertionError("Raw JSON order change missed");
        values.set(0, originalImage.toBuilder().setStringValue(originalImage.getJsonValue()).build());
        if (digest.equals(IsolatedPf2eWrites.normalizedDigest(store(values))))
            throw new AssertionError("Native value type change missed");
        values.set(0, originalImage);
        values.set(23, value("unrelated").toBuilder().setJsonValue("{ }").build());
        if (digest.equals(IsolatedPf2eWrites.normalizedDigest(store(values))))
            throw new AssertionError("Unrelated raw JSON change missed");
        values.set(23, value("different"));
        if (digest.equals(IsolatedPf2eWrites.normalizedDigest(store(values))))
            throw new AssertionError("Unrelated change missed");
        denied(() -> new IsolatedPf2eWrites(store(values.subList(1, values.size()))));
        values.set(23, values.getFirst());
        denied(() -> new IsolatedPf2eWrites(store(values)));
        denied(() -> IsolatedPf2eWrites.normalizedDigest(store(values)));
        values.removeLast();
        values.set(22, values.get(22).toBuilder().setBooleanValue(true).build());
        denied(() -> new IsolatedPf2eWrites(store(values)));
        denied(() -> IsolatedPf2eWrites.normalizedDigest(store(values)));
        denied(() -> new IsolatedPf2eWrites(store(values.subList(0, 22))));
        compareRejectedFrame(baseline, originalImage);
        verifySameValueImport();
        System.out.println("PF2E_WRITES_TESTS_OK");
    }

    private static void compareRejectedFrame(DataStoreDto baseline, GameDataValueDto image) throws Exception {
        var values = new ArrayList<>(baseline.getData(0).getValuesList());
        image = image.toBuilder().setJsonValue("{\"a\":1,\"b\":2}").build();
        values.set(0, image);
        var writes = new IsolatedPf2eWrites(store(values));

        var exactBytes = frame(image);
        var exact = writes.compare(exactBytes, Message.parseFrom(exactBytes));
        require(exact.expectedEnvelope() && exact.expectedOrder() && exact.exactFrame()
                && exact.exactNativeValue() && exact.jsonContentEqual());

        var reorderedBytes = frame(image.toBuilder().setJsonValue("{\"b\":2,\"a\":1}").build());
        var reordered = writes.compare(reorderedBytes, Message.parseFrom(reorderedBytes));
        require(reordered.expectedEnvelope() && reordered.expectedOrder() && !reordered.exactFrame()
                && !reordered.exactNativeValue() && reordered.jsonContentEqual());

        var unrelatedBytes = frame(value("unrelated"));
        var unrelated = writes.compare(unrelatedBytes, Message.parseFrom(unrelatedBytes));
        require(unrelated.property() == null && !unrelated.expectedOrder() && !unrelated.exactFrame());

        var changedBytes = frame(image.toBuilder().setJsonValue("{\"a\":1,\"b\":3}").build());
        require(!writes.compare(changedBytes, Message.parseFrom(changedBytes)).jsonContentEqual());

        var sourceBytes = frame(value(SOURCES));
        var source = writes.compare(sourceBytes, Message.parseFrom(sourceBytes));
        require(source.exactFrame() && !source.expectedOrder());
        denied(() -> writes.accept(reorderedBytes));
        denied(() -> writes.accept(exactBytes));
    }

    private static void verifySameValueImport() throws Exception {
        var store = new DataStoreManager().getDefaultDataStoreForRemoteUpdate();
        String type = IsolatedPf2eWrites.TYPE;
        String namespace = IsolatedPf2eWrites.NAMESPACE;
        store.createNamespace(type, namespace).get(5, TimeUnit.SECONDS);
        var importer = new GameDataImporter(store);
        var unrelated = value("unrelated");
        importer.importData(type, namespace, unrelated);
        var unrelatedBefore = store.getProperty(type, namespace, unrelated.getName()).get(5, TimeUnit.SECONDS);
        for (var expected : List.of(value("image_dict"), value(SOURCES), value(SOURCES))) {
            importer.importData(type, namespace, expected);
            var before = store.getProperty(type, namespace, expected.getName()).get(5, TimeUnit.SECONDS);
            var beforeDto = store.toDto(before).get(5, TimeUnit.SECONDS);
            require(expected.equals(beforeDto));
            // Reading the previous value twice does not establish an import.
            var same = store.getProperty(type, namespace, expected.getName()).get(5, TimeUnit.SECONDS);
            require(!IsolatedPf2eWrites.verifiedReplacement(before, same, expected, beforeDto));
            importer.importData(type, namespace, expected);
            var after = store.getProperty(type, namespace, expected.getName()).get(5, TimeUnit.SECONDS);
            require(IsolatedPf2eWrites.verifiedReplacement(before, after, expected,
                    store.toDto(after).get(5, TimeUnit.SECONDS)));
            require(!IsolatedPf2eWrites.verifiedReplacement(before, after, unrelated,
                    store.toDto(after).get(5, TimeUnit.SECONDS)));
        }
        require(unrelatedBefore == store.getProperty(type, namespace, unrelated.getName()).get(5, TimeUnit.SECONDS));
    }

    private static void require(boolean condition) {
        if (!condition) throw new AssertionError("PF2E frame or native import evidence differs");
    }

    private static DataStoreDto store(List<GameDataValueDto> values) {
        return DataStoreDto.newBuilder().setDataStoreType("default").addData(GameDataDto.newBuilder()
                .setType("addon:").setNamespace("ca.pz2e").addAllValues(values)).build();
    }

    private static GameDataValueDto value(String property) {
        var value = GameDataValueDto.newBuilder().setName(property);
        return (property.equals(SOURCES) || property.equals("pz2e_publications")
                ? value.setStringValue("[]") : value.setJsonValue("{}")).build();
    }

    private static byte[] frame(GameDataValueDto value) {
        return Message.newBuilder().setUpdateDataMsg(UpdateDataMsg.newBuilder().setType("addon:")
                .setNamespace("ca.pz2e").setValue(value)).build().toByteArray();
    }

    private static void denied(Runnable operation) {
        try { operation.run(); }
        catch (IllegalStateException expected) { return; }
        throw new AssertionError("Unexpected framework update allowance");
    }
}
