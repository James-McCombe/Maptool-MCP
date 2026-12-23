// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import net.rptools.clientserver.ActivityListener;
import net.rptools.clientserver.simple.DisconnectHandler;
import net.rptools.clientserver.simple.MessageHandler;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.UpdateDataMsg;

/** Capture native ordinary writes off the network; retain only exact-frame fingerprints. */
final class Pf2eFrameEligibility {
    record Frame(String property, String sha256) {}

    private final List<Frame> frames = new ArrayList<>();
    private MapToolClient encoder;
    private NativeFixtureClient fixture;
    private String inputDataSha256;
    private String pendingProperty;
    private byte[] pendingNotification;
    private Thread notificationThread;
    private int armedWrites, completedWrites;

    synchronized void begin(DataStoreDto input) {
        require(encoder == null && inputDataSha256 == null && EventQueue.isDispatchThread()
                && "offline".equals(System.getProperty("isolated.mode"))
                && "pf2e-pursuit".equals(System.getProperty("isolated.fixture.profile"))
                && MapTool.getClient() instanceof NativeFixtureClient);
        fixture = (NativeFixtureClient) MapTool.getClient();
        requireFixture();
        IsolatedPf2eClient.requirePursuitRegistration(false);
        inputDataSha256 = IsolatedPf2eWrites.normalizedDigest(input);
        try {
            // Reuse the stock encoder as in the synthetic first-write probe. The secondary
            // client is never started or installed as the active MapTool client.
            encoder = new MapToolClient(new LocalPlayer("fixture-ordinary-frame-encoder", "fixture"), new CaptureConnection()) {
                @Override public State getState() { return State.Connected; }
            };
        } catch (java.security.GeneralSecurityException failure) {
            throw new IllegalStateException("Offline native encoder unavailable", failure);
        }
    }

    synchronized void beforeWrite(String type, String namespace, String property) {
        requireFixture();
        require(EventQueue.isDispatchThread() && NativeExecution.activeCallbackInitialization() != null
                && encoder != null && pendingProperty == null && pendingNotification == null
                && frames.size() == completedWrites && armedWrites == completedWrites
                && armedWrites < IsolatedPf2eWrites.WRITE_COUNT && IsolatedPf2eWrites.TYPE.equals(type)
                && IsolatedPf2eWrites.NAMESPACE.equals(namespace));
        pendingProperty = property;
        armedWrites++;
    }

    synchronized void acceptWrite(String type, String namespace, GameDataValueDto value) {
        requireFixture();
        require(encoder != null && pendingProperty != null && pendingProperty.equals(value.getName())
                && pendingNotification == null && frames.size() == completedWrites
                && IsolatedPf2eWrites.TYPE.equals(type) && IsolatedPf2eWrites.NAMESPACE.equals(namespace));
        // Compare the independently encoded notification envelope to the actual stock encoder bytes.
        // Neither frame is used to apply another datastore write.
        pendingNotification = frame(value);
        notificationThread = Thread.currentThread();
        try {
            encoder.getServerCommand().updateData(type, namespace, value);
            require(pendingNotification == null && frames.size() == completedWrites + 1);
        } finally {
            pendingNotification = null;
            notificationThread = null;
        }
    }

    private synchronized void encoded(Object channel, byte[] bytes) {
        requireFixture();
        require(channel == null && bytes != null && pendingNotification != null
                && notificationThread == Thread.currentThread() && Arrays.equals(pendingNotification, bytes)
                && frames.size() == completedWrites);
        frames.add(new Frame(pendingProperty, NativeConnectedFixtureClient.sha256(bytes)));
        pendingNotification = null;
    }

    synchronized void afterWrite() {
        requireFixture();
        require(EventQueue.isDispatchThread() && NativeExecution.activeCallbackInitialization() != null
                && pendingProperty != null && pendingNotification == null && frames.size() == completedWrites + 1);
        completedWrites++;
        pendingProperty = null;
    }

