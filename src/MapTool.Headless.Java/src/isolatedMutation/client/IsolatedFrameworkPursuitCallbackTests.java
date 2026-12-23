// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.util.Arrays;
import net.rptools.clientserver.ActivityListener;
import net.rptools.clientserver.simple.DisconnectHandler;
import net.rptools.clientserver.simple.MessageHandler;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.library.proto.AddOnLibraryListDto;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.ServerCommand;
import net.rptools.maptool.server.proto.ConnectionSuccessfulMsg;
import net.rptools.maptool.server.proto.Message;

import static net.rptools.maptool.headless.FrameworkPursuitFixture.*;
import static net.rptools.maptool.headless.VanillaFixture.*;

/** Rehearse all native handlers and typed envelopes before permitting an isolated host. */
public final class IsolatedFrameworkPursuitCallbackTests {
    public static void main(String[] args) throws Exception {
        IsolatedNetworkGuard.requireMode("offline");
        boolean failDelta = args.length == 1 && args[0].equals("delta-failure");
        require((args.length == 0 || failDelta) && IsolatedPreferencesFactory.isActive() && GraphicsEnvironment.isHeadless()
                && NativeContext.headless(), "Fixed offline callback rehearsal required");
        var sink = new Sink(failDelta);
        var client = new Rehearsal(sink);
        int exit = 1;
        try {
            MapTool.initializeStageOne(client);
            var empty = AddOnLibraryListDto.getDefaultInstance();
            NativeGameData.receiveHandshake(ConnectionSuccessfulMsg.newBuilder()
                    .setServerPolicyDto(client.getServerPolicy().toDto()).setAddOnLibraryListDto(empty).build());
            NativeAddOns.receiveHandshake(empty);
            EventQueue.invokeAndWait(() -> client.exercise(sink));
            System.out.println(failDelta ? "PASS synthetic framework pursuit callback partial failure"
                    : "PASS synthetic framework pursuit callbacks");
            exit = 0;
        } catch (Throwable failure) {
            failure.printStackTrace();
        } finally {
            client.close();
            System.exit(exit);
        }
    }

    private static final class Rehearsal extends MapToolClient implements NativeTokenDeltas.Fixture {
        private final FrameworkPursuitCallbacks callbacks;
        private boolean capturing;

        Rehearsal(Sink sink) throws java.security.GeneralSecurityException {
            super(new LocalPlayer(sink.getId(), "fixture"), sink);
            callbacks = new FrameworkPursuitCallbacks(this, () -> sink.sent);
        }

        // The offline encoder needs the Connected state only during capture.
        // The client never starts and the connection cannot open or report alive.
        @Override public State getState() { return capturing ? State.Connected : super.getState(); }
        @Override public void start() { throw new AssertionError("Offline client cannot start"); }
        @Override public ServerCommand getServerCommand() { return callbacks; }

        void exercise(Sink sink) {
            require(getState() == State.New && !getConnection().isAlive(), "Expected unstarted client");
            getPlayer().setRole(Player.Role.GM);
            addPlayer(getPlayer());
            setCampaign(ChaseFixture.createCampaign());
            StageOne.campaignReceived();
            NativeAdapter.selection.reconcile(this);
            NativeContext.switchMap(getCampaign().getZone(GUID.valueOf(MAP_ID)));
            var baseline = ChaseFixture.initialZone();
            assertCampaign(getCampaign().toDto(), baseline);
            callbacks.install();
            capturing = true;
            try {
                for (int step = 0; step < OPERATION_COUNT; step++) {
                    sink.limit = framesAfterStep(step + 1);
                    if (step == 1 && sink.failDelta) {
                        rejectPartialNext(sink);
                        return;
                    }
                    callbacks.execute(baseline, step, expectedZone(baseline, framesAfterStep(step)),
                            expectedZone(baseline, sink.limit));
                    require(sink.sent == sink.limit && sink.attempts == sink.sent, "Incomplete callback rehearsal");
                }
                var library = getCampaign().getZones().stream().filter(z -> z != NativeContext.currentZone())
                        .findFirst().orElseThrow();
                require(callbacks.localLibrary(library), "Unrecognized synthetic library");
                library.setVisible(true);
                try {
                    callbacks.localLibrary(library);
                    throw new AssertionError("Changed library accepted");
                } catch (IllegalStateException expected) {
                    require(sink.sent == FRAME_COUNT, "Unexpected command after library drift");
                }
            } finally {
                capturing = false;
                callbacks.uninstall();
            }
            assertCampaign(getCampaign().toDto(), expectedZone(baseline, FRAME_COUNT));
            require(getState() == State.New && !getConnection().isAlive(), "Offline rehearsal opened a connection");
        }

        private void rejectPartialNext(Sink sink) {
            var baseline = ChaseFixture.initialZone();
            var next = expectedZone(baseline, framesAfterStep(2));
            try {
                callbacks.execute(baseline, 1, expectedZone(baseline, 1), next);
                throw new AssertionError("A failed first effect completed Next");
            } catch (RuntimeException expected) {
                // The command entered capture, then failed. Native code may still
                // change the local list. No initiative delivery is established.
                require(sink.injected && sink.attempts == 2 && sink.sent == 2, "Partial effect escaped capture");
            }
            var library = getCampaign().getZones().stream().filter(z -> z != NativeContext.currentZone())
                    .findFirst().orElseThrow();
            try {
                callbacks.localLibrary(library);
                throw new AssertionError("Poisoned callback session remained eligible");
            } catch (IllegalStateException expected) {
                require(sink.attempts == 2 && !getConnection().isAlive(), "Unexpected command after synthetic failure");
            }
        }
    }

    private static final class Sink implements Connection {
        final boolean failDelta;
        int limit, sent, attempts;
        boolean injected;

        Sink(boolean failDelta) { this.failDelta = failDelta; }

        @Override public void sendMessage(Object channel, byte[] bytes) {
            attempts++;
            require(EventQueue.isDispatchThread() && channel == null && sent < limit, "Unarmed pursuit command");
            try {
                var actual = Message.parseFrom(bytes);
                require(Arrays.equals(bytes, actual.toByteArray())
                        && envelope(ChaseFixture.initialZone(), sent + 1).equals(actual), "Unexpected pursuit envelope");
                sent++;
                if (failDelta && actual.hasUpdateTokenPropertyMsg()) {
                    injected = true;
                    throw new IllegalStateException("Injected failure after exact delta capture");
                }
            } catch (com.google.protobuf.InvalidProtocolBufferException invalid) {
                throw new IllegalStateException("Invalid pursuit envelope", invalid);
            }
        }

        @Override public void open() { throw new AssertionError("Offline capture cannot open"); }
        @Override public void close() {}
        @Override public boolean isAlive() { return false; }
        @Override public String getId() { return IsolatedFixtureTransport.WRITER; }
        @Override public String getError() { return null; }
        @Override public void addMessageHandler(MessageHandler handler) {}
        @Override public void removeMessageHandler(MessageHandler handler) {}
        @Override public void addDisconnectHandler(DisconnectHandler handler) {}
        @Override public void removeDisconnectHandler(DisconnectHandler handler) {}
        @Override public void addActivityListener(ActivityListener listener) {}
        @Override public void removeActivityListener(ActivityListener listener) {}
    }
}
