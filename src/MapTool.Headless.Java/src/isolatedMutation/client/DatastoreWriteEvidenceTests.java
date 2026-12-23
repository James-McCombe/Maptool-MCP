// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.time.Duration;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;

/** Socket-free negative cases at the same exact admission and evidence boundaries as the hosted fixture. */
public final class DatastoreWriteEvidenceTests {
    private DatastoreWriteEvidenceTests() {}

    public static void main(String[] args) throws Exception {
        IsolatedNetworkGuard.requireMode("offline");
        require(IsolatedPreferencesFactory.isActive() && args.length == 0);
        oracle();
        success();
        refusedWrites();
        reorderedFrame();
        notificationMismatch();
        nativeCommandSkipped();
        scriptFailure();
        delegateFailure();
        cancelledAfterReturn();
        wrongThread();
        linkedWrites();
        System.out.println("PASS isolated datastore evidence");
    }

    private static void oracle() {
        DatastoreFixture.assertData(DatastoreFixture.data(false), false);
        DatastoreFixture.assertData(DatastoreFixture.data(true), true);
        denied(() -> DatastoreFixture.assertData(DatastoreFixture.data(false), true));
        var data = DatastoreFixture.data(true);
        var namespace = data.getData(0);
        DatastoreFixture.assertData(data.toBuilder().setData(0, namespace.toBuilder().clearValues()
                .addAllValues(namespace.getValuesList().reversed())).build(), true);
        denied(() -> DatastoreFixture.assertData(data.toBuilder().setData(0, namespace.toBuilder()
                .addValues(namespace.getValues(0))).build(), true));
        require(!DatastoreFixture.digest(false).equals(DatastoreFixture.digest(true)));
        DatastoreFixture.assertUpdate(DatastoreFixture.update().toByteArray());
        denied(() -> DatastoreFixture.assertUpdate(DatastoreFixture.update(DatastoreFixture.value(false)).toByteArray()));
        for (String json : new String[]{"{\"alpha\":3,\"alpha\":3,\"beta\":2}",
                "{\"alpha\":\"3\",\"beta\":2}", "{\"alpha\":3,\"beta\":2}extra", "{\"alpha\":4,\"beta\":2}"}) {
            require(!DatastoreFixture.typedEquivalent(DatastoreFixture.update(changedJson(json)).toByteArray()));
        }
        require(!DatastoreFixture.typedEquivalent(DatastoreFixture.update(DatastoreFixture.value(true).toBuilder()
                .setStringValue(DatastoreFixture.AFTER_JSON).build()).toByteArray()));
    }

    private static void success() {
        var evidence = armedNotification(DatastoreFixture.value(true));
        evidence.scriptReturned();
        evidence.encoded(DatastoreFixture.update().toByteArray());
        evidence.beforeDelegate(DatastoreFixture.update());
        evidence.afterDelegate(DatastoreFixture.update());
        evidence.commandReturned();
        require(evidence.commandCompletion().isDone() && !evidence.commandCompletion().isCompletedExceptionally());
        evidence.complete();
        require(evidence.completeLocally());
        var report = evidence.report();
        assertTrue(report, "armed", "notification", "encoded", "exactNotification", "exactBaseline", "typedEquivalent",
                "delegateEntered", "delegateReturned", "commandReturned", "scriptReturned", "completed");
        assertFalse(report, "uncertain", "localUncertain");
        require(report.get("failureStage").getAsString().equals("none"));
        denied(() -> evidence.encoded(DatastoreFixture.update().toByteArray()));
        require(!evidence.completeLocally());
    }

