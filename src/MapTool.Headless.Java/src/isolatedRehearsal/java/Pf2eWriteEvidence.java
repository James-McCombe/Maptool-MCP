// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import net.rptools.maptool.headless.NativeConnectedFixtureClient.WriteStage;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.server.proto.Message;

/** Local proof of each guarded ordinary write, including attempted versus returned delivery. */
final class Pf2eWriteEvidence {
    private static final int MAX_DIAGNOSTIC_FRAME = 16 * 1024 * 1024;
    private record Entry(String property, WriteStage stage, String typedComparison) {}

    // The transport serializes all stages. Publish immutable snapshots without holding its lock
    // so a watchdog can read the last boundary even if the native delegate does not return.
    private volatile List<Entry> progress = List.of();
    private Map<String, GameDataValueDto> baseline;

    void begin(DataStoreDto data) {
        require(baseline == null);
        IsolatedPf2eWrites.normalizedDigest(data);
        var values = new HashMap<String, GameDataValueDto>();
        for (var value : data.getData(0).getValuesList()) values.put(value.getName(), value);
        baseline = Map.copyOf(values);
    }

    void reached(WriteStage stage, String property) {
        require(baseline != null && baseline.containsKey(property));
        var entries = new ArrayList<>(progress);
        if (stage == WriteStage.ARMED) {
            require(entries.size() < IsolatedPf2eWrites.WRITE_COUNT
                    && (entries.isEmpty() || entries.getLast().stage() == WriteStage.SCRIPT_WRITE_COMPLETED)
                    && IsolatedPf2eWrites.expectedProperty(entries.size(), entries.stream().map(Entry::property)
                            .collect(Collectors.toSet()), property));
            entries.add(new Entry(property, stage, "not-observed"));
        } else {
            require(!entries.isEmpty());
            var previous = entries.removeLast();
            require(previous.property().equals(property) && previous.stage().ordinal() + 1 == stage.ordinal());
            entries.add(new Entry(property, stage, stage == WriteStage.EXACT_BASELINE ? "equal" : previous.typedComparison()));
        }
        progress = List.copyOf(entries);
    }

    /** Called only after the exact baseline verifier rejects a frame. Never grants transmission. */
    void rejectedBaseline(byte[] frame, IsolatedPf2eWrites verifier) {
        var entries = new ArrayList<>(progress);
        require(!entries.isEmpty());
        var previous = entries.removeLast();
        require(previous.stage() == WriteStage.EXACT_NOTIFICATION);
        entries.add(new Entry(previous.property(), previous.stage(), compare(frame, baseline.get(previous.property()), verifier)));
        progress = List.copyOf(entries);
    }

    private static String compare(byte[] frame, GameDataValueDto expected, IsolatedPf2eWrites verifier) {
        if (frame == null || frame.length > MAX_DIAGNOSTIC_FRAME || expected.getSerializedSize() > MAX_DIAGNOSTIC_FRAME)
            return "unavailable";
        try {
            var comparison = verifier.compare(frame, Message.parseFrom(frame));
            if (!expected.getName().equals(comparison.property()) || !comparison.expectedEnvelope() || !comparison.expectedOrder())
                return "different";
            if (comparison.exactNativeValue()) return "equal";
            // Native JSON objects are represented using Gson. This diagnostic ignores object member
            // ordering but retains native types; STRING_VALUE (including array text) stays exact.
            return expected.getValueCase() == GameDataValueDto.ValueCase.JSON_VALUE && comparison.jsonContentEqual()
                    ? "equal" : "different";
        } catch (IOException | RuntimeException failure) {
            return "unavailable";
        }
    }

    void requireComplete() {
        var entries = progress;
        require(count(entries, WriteStage.SCRIPT_WRITE_COMPLETED) == IsolatedPf2eWrites.WRITE_COUNT);
    }

    JsonObject report() {
        var entries = progress;
        var result = new JsonObject();
        var counts = new JsonObject();
        for (var stage : WriteStage.values()) counts.addProperty(stage.name(), count(entries, stage));
        result.add("counts", counts);
        var writes = new JsonArray();
        for (int i = 0; i < entries.size(); i++) {
            var entry = entries.get(i);
            var item = new JsonObject();
            item.addProperty("ordinal", i + 1);
            item.addProperty("property", entry.property());
            item.addProperty("stage", entry.stage().name());
            item.addProperty("typedComparison", entry.typedComparison());
            writes.add(item);
        }
        result.add("writes", writes);
        result.addProperty("localWritesComplete", count(entries, WriteStage.SCRIPT_WRITE_COMPLETED) == IsolatedPf2eWrites.WRITE_COUNT);
        result.addProperty("serverWritePossible", count(entries, WriteStage.DELEGATE_ENTERED) != 0);
        return result;
    }

    private static long count(List<Entry> entries, WriteStage stage) {
        return entries.stream().filter(entry -> entry.stage().ordinal() >= stage.ordinal()).count();
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalStateException("Ordinary write evidence rejected");
    }
}
