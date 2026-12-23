// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.util.ArrayList;
import java.util.List;
import net.rptools.maptool.headless.NativeConnectedFixtureClient.WriteStage;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.gamedata.proto.GameDataDto;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.UpdateDataMsg;

/** Invented values exercise the evidence without any campaign, interpreter or connection. */
final class Pf2eWriteEvidenceTests {
    private static final String FIRST = "image_dict";
    private static final String OBJECT = "{\"alpha\":1,\"beta\":2}";

    private Pf2eWriteEvidenceTests() {}

    static void run() {
        var order = new ArrayList<>(List.of(FIRST));
        order.addAll(IsolatedPf2eWrites.STATIC_DATA.stream().sorted().toList());
        order.addAll(List.of("pz2e_glossary", "pz2e_themes", IsolatedPf2eWrites.SOURCES));
        var baseline = baseline(order);

        var evidence = started(baseline);
        var verifier = new IsolatedPf2eWrites(baseline);
        for (String property : order) {
            reach(evidence, property, WriteStage.EXACT_NOTIFICATION);
            verifier.accept(frame(value(property)));
            for (var stage : WriteStage.values())
                if (stage.ordinal() > WriteStage.EXACT_NOTIFICATION.ordinal()) evidence.reached(stage, property);
        }
        verifier.requireComplete();
        evidence.requireComplete();
        for (var stage : WriteStage.values()) checkCount(evidence, stage, 23);
        var completed = evidence.report();
        check(completed.get("localWritesComplete").getAsBoolean(), "All local writes completed");
        check(completed.get("serverWritePossible").getAsBoolean(), "Delegate entered");
        var entries = completed.getAsJsonArray("writes");
        check(entries.size() == order.size(), "Per-write report available");
        for (int i = 0; i < entries.size(); i++) {
            var row = entries.get(i).getAsJsonObject();
            check(row.get("ordinal").getAsInt() == i + 1 && row.get("property").getAsString().equals(order.get(i))
                    && row.get("stage").getAsString().equals(WriteStage.SCRIPT_WRITE_COMPLETED.name())
                    && row.get("typedComparison").getAsString().equals("equal"), "Completed write evidence ordered");
        }
        check(!completed.toString().contains("alpha") && !completed.toString().contains("beta"), "No value content in report");
        rejects(() -> evidence.reached(WriteStage.ARMED, FIRST));

        // An equivalent JSON object can be rejected by exact baseline checking. The diagnostic
        // records that distinction but does not move the write beyond EXACT_NOTIFICATION.
        assertBaselineRejection(baseline, value(FIRST).toBuilder().setJsonValue("{\"beta\":2,\"alpha\":1}").build(), "equal");
        assertBaselineRejection(baseline, value(FIRST).toBuilder().setJsonValue("{\"alpha\":3,\"beta\":2}").build(), "different");
        assertBaselineRejection(baseline, value(FIRST).toBuilder().setStringValue(OBJECT).build(), "different");

        var encodingMismatch = started(baseline);
        reach(encodingMismatch, FIRST, WriteStage.FRAME_OBSERVED);
        checkCount(encodingMismatch, WriteStage.FRAME_OBSERVED, 1);
        checkCount(encodingMismatch, WriteStage.EXACT_NOTIFICATION, 0);
        check(!encodingMismatch.report().get("serverWritePossible").getAsBoolean(), "No delegate entry on frame mismatch");
        rejects(encodingMismatch::requireComplete);

        var delegateFailure = started(baseline);
        reach(delegateFailure, FIRST, WriteStage.DELEGATE_ENTERED);
        checkCount(delegateFailure, WriteStage.DELEGATE_ENTERED, 1);
        checkCount(delegateFailure, WriteStage.DELEGATE_RETURNED, 0);
        check(delegateFailure.report().get("serverWritePossible").getAsBoolean(), "Delegate failure may have transmitted");
        rejects(delegateFailure::requireComplete);
        rejects(() -> delegateFailure.reached(WriteStage.ARMED, FIRST));

        var conversionFailure = started(baseline);
        conversionFailure.reached(WriteStage.ARMED, FIRST);
        checkCount(conversionFailure, WriteStage.ARMED, 1);
        checkCount(conversionFailure, WriteStage.NOTIFICATION_PAIRED, 0);
        rejects(() -> conversionFailure.reached(WriteStage.NOTIFICATION_ACCEPTED, FIRST));
        rejects(() -> conversionFailure.reached(WriteStage.NOTIFICATION_PAIRED, IsolatedPf2eWrites.SOURCES));
        rejects(() -> conversionFailure.reached(WriteStage.ARMED, FIRST));
        check(!conversionFailure.report().get("serverWritePossible").getAsBoolean(), "Conversion failure remains pre-delegate");
        rejects(conversionFailure::requireComplete);

        var unapproved = started(baseline);
        rejects(() -> unapproved.reached(WriteStage.ARMED, "unrelated"));
        check(unapproved.report().getAsJsonArray("writes").isEmpty(), "Unexpected names never recorded");
    }