    synchronized JsonObject finish(DataStoreDto settled) {
        requireFixture();
        require(encoder != null && armedWrites == IsolatedPf2eWrites.WRITE_COUNT && completedWrites == armedWrites
                && frames.size() == completedWrites && pendingProperty == null && pendingNotification == null);
        IsolatedPf2eClient.requirePursuitRegistration(true);
        var result = compare(inputDataSha256, settled, frames);
        result.addProperty("registrationBeforeAbsent", true);
        result.addProperty("registrationAfterVerified", true);
        result.addProperty("stableResourceOrder", PursuitResourceOrder.stableOrderObserved());
        result.addProperty("resourceOrderVerified", true);
        encoder = null;
        return result;
    }

    private void requireFixture() {
        require(fixture != null && MapTool.getClient() == fixture && fixture != encoder
                && fixture.getState() == MapToolClient.State.New && !fixture.getConnection().isAlive()
                && fixture.attempts().isEmpty());
    }

    /** The actual connected guard compares each write to the settled datastore's exact bytes. */
    static JsonObject compare(String inputDigest, DataStoreDto settled, List<Frame> frames) {
        require(inputDigest != null && inputDigest.matches("[0-9a-f]{64}") && frames.size() == IsolatedPf2eWrites.WRITE_COUNT);
        String settledDigest = IsolatedPf2eWrites.normalizedDigest(settled);
        var expected = new HashMap<String, String>();
        for (var value : settled.getData(0).getValuesList()) {
            if (IsolatedPf2eWrites.STATIC_DATA.contains(value.getName())
                    || List.of("image_dict", "pz2e_glossary", "pz2e_themes").contains(value.getName())) {
                require(IsolatedPf2eWrites.nativeJsonShape(value));
                expected.put(value.getName(), NativeConnectedFixtureClient.sha256(frame(value)));
            }
        }
        require(expected.size() == IsolatedPf2eWrites.WRITE_COUNT - 1);
        var imported = new HashSet<String>();
        var rows = new JsonArray();
        boolean allExact = true;
        for (int i = 0; i < frames.size(); i++) {
            var frame = frames.get(i);
            require(IsolatedPf2eWrites.expectedProperty(i, imported, frame.property())
                    && frame.sha256() != null && frame.sha256().matches("[0-9a-f]{64}"));
            if (i > 0 && i < 20) imported.add(frame.property());
            String expectedDigest = expected.get(frame.property());
            require(expectedDigest != null);
            boolean exact = frame.sha256().equals(expectedDigest);
            allExact &= exact;
            var row = new JsonObject();
            row.addProperty("ordinal", i + 1);
            row.addProperty("property", frame.property());
            row.addProperty("actualFrameSha256", frame.sha256());
            row.addProperty("settledFrameSha256", expectedDigest);
            row.addProperty("exact", exact);
            rows.add(row);
        }
        require(imported.equals(IsolatedPf2eWrites.STATIC_DATA));
        var result = new JsonObject();
        result.addProperty("inputDataSha256", inputDigest);
        result.addProperty("settledDataSha256", settledDigest);
        result.addProperty("armedWrites", frames.size());
        result.addProperty("notificationMatches", frames.size());
        result.addProperty("encodedFrames", frames.size());
        result.addProperty("completedWrites", frames.size());
        result.addProperty("allExact", allExact);
        result.add("frames", rows);
        return result;
    }

    static byte[] frame(GameDataValueDto value) {
        return Message.newBuilder().setUpdateDataMsg(UpdateDataMsg.newBuilder().setType(IsolatedPf2eWrites.TYPE)
                .setNamespace(IsolatedPf2eWrites.NAMESPACE).setValue(value)).build().toByteArray();
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalStateException("Offline native frame evidence rejected");
    }

    private final class CaptureConnection implements Connection {
        @Override public void sendMessage(Object channel, byte[] bytes) { encoded(channel, bytes); }
        @Override public void open() { throw new IllegalStateException("Capture connection cannot open"); }
        @Override public void close() {}
        @Override public boolean isAlive() { return false; }
        @Override public String getId() { return "fixture-ordinary-frame-encoder"; }
        @Override public String getError() { return null; }
        @Override public void addMessageHandler(MessageHandler handler) {}
        @Override public void removeMessageHandler(MessageHandler handler) {}
        @Override public void addDisconnectHandler(DisconnectHandler handler) {}
        @Override public void removeDisconnectHandler(DisconnectHandler handler) {}
        @Override public void addActivityListener(ActivityListener listener) {}
        @Override public void removeActivityListener(ActivityListener listener) {}
    }
}