    private static void refusedWrites() {
        var cancelled = new DatastoreWriteEvidence();
        cancelled.fail("cancelled-before-grant");
        denied(cancelled::arm);
        assertFalse(cancelled.report(), "armed", "notification", "uncertain", "localUncertain");

        var unarmed = new DatastoreWriteEvidence();
        denied(() -> unarmed.acceptNotification(DatastoreFixture.TYPE, DatastoreFixture.NAMESPACE, DatastoreFixture.value(true)));
        require(unarmed.report().get("failureStage").getAsString().equals("notification-order"));
        assertFalse(unarmed.report(), "armed", "notification", "encoded", "delegateEntered", "uncertain");

        var wrongTarget = new DatastoreWriteEvidence();
        wrongTarget.arm();
        denied(() -> wrongTarget.acceptNotification(DatastoreFixture.TYPE, "other", DatastoreFixture.value(true)));
        require(wrongTarget.report().get("failureStage").getAsString().equals("notification-target"));
        assertFalse(wrongTarget.report(), "notification", "encoded", "delegateEntered", "uncertain");

        var duplicate = armedNotification(DatastoreFixture.value(true));
        denied(() -> duplicate.acceptNotification(DatastoreFixture.TYPE, DatastoreFixture.NAMESPACE, DatastoreFixture.value(true)));
        denied(() -> duplicate.encoded(DatastoreFixture.update().toByteArray()));
        assertFalse(duplicate.report(), "encoded", "delegateEntered", "uncertain");
    }

    private static void reorderedFrame() {
        var reordered = changedJson("{\"beta\":2,\"alpha\":3}");
        var evidence = armedNotification(reordered);
        var frame = DatastoreFixture.update(reordered).toByteArray();
        require(DatastoreFixture.typedEquivalent(frame));
        denied(() -> DatastoreFixture.assertUpdate(frame));
        denied(() -> evidence.encoded(frame));
        var report = evidence.report();
        assertTrue(report, "notification", "encoded", "exactNotification", "typedEquivalent", "localUncertain");
        assertFalse(report, "exactBaseline", "delegateEntered", "delegateReturned", "completed", "uncertain");
        require(report.get("failureStage").getAsString().equals("frame-baseline"));
    }

    private static void notificationMismatch() {
        var evidence = armedNotification(changedJson("{\"beta\":2,\"alpha\":3}"));
        denied(() -> evidence.encoded(DatastoreFixture.update().toByteArray()));
        assertTrue(evidence.report(), "encoded", "exactBaseline", "typedEquivalent");
        assertFalse(evidence.report(), "exactNotification", "delegateEntered");
        require(evidence.report().get("failureStage").getAsString().equals("frame-notification"));
    }

    private static void nativeCommandSkipped() {
        var evidence = armedNotification(DatastoreFixture.value(true));
        denied(evidence::commandReturned);
        require(evidence.report().get("failureStage").getAsString().equals("command-skipped"));
        assertTrue(evidence.report(), "notification", "commandReturned", "localUncertain");
        assertFalse(evidence.report(), "encoded", "delegateEntered", "completed", "uncertain");
    }

    private static void scriptFailure() {
        var evidence = new DatastoreWriteEvidence();
        evidence.arm();
        var original = new java.util.EmptyStackException();
        var failure = evidence.fail("script-error", original);
        require(failure.getCause() == original);
        require(evidence.commandCompletion().isCompletedExceptionally());
        var report = evidence.report();
        require(report.get("failureStage").getAsString().equals("script-error"));
        assertTrue(report, "armed", "localUncertain");
        assertFalse(report, "notification", "encoded", "delegateEntered", "completed", "uncertain");
        require(!report.has("exceptionMessage") && !report.has("exception"));
    }

    private static void delegateFailure() {
        var evidence = armedNotification(DatastoreFixture.value(true));
        evidence.encoded(DatastoreFixture.update().toByteArray());
        evidence.beforeDelegate(DatastoreFixture.update());
        evidence.transportRejected("outbound");
        evidence.cleanupFailed("receiver-close");
        evidence.fail("later-error");
        var report = evidence.report();
        assertTrue(report, "delegateEntered", "uncertain", "localUncertain");
        assertFalse(report, "delegateReturned", "commandReturned", "completed");
        require(report.get("failureStage").getAsString().equals("delegate-error")
                && report.get("cleanupStage").getAsString().equals("receiver-close"));
        require(evidence.commandCompletion().isCompletedExceptionally());
    }