    private static Pf2eWriteEvidence started(DataStoreDto baseline) {
        var result = new Pf2eWriteEvidence();
        result.begin(baseline);
        return result;
    }

    private static void reach(Pf2eWriteEvidence evidence, String property, WriteStage last) {
        for (var stage : WriteStage.values()) {
            evidence.reached(stage, property);
            if (stage == last) return;
        }
    }

    private static void assertBaselineRejection(DataStoreDto baseline, GameDataValueDto actual, String comparison) {
        var evidence = started(baseline);
        var verifier = new IsolatedPf2eWrites(baseline);
        reach(evidence, FIRST, WriteStage.EXACT_NOTIFICATION);
        var frame = frame(actual);
        rejects(() -> verifier.accept(frame));
        evidence.rejectedBaseline(frame, verifier);
        var report = evidence.report();
        check(report.getAsJsonArray("writes").get(0).getAsJsonObject().get("typedComparison").getAsString().equals(comparison),
                "Baseline mismatch retains typed diagnostic");
        checkCount(evidence, WriteStage.EXACT_NOTIFICATION, 1);
        checkCount(evidence, WriteStage.EXACT_BASELINE, 0);
        check(!report.get("serverWritePossible").getAsBoolean(), "Exact mismatch did not reach delegate");
        rejects(evidence::requireComplete);
        rejects(() -> verifier.accept(frame(value(FIRST))));
    }

    private static DataStoreDto baseline(List<String> order) {
        var namespace = GameDataDto.newBuilder().setType(IsolatedPf2eWrites.TYPE).setNamespace(IsolatedPf2eWrites.NAMESPACE);
        namespace.addValues(GameDataValueDto.newBuilder().setName(IsolatedPf2eWrites.FLAG).setBooleanValue(false));
        namespace.addValues(GameDataValueDto.newBuilder().setName("unrelated").setStringValue("preserve"));
        for (String property : order.stream().distinct().toList()) namespace.addValues(value(property));
        return DataStoreDto.newBuilder().setDataStoreType("default").addData(namespace).build();
    }

    private static GameDataValueDto value(String name) {
        var value = GameDataValueDto.newBuilder().setName(name);
        return (IsolatedPf2eWrites.SOURCES.equals(name) || "pz2e_publications".equals(name)
                ? value.setStringValue("[]") : value.setJsonValue(OBJECT)).build();
    }

    private static byte[] frame(GameDataValueDto value) {
        return Message.newBuilder().setUpdateDataMsg(UpdateDataMsg.newBuilder().setType(IsolatedPf2eWrites.TYPE)
                .setNamespace(IsolatedPf2eWrites.NAMESPACE).setValue(value)).build().toByteArray();
    }

    private static void checkCount(Pf2eWriteEvidence evidence, WriteStage stage, int expected) {
        check(evidence.report().getAsJsonObject("counts").get(stage.name()).getAsInt() == expected, "Stage count " + stage);
    }

    private static void rejects(Runnable test) {
        try { test.run(); throw new AssertionError("Unexpected acceptance"); }
        catch (IllegalStateException expected) { /* Rejected. */ }
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }
}
