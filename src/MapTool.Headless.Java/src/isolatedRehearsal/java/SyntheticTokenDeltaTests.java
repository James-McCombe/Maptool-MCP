// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.common.eventbus.Subscribe;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.clientserver.ActivityListener;
import net.rptools.clientserver.simple.DisconnectHandler;
import net.rptools.clientserver.simple.MessageHandler;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.ServerCommandClientImpl;
import net.rptools.maptool.client.script.javascript.api.JSAPIToken;
import net.rptools.maptool.events.MapToolEventBus;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.model.zones.TokensChanged;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.TokenDto;
import net.rptools.maptool.server.proto.TokenPropertyValueDto;
import net.rptools.maptool.server.proto.TokenUpdateDto;
import net.rptools.maptool.server.proto.UpdateTokenPropertyMsg;

/** Socket-free native setter, model event and encoder evidence on invented objects. */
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
                var token = token("Synthetic detached token");
                check(token.isOwner(PLAYER) && !token.isOwner("synthetic-other"), "Native explicit token ownership");
                check(NativeContext.zones().stream().noneMatch(zone -> zone.getToken(token.getId()) != null),
                        "Token is detached from the active campaign");
                var api = new JSAPIToken(token);
                var before = token.toDto();
                denied(() -> api.setProperty(PROPERTY, "next"));
                denied(() -> api.setState(STATE, true));
                check(token.toDto().equals(before) && activeSink.attempts == 0,
                        "Default-deny adapted setters preserve the detached token");

                // Historical desktop ordering: manual local setter followed by the
                // untouched renderer-dependent native overload. The headless JS
                // overlay must now reject before reaching either of these steps.
                var propertyExpected = before.toBuilder().putProperties(PROPERTY, "next").build();
                token.setProperty(PROPERTY, "next");
                rendererFailure(() -> MapTool.serverCommand().updateTokenProperty(token,
                        Token.Update.setProperty, PROPERTY, "next"));
                check(token.toDto().equals(propertyExpected) && activeSink.attempts == 0,
                        "Property changes locally before renderer failure without transmission");
                var stateExpected = propertyExpected.toBuilder().putState(STATE,
                        TokenDto.State.newBuilder().setBoolValue(true).build()).build();
                token.setState(STATE, true);
                rendererFailure(() -> MapTool.serverCommand().updateTokenProperty(token,
                        Token.Update.setState, STATE, true));
                check(token.toDto().equals(stateExpected) && activeSink.attempts == 0,
                        "Boolean state changes locally before renderer failure without transmission");

                // The explicit-map sender is an encoder only. A synthetic ID is sufficient,
                // and this separate client has no campaign target, receiver or live transport.
                var mapId = new GUID();
                var encoderId = new GUID();
                send(encoder, encoderSink, mapId, encoderId, Token.Update.setProperty,
                        List.of(string(PROPERTY), string("next")));
                send(encoder, encoderSink, mapId, encoderId, Token.Update.setState,
                        List.of(string(STATE), TokenPropertyValueDto.newBuilder().setBoolValue(true).build()));
                check(token.toDto().equals(stateExpected) && encoderSink.attempts == 2 && activeSink.attempts == 0,
                        "Two exact native delta frames without further model changes");
                check(MapTool.getCampaign() == campaign && campaign.toDto().equals(campaignBefore),
                        "Active campaign preserved");

                guardedDeltas(active, encoder, activeSink, token);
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

    private static Token token(String name) {
        var token = new Token();
        token.setName(name);
        token.setOwnedByAll(false);
        token.addOwner(PLAYER);
        token.setProperty(PROPERTY, "prior");
        token.setProperty("unchanged", "retained");
        token.setState("unchanged", true);
        return token;
    }

    private static Zone zone(String name) {
        var zone = new Zone();
        zone.setName(name);
        zone.setGrid(new SquareGrid());
        zone.setHasFog(false);
        zone.setBackgroundPaint(new DrawableColorPaint(0));
        return zone;
    }

    private static void guardedDeltas(DisposableClient active, DisposableClient encoder,
                                      CaptureConnection sink, Token detached) {
        var campaign = new Campaign();
        var current = zone("Synthetic current map");
        var target = zone("Synthetic target map");
        var token = token("Synthetic attached token");
        var other = token("Synthetic other token");
        campaign.putZone(current);
        campaign.putZone(target);
        current.putToken(other);
        target.putToken(token);
        active.setCampaign(campaign);
        StageOne.campaignReceived();
        NativeAdapter.selection.reconcile(active);
        NativeContext.switchMap(current);
        var api = new JSAPIToken(token);
        var before = token.toDto();
        var otherBefore = other.toDto();
        var detachedBefore = detached.toDto();

        denied(() -> api.setProperty(PROPERTY, "next"));
        denied(() -> api.setState(STATE, true));
        denied(NativeTokenDeltas::requireCompleted);
        check(token.toDto().equals(before) && sink.attempts == 0, "No scope means no attached mutation");

        var changes = new ChangeCapture(target, token);
        var bus = new MapToolEventBus().getMainEventBus();
        bus.register(changes);
        active.captureConnected = true; // no connection opens; only the encoder's state gate is simulated
        try {
            for (Runnable invalid : List.<Runnable>of(
                    () -> scope(encoder, target, token, "next", () -> api.setProperty(PROPERTY, "next")),
                    () -> scope(active, current, token, "next", () -> api.setProperty(PROPERTY, "next")),
                    () -> scope(active, target, detached, "next", () -> new JSAPIToken(detached).setProperty(PROPERTY, "next")),
                    () -> scope(active, target, token, "next", () -> new JSAPIToken(other).setProperty(PROPERTY, "next")),
                    () -> scope(active, target, token, "next", () -> new JSAPIToken(Token.fromDto(before)).setProperty(PROPERTY, "next")),
                    () -> scope(active, target, token, "next", () -> api.setProperty("wrong", "next")),
                    () -> scope(active, target, token, "next", () -> api.setProperty(PROPERTY, "wrong")),
                    () -> scope(active, target, token, "next", () -> api.setState(STATE, true)),
                    () -> scope(active, target, token, "next", () -> NativeTokenDeltas.apply(token, Token.Update.setProperty, PROPERTY, true)),
                    () -> NativeTokenDeltas.run(active, target, token, Token.Update.setState, STATE, true,
                            () -> NativeTokenDeltas.apply(token, Token.Update.setState, STATE, "true")),
                    () -> scope(active, target, token, "next", () -> {}),
                    () -> scope(active, target, token, "next", () -> {
                        denied(NativeTokenDeltas::requireCompleted);
                        denied(() -> api.setProperty(PROPERTY, "next"));
                    }),
                    () -> scope(active, target, token, "next", () -> {
                        denied(() -> api.setProperty(PROPERTY, "wrong"));
                        denied(() -> api.setProperty(PROPERTY, "next"));
                    }),
                    () -> scope(active, target, token, "next", () -> {
                        denied(() -> scope(active, target, token, "next", () -> api.setProperty(PROPERTY, "next")));
                        denied(() -> api.setProperty(PROPERTY, "next"));
                    }),
                    () -> scope(active, target, token, "next", () -> offThread(() -> api.setProperty(PROPERTY, "next"))))) {
                denied(invalid);
                check(token.toDto().equals(before) && other.toDto().equals(otherBefore)
                                && detached.toDto().equals(detachedBefore) && sink.attempts == 0 && changes.count == 0,
                        "Rejected scope preserves all tokens and emits no delta or model event");
            }

            var duplicate = Token.fromDto(before);
            current.putToken(duplicate);
            denied(() -> scope(active, target, token, "next", () -> api.setProperty(PROPERTY, "next")));
            current.removeToken(duplicate.getId());

            token.removeOwner(PLAYER);
            check(!token.isOwner(PLAYER), "Native setter ownership denied");
            denied(() -> scope(active, target, token, "next", () -> api.setProperty(PROPERTY, "next")));
            token.addOwner(PLAYER);

            denied(() -> scope(active, target, token, "next", () -> {
                token.setProperty(PROPERTY, "intervening local value");
                api.setProperty(PROPERTY, "next");
            }));
            check(token.getProperty(PROPERTY).equals("intervening local value"), "Stale prior value preserved");
            token.setProperty(PROPERTY, "prior");

            denied(() -> scope(active, target, token, "next", () -> {
                StageOne.campaignReceived();
                api.setProperty(PROPERTY, "next");
            }));
            denied(() -> scope(active, target, token, "next", () -> {
                target.removeToken(token.getId());
                api.setProperty(PROPERTY, "next");
            }));
            target.putToken(token);
            denied(() -> scope(active, target, token, "next", () -> {
                active.setCampaign(new Campaign());
                api.setProperty(PROPERTY, "next");
            }));
            active.setCampaign(campaign);
            check(token.toDto().equals(before) && sink.attempts == 0 && changes.count == 0,
                    "Ambiguous, replaced and detached targets emit no approved-effect event or frame");

            var propertyExpected = before.toBuilder().putProperties(PROPERTY, "next").build();
            capture(sink, target, token, Token.Update.setProperty, PROPERTY, string("next"), false,
                    () -> scope(active, target, token, "next", () -> {
                        api.setProperty(PROPERTY, "next");
                        NativeTokenDeltas.requireCompleted();
                    }),
                    () -> check(token.toDto().equals(propertyExpected) && changes.count == 1,
                            "One exact local property event occurs before explicit-map encoding"));
            check(token.toDto().equals(propertyExpected) && changes.count == 1,
                    "Exact property effect and unrelated state preservation");

            var stateExpected = propertyExpected.toBuilder().putState(STATE,
                    TokenDto.State.newBuilder().setBoolValue(true).build()).build();
            capture(sink, target, token, Token.Update.setState, STATE, bool(true), false,
                    () -> NativeTokenDeltas.run(active, target, token, Token.Update.setState, STATE, true,
                            () -> api.setState(STATE, true)),
                    () -> check(token.toDto().equals(stateExpected) && changes.count == 2,
                            "One exact local state event before explicit-map encoding"));
            capture(sink, target, token, Token.Update.setState, STATE, bool(false), false,
                    () -> NativeTokenDeltas.run(active, target, token, Token.Update.setState, STATE, false,
                            () -> api.setState(STATE, false)),
                    () -> check(token.toDto().equals(propertyExpected) && changes.count == 3,
                            "Native false removes the marker before explicit-map encoding"));

            capture(sink, target, token, Token.Update.setProperty, PROPERTY, string("once"), false,
                    () -> denied(() -> scope(active, target, token, "once", () -> {
                        api.setProperty(PROPERTY, "once");
                        NativeTokenDeltas.requireCompleted();
                        denied(() -> api.setProperty(PROPERTY, "once"));
                        denied(NativeTokenDeltas::requireCompleted);
                    })), () -> check(changes.count == 4, "First approved change only"));
            check(token.getProperty(PROPERTY).equals("once") && changes.count == 4,
                    "Duplicate effect cannot succeed or emit a second change");

            capture(sink, target, token, Token.Update.setProperty, PROPERTY, string("reentrant"), false,
                    () -> denied(() -> scope(active, target, token, "reentrant", () -> api.setProperty(PROPERTY, "reentrant"))),
                    () -> denied(() -> api.setProperty(PROPERTY, "reentrant")));
            check(token.getProperty(PROPERTY).equals("reentrant") && changes.count == 5,
                    "Reentrant effect cannot succeed or emit a second change");

            capture(sink, target, token, Token.Update.setProperty, PROPERTY, string("partial"), true,
                    () -> denied(() -> scope(active, target, token, "partial", () -> {
                        denied(() -> api.setProperty(PROPERTY, "partial"));
                        denied(() -> api.setProperty(PROPERTY, "partial"));
                    })), () -> check(changes.count == 6, "One change precedes failed transport"));
            check(token.getProperty(PROPERTY).equals("partial") && changes.count == 6 && sink.attempts == 6,
                    "Failure after capture entry leaves an uncertain local effect with no retry");
            changes.onChange = () -> denied(() -> api.setProperty(PROPERTY, "listener"));
            try {
                denied(() -> scope(active, target, token, "listener", () -> api.setProperty(PROPERTY, "listener")));
            } finally {
                changes.onChange = null;
            }
            check(token.getProperty(PROPERTY).equals("listener") && changes.count == 7 && sink.attempts == 6,
                    "Reentrant model listener poisons scope before send, preserving the single local effect");
            capture(sink, target, token, Token.Update.setProperty, PROPERTY, string("wrong thread"), false,
                    () -> denied(() -> scope(active, target, token, "wrong thread", () -> {
                        api.setProperty(PROPERTY, "wrong thread");
                        offThread(NativeTokenDeltas::requireCompleted);
                        denied(NativeTokenDeltas::requireCompleted);
                    })), () -> check(changes.count == 8, "One approved change before off-thread completion check"));
            denied(() -> api.setProperty(PROPERTY, "after failed scope"));
            check(other.toDto().equals(otherBefore) && detached.toDto().equals(detachedBefore)
                            && NativeContext.currentZone() == current,
                    "Explicit noncurrent map updates preserve other map, detached token and selection");
        } finally {
            active.captureConnected = false;
            bus.unregister(changes);
        }
    }

    private static void scope(MapToolClient client, Zone zone, Token token, String value, Runnable callback) {
        NativeTokenDeltas.run(client, zone, token, Token.Update.setProperty, PROPERTY, value, callback);
    }

    private static void offThread(Runnable operation) {
        var failure = new AtomicReference<Throwable>();
        var thread = Thread.ofVirtual().start(() -> {
            try { operation.run(); } catch (Throwable denied) { failure.set(denied); }
        });
        try { thread.join(2000); } catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
        check(!thread.isAlive() && failure.get() instanceof IllegalStateException, "Off-EDT attempt denied");
    }

    private static void denied(Runnable operation) {
        try { operation.run(); } catch (IllegalStateException expected) { return; }
        throw new AssertionError("Expected token delta denial");
    }

    private static final class ChangeCapture {
        final Zone zone;
        final Token token;
        int count;
        Runnable onChange;

        ChangeCapture(Zone zone, Token token) {
            this.zone = zone;
            this.token = token;
        }

        @Subscribe public void tokenChanged(TokensChanged event) {
            if (event.zone() == zone && event.tokens().size() == 1 && event.tokens().getFirst() == token) {
                count++;
                if (onChange != null) onChange.run();
            }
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

    private static TokenPropertyValueDto bool(boolean value) {
        return TokenPropertyValueDto.newBuilder().setBoolValue(value).build();
    }

    private static void capture(CaptureConnection sink, Zone zone, Token token, Token.Update update,
                                String name, TokenPropertyValueDto value, boolean fail, Runnable operation, Runnable onSend) {
        var frame = Message.newBuilder().setUpdateTokenPropertyMsg(UpdateTokenPropertyMsg.newBuilder()
                .setZoneGuid(zone.getId().toString()).setTokenGuid(token.getId().toString())
                .setProperty(TokenUpdateDto.valueOf(update.name())).addValues(string(name)).addValues(value)).build();
        check(sink.expected == null, "No pending guarded frame");
        int previous = sink.attempts;
        sink.expected = frame.toByteArray();
        sink.failAfterEntry = fail;
        sink.onSend = onSend;
        try {
            operation.run();
            check(sink.expected == null && sink.attempts == previous + 1, "Exactly one matching guarded native frame");
        } finally {
            sink.expected = null;
            sink.failAfterEntry = false;
            sink.onSend = null;
        }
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

    private static final class DisposableClient extends MapToolClient implements NativeTokenDeltas.Fixture {
        private final CaptureConnection sink;
        private final boolean encoder;
        private boolean captureConnected;

        DisposableClient(String name, CaptureConnection sink, boolean encoder) throws java.security.GeneralSecurityException {
            super(new LocalPlayer(name, "fixture"), sink);
            this.sink = sink;
            this.encoder = encoder;
        }

        @Override public State getState() {
            return captureConnected || encoder && sink.expected != null ? State.Connected : super.getState();
        }

        @Override public void start() { throw new AssertionError("The disposable client cannot start"); }
    }

    private static final class CaptureConnection implements Connection {
        private byte[] expected;
        private int attempts;
        private boolean failAfterEntry;
        private Runnable onSend;

        @Override public void sendMessage(Object channel, byte[] bytes) {
            attempts++;
            check(EventQueue.isDispatchThread() && expected != null && channel == null
                    && Arrays.equals(expected, bytes), "Unexpected or mismatched native frame");
            expected = null;
            if (onSend != null) onSend.run();
            if (failAfterEntry) throw new IllegalStateException("Synthetic transport rejected after entry");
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
