// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.server.proto.Message;

/** One-use script notification, exact frame, native queue and local completion evidence. */
final class DatastoreWriteEvidence {
    private final Message expected;
    private final String property;
    private final boolean originalValue;
    private final CompletableFuture<Void> commandDone = new CompletableFuture<>();
    private Thread notificationThread;
    private byte[] armedFrame;
    private boolean armed, notification, encoded, exactNotification, exactBaseline, typedEquivalent;
    private boolean delegateEntered, delegateReturned, commandReturned, scriptReturned, callbackTransferReturned, completed;
    private String failureStage = "none";
    private String cleanupStage = "none";

    DatastoreWriteEvidence() {
        this(DatastoreFixture.update(), true);
    }

    DatastoreWriteEvidence(int linkedWrite) {
        this(LinkedFixture.update(linkedWrite), linkedWrite == 1);
    }

    private DatastoreWriteEvidence(Message expected, boolean originalValue) {
        this.expected = expected;
        this.originalValue = originalValue;
        property = expected.getUpdateDataMsg().getValue().getName();
    }

    String property() { return property; }

    synchronized void arm() {
        check(!armed, "arm");
        armed = true;
    }

    synchronized void acceptNotification(String type, String namespace, GameDataValueDto value) {
        check(armed && !notification, "notification-order");
        check(DatastoreFixture.TYPE.equals(type) && DatastoreFixture.NAMESPACE.equals(namespace) && value != null
                && property.equals(value.getName()), "notification-target");
        notification = true;
        notificationThread = Thread.currentThread();
        armedFrame = DatastoreFixture.update(value).toByteArray();
    }

    synchronized void encoded(byte[] bytes) {
        check(notification && !encoded && notificationThread == Thread.currentThread() && bytes != null, "frame-order");
        encoded = true;
        exactNotification = Arrays.equals(armedFrame, bytes);
        exactBaseline = Arrays.equals(expected.toByteArray(), bytes);
        typedEquivalent = originalValue ? DatastoreFixture.typedEquivalent(bytes) : equivalentMessage(bytes);
        check(exactNotification, "frame-notification");
        check(exactBaseline, "frame-baseline");
    }

    synchronized void beforeDelegate(Message message) {
        check(encoded && exactNotification && exactBaseline && !delegateEntered && message.equals(expected),
                "delegate-entry");
        delegateEntered = true;
    }

    synchronized void afterDelegate(Message message) {
        if (!delegateEntered || delegateReturned || !message.equals(expected)) throw fail("delegate-return");
        delegateReturned = true;
        check(true, "delegate-return");
    }

    synchronized void commandReturned() {
        if (!notification || commandReturned) throw fail("command-return-order");
        commandReturned = true;
        check(delegateReturned, "command-skipped");
        armedFrame = null;
        notificationThread = null;
        commandDone.complete(null);
    }

    synchronized void scriptReturned() {
        if (!armed || scriptReturned || callbackTransferReturned) throw fail("script-return");
        scriptReturned = true;
        check(true, "script-return");
    }

    synchronized void callbackTransferReturned() {
        check(armed && commandReturned && !callbackTransferReturned && !scriptReturned, "callback-transfer-return");
        callbackTransferReturned = true;
    }

    synchronized void complete() {
        check(commandReturned && (scriptReturned || callbackTransferReturned) && !completed, "completion");
        completed = true;
    }

    synchronized boolean completeLocally() { return completed && failureStage.equals("none"); }
    synchronized boolean untouched() { return !armed && !hasFailure(); }
    CompletableFuture<Void> commandCompletion() { return commandDone.copy(); }

    synchronized void transportRejected(String category) {
        fail(category.equals("outbound") && delegateEntered && !delegateReturned ? "delegate-error" : category);
    }

    synchronized IllegalStateException fail(String stage) {
        return fail(stage, null);
    }

    synchronized IllegalStateException fail(String stage, Throwable cause) {
        if (failureStage.equals("none")) failureStage = stage;
        var failure = new IllegalStateException("Synthetic datastore write rejected", cause);
        armedFrame = null;
        notificationThread = null;
        commandDone.completeExceptionally(failure);
        return failure;
    }

    synchronized void cleanupFailed(String stage) {
        if (cleanupStage.equals("none")) cleanupStage = stage;
    }

    synchronized boolean hasFailure() { return !failureStage.equals("none"); }

    synchronized JsonObject report() {
        var result = new JsonObject();
        result.addProperty("armed", armed);
        result.addProperty("notification", notification);
        result.addProperty("encoded", encoded);
        result.addProperty("exactNotification", exactNotification);
        result.addProperty("exactBaseline", exactBaseline);
        result.addProperty("typedEquivalent", typedEquivalent);
        result.addProperty("delegateEntered", delegateEntered);
        result.addProperty("delegateReturned", delegateReturned);
        result.addProperty("commandReturned", commandReturned);
        result.addProperty("scriptReturned", scriptReturned);
        result.addProperty("callbackTransferReturned", callbackTransferReturned);
        result.addProperty("completed", completed);
        result.addProperty("failureStage", failureStage);
        result.addProperty("cleanupStage", cleanupStage);
        result.addProperty("uncertain", delegateEntered && (hasFailure() || !cleanupStage.equals("none")));
        result.addProperty("localUncertain", armed && !completed && hasFailure());
        return result;
    }

    private void check(boolean valid, String stage) {
        if (!valid || !failureStage.equals("none")) throw fail(stage);
    }

    /** Diagnostic only. Exact-byte admission remains mandatory. */
    private boolean equivalentMessage(byte[] bytes) {
        if (bytes.length > 4096) return false;
        try { return expected.equals(Message.parseFrom(bytes)); }
        catch (com.google.protobuf.InvalidProtocolBufferException invalid) { return false; }
    }
}