    private static void cancelledAfterReturn() {
        var evidence = armedNotification(DatastoreFixture.value(true));
        evidence.encoded(DatastoreFixture.update().toByteArray());
        evidence.beforeDelegate(DatastoreFixture.update());
        evidence.afterDelegate(DatastoreFixture.update());
        evidence.commandReturned();
        evidence.fail("cancelled-after-return");
        denied(evidence::scriptReturned);
        denied(evidence::complete);
        assertTrue(evidence.report(), "delegateReturned", "commandReturned", "scriptReturned", "uncertain", "localUncertain");
        assertFalse(evidence.report(), "completed");
    }

    private static void wrongThread() throws Exception {
        var evidence = armedNotification(DatastoreFixture.value(true));
        var worker = Thread.ofVirtual().start(() -> denied(() -> evidence.encoded(DatastoreFixture.update().toByteArray())));
        require(worker.join(Duration.ofSeconds(5)));
        require(evidence.report().get("failureStage").getAsString().equals("frame-order"));
        assertFalse(evidence.report(), "encoded", "delegateEntered", "uncertain");
    }

    private static void linkedWrites() {
        var first = new DatastoreWriteEvidence(1);
        var second = new DatastoreWriteEvidence(2);
        for (int write = 1; write <= LinkedFixture.DATA_COUNT; write++) {
            var evidence = write == 1 ? first : second;
            var frame = LinkedFixture.update(write);
            var update = frame.getUpdateDataMsg();
            evidence.arm();
            evidence.acceptNotification(update.getType(), update.getNamespace(), update.getValue());
            evidence.encoded(frame.toByteArray());
            evidence.beforeDelegate(frame);
            evidence.afterDelegate(frame);
            evidence.commandReturned();
            require(evidence.commandCompletion().isDone() && !evidence.commandCompletion().isCompletedExceptionally());
            require(!evidence.completeLocally());
        }
        for (var evidence : new DatastoreWriteEvidence[]{first, second}) {
            evidence.scriptReturned();
            evidence.complete();
            require(evidence.completeLocally());
            assertTrue(evidence.report(), "notification", "commandReturned", "exactBaseline", "completed");
        }
        var wrong = new DatastoreWriteEvidence(2);
        wrong.arm();
        var update = LinkedFixture.update(1).getUpdateDataMsg();
        denied(() -> wrong.acceptNotification(update.getType(), update.getNamespace(), update.getValue()));
        assertFalse(wrong.report(), "notification", "delegateEntered");
        var wrongValue = new DatastoreWriteEvidence(2);
        var expected = LinkedFixture.update(2).getUpdateDataMsg();
        var value = expected.getValue().toBuilder().setStringValue("wrong").build();
        wrongValue.arm();
        wrongValue.acceptNotification(expected.getType(), expected.getNamespace(), value);
        denied(() -> wrongValue.encoded(DatastoreFixture.update(value).toByteArray()));
        assertTrue(wrongValue.report(), "exactNotification");
        assertFalse(wrongValue.report(), "exactBaseline", "delegateEntered");
    }

    private static DatastoreWriteEvidence armedNotification(GameDataValueDto value) {
        var evidence = new DatastoreWriteEvidence();
        evidence.arm();
        evidence.acceptNotification(DatastoreFixture.TYPE, DatastoreFixture.NAMESPACE, value);
        return evidence;
    }

    private static GameDataValueDto changedJson(String value) {
        return DatastoreFixture.value(true).toBuilder().setJsonValue(value).build();
    }

    private static void assertTrue(JsonObject report, String... names) {
        for (String name : names) require(report.get(name).getAsBoolean());
    }

    private static void assertFalse(JsonObject report, String... names) {
        for (String name : names) require(!report.get(name).getAsBoolean());
    }

    private static void denied(Runnable operation) {
        try { operation.run(); }
        catch (IllegalStateException expected) { return; }
        throw new AssertionError("Unexpected synthetic write allowance");
    }

    private static void require(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected synthetic datastore evidence");
    }
}
