// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.util.Arrays;
import java.util.List;
import net.rptools.clientserver.ActivityListener;
import net.rptools.clientserver.simple.DisconnectHandler;
import net.rptools.clientserver.simple.MessageHandler;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.ServerCommandClientImpl;
import net.rptools.maptool.client.script.javascript.api.JSAPIToken;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.TokenDto;
import net.rptools.maptool.server.proto.TokenPropertyValueDto;
import net.rptools.maptool.server.proto.TokenUpdateDto;
import net.rptools.maptool.server.proto.UpdateTokenPropertyMsg;

/** Direct host API and native encoder evidence only, with no guest script or campaign mutation. */
public final class SyntheticTokenDeltaTests {
    private static final String PLAYER = "synthetic-delta-owner";
    private static final String PROPERTY = "synthetic-counter";
    private static final String STATE = "synthetic-marker";

    public static void main(String[] args) {
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(45_000); } catch (InterruptedException stopped) { return; }
            Runtime.getRuntime().halt(2);
        });
        int exit = 1;
        try {
            IsolatedNetworkGuard.requireMode("offline");
            check(args.length == 0 && IsolatedPreferencesFactory.isActive()
                    && Boolean.getBoolean("maptool.stageOne") && GraphicsEnvironment.isHeadless(),
                    "Fixed isolated headless scenario required");
            run();
            System.out.println("PASS synthetic token setter boundaries");
            exit = 0;
        } catch (Throwable failure) {
            failure.printStackTrace();
        } finally {
            System.exit(exit);
        }
    }

    private static void run() throws Exception {
        var activeSink = new CaptureConnection();
        var encoderSink = new CaptureConnection();
        var active = new DisposableClient(PLAYER, activeSink, false);
        var encoder = new DisposableClient("synthetic-delta-encoder", encoderSink, true);
        try {
            MapTool.initializeStageOne(active);
            EventQueue.invokeAndWait(() -> {
                check(active.getState() == MapToolClient.State.New && encoder.getState() == MapToolClient.State.New,
                        "Both clients remain unstarted");
                check(MapTool.getServer() == null && MapTool.getFrame() == null && Window.getWindows().length == 0,
                        "No host or desktop renderer");
                var campaign = active.getCampaign();
                var campaignBefore = campaign.toDto();
                var token = new Token();
                token.setName("Synthetic detached token");
                token.setOwnedByAll(false);
                token.addOwner(PLAYER);
                token.setProperty(PROPERTY, "prior");
                token.setProperty("unchanged", "retained");
                token.setState("unchanged", true);
                check(token.isOwner(PLAYER) && !token.isOwner("synthetic-other"), "Native explicit token ownership");
                check(NativeContext.zones().stream().noneMatch(zone -> zone.getToken(token.getId()) != null),
                        "Token is detached from the active campaign");
                var api = new JSAPIToken(token);
                var before = token.toDto();
                var propertyExpected = before.toBuilder().putProperties(PROPERTY, "next").build();
                rendererFailure(() -> api.setProperty(PROPERTY, "next"));
                check(token.toDto().equals(propertyExpected) && activeSink.attempts == 0,
                        "Property changes locally before renderer failure without transmission");
                var stateExpected = propertyExpected.toBuilder().putState(STATE,
                        TokenDto.State.newBuilder().setBoolValue(true).build()).build();
                rendererFailure(() -> api.setState(STATE, true));
                check(token.toDto().equals(stateExpected) && activeSink.attempts == 0,
                        "Boolean state changes locally before renderer failure without transmission");

                // The explicit-map sender is an encoder only. A synthetic ID is sufficient,
                // and this separate client has no campaign target, receiver or live transport.
                var mapId = new GUID();
                send(encoder, encoderSink, mapId, token.getId(), Token.Update.setProperty,
                        List.of(string(PROPERTY), string("next")));
                send(encoder, encoderSink, mapId, token.getId(), Token.Update.setState,
                        List.of(string(STATE), TokenPropertyValueDto.newBuilder().setBoolValue(true).build()));
                check(token.toDto().equals(stateExpected) && encoderSink.attempts == 2 && activeSink.attempts == 0,
                        "Two exact native delta frames without further model changes");
                check(MapTool.getCampaign() == campaign && campaign.toDto().equals(campaignBefore),
                        "Active campaign preserved");
                check(active.getState() == MapToolClient.State.New && encoder.getState() == MapToolClient.State.New
                        && !active.getConnection().isAlive() && !encoder.getConnection().isAlive()
                        && MapTool.getServer() == null && MapTool.getFrame() == null && Window.getWindows().length == 0,
                        "No connection, desktop or host was opened");
            });
        } finally {
            encoder.close();
            active.close();
        }
    }

    private static void rendererFailure(Runnable operation) {
        try {
            operation.run();
        } catch (NullPointerException expected) {
            var frames = Arrays.asList(expected.getStackTrace());
            check(frames.stream().anyMatch(frame -> frame.getClassName().equals(Token.class.getName())
                            && frame.getMethodName().equals("getZoneRenderer"))
                    && frames.stream().anyMatch(frame -> frame.getClassName().equals(ServerCommandClientImpl.class.getName())
                            && frame.getMethodName().equals("updateTokenProperty")),
                    "Native renderer-dependent sender caused failure");
            return;
        }
        throw new AssertionError("Expected renderer-dependent setter failure");
    }

    private static TokenPropertyValueDto string(String text) {
        return TokenPropertyValueDto.newBuilder().setStringValue(text).build();
    }

    private static void send(DisposableClient encoder, CaptureConnection sink, GUID mapId, GUID tokenId,
                             Token.Update update, List<TokenPropertyValueDto> values) {
        var expected = Message.newBuilder().setUpdateTokenPropertyMsg(UpdateTokenPropertyMsg.newBuilder()
                .setZoneGuid(mapId.toString()).setTokenGuid(tokenId.toString())
                .setProperty(TokenUpdateDto.valueOf(update.name())).addAllValues(values)).build();
        check(sink.expected == null, "No pending native frame");
        int previous = sink.attempts;
        sink.expected = expected.toByteArray();
        try {
            // This unstarted encoder alone reports Connected while one exact capture is armed.
            ((ServerCommandClientImpl) encoder.getServerCommand()).updateTokenProperty(mapId, tokenId, update, values);
            check(sink.expected == null && sink.attempts == previous + 1, "Exactly one matching typed native frame");
        } finally {
            sink.expected = null;
        }
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }

    private static final class DisposableClient extends MapToolClient {
        private final CaptureConnection sink;
        private final boolean encoder;

        DisposableClient(String name, CaptureConnection sink, boolean encoder) throws java.security.GeneralSecurityException {
            super(new LocalPlayer(name, "fixture"), sink);
            this.sink = sink;
            this.encoder = encoder;
        }

        @Override public State getState() {
            return encoder && sink.expected != null ? State.Connected : super.getState();
        }

        @Override public void start() { throw new AssertionError("The disposable client cannot start"); }
    }

    private static final class CaptureConnection implements Connection {
        private byte[] expected;
        private int attempts;

        @Override public void sendMessage(Object channel, byte[] bytes) {
            attempts++;
            check(EventQueue.isDispatchThread() && expected != null && channel == null
                    && Arrays.equals(expected, bytes), "Unexpected or mismatched native frame");
            expected = null;
        }

        @Override public void open() { throw new AssertionError("Capture connection cannot open"); }
        @Override public void close() {}
        @Override public boolean isAlive() { return false; }
        @Override public String getId() { return "synthetic-token-delta-sink"; }
        @Override public String getError() { return null; }
        @Override public void addMessageHandler(MessageHandler handler) {}
        @Override public void removeMessageHandler(MessageHandler handler) {}
        @Override public void addDisconnectHandler(DisconnectHandler handler) {}
        @Override public void removeDisconnectHandler(DisconnectHandler handler) {}
        @Override public void addActivityListener(ActivityListener listener) {}
        @Override public void removeActivityListener(ActivityListener listener) {}
    }
}
