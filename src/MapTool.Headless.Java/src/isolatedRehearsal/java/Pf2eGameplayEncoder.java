// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import static net.rptools.maptool.headless.Pf2eTurns.require;

import com.google.protobuf.InvalidProtocolBufferException;
import java.awt.EventQueue;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import net.rptools.clientserver.ActivityListener;
import net.rptools.clientserver.simple.DisconnectHandler;
import net.rptools.clientserver.simple.MessageHandler;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.ServerCommandClientImpl;
import net.rptools.maptool.model.ExposedAreaMetaData;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.InitiativeList;
import net.rptools.maptool.model.TextMessage;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.server.proto.InitiativeListDto;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.MessageMsg;
import net.rptools.maptool.server.proto.TextMessageDto;
import net.rptools.maptool.server.proto.TokenDto;
import net.rptools.maptool.server.proto.TokenPropertyValueDto;
import net.rptools.maptool.server.proto.TokenUpdateDto;
import net.rptools.maptool.server.proto.UpdateInitiativeMsg;
import net.rptools.maptool.server.proto.UpdateTokenPropertyMsg;

/** Stock command encoding on a separate, never-started client with a capture-only connection. */
final class Pf2eGameplayEncoder {
    private final NativeFixtureClient.Pursuit fixture;
    private final Zone zone;
    private final Capture capture = new Capture();
    private final MapToolClient encoder;
    private final ServerCommandClientImpl commands;

    Pf2eGameplayEncoder(NativeFixtureClient.Pursuit fixture, Zone zone) {
        IsolatedNetworkGuard.requireMode("offline");
        this.fixture = fixture;
        this.zone = zone;
        requireFixture();
        try {
            // Only the stock command encoder sees Connected. putToken and exposeFoW
            // also edit a local model, so give them a detached zone and arguments.
            encoder = new MapToolClient(new LocalPlayer("fixture-gameplay-encoder", "fixture"), capture) {
                @Override public State getState() { return State.Connected; }
            };
        } catch (java.security.GeneralSecurityException failure) {
            throw new IllegalStateException("Offline gameplay encoder unavailable", failure);
        }
        require(encoder.getCampaign() != fixture.getCampaign());
        encoder.getCampaign().putZone(Zone.fromDto(zone.toDto()));
        commands = (ServerCommandClientImpl) encoder.getServerCommand();
    }

    private void requireFixture() {
        require(EventQueue.isDispatchThread() && "pf2e-pursuit".equals(System.getProperty("isolated.fixture.profile"))
                && MapTool.getClient() == fixture && MapTool.getServer() == null && fixture.attempts().isEmpty()
                && fixture.getState() == MapToolClient.State.New && !fixture.getConnection().isAlive()
                && fixture.getCampaign().getZone(zone.getId()) == zone && !fixture.getServerPolicy().isUseIndividualFOW());
    }

    private Message encode(Message expected, Runnable command) {
        requireFixture();
        require(!encoder.getConnection().isAlive() && capture.getId().equals(encoder.getConnection().getId())
                && encoder.getServerCommand() == commands
                && encoder.getCampaign() != fixture.getCampaign() && encoder.getCampaign().getZone(zone.getId()) != zone);
        var received = capture.verify(expected, command);
        requireFixture();
        return received;
    }

    Message put(Token actor, TokenDto moved) {
        require(zone.getToken(actor.getId()) == actor && moved.equals(actor.toDto()));
        return encode(NativeMoveToken.envelope(zone.getId().toString(), moved),
                () -> commands.putToken(zone.getId(), actor.clone()));
    }

    void fog(Token actor, Pf2eFog.Plan plan) {
        var map = zone.getId();
        var exposure = actor.getExposedAreaGUID();
        var tokens = Set.of(actor.getId());
        var frames = plan.frames();
        require(zone.getToken(actor.getId()) == actor && frames.size() == 3);
        for (int i = 0; i < frames.size(); i++)
            Pf2eFogReceiver.checkTarget(frames.get(i), i, map, actor.getId(), exposure);
        // FogUtil adds last-path history before the first exposure. With shared
        // fog the final sight exposure leaves that history unchanged.
        var history = new ExposedAreaMetaData(zone.getExposedAreaMetaData().get(exposure).getExposedAreaHistory());
        encode(frames.get(0), () -> commands.exposeFoW(map, plan.exposureArea(0), tokens));
        encode(frames.get(1), () -> commands.updateExposedAreaMeta(map, exposure, history));
        encode(frames.get(2), () -> commands.exposeFoW(map, plan.exposureArea(1), tokens));
    }

    void chat(TextMessage message) {
        // Pf2ePursuit already checked the exact reviewed recipient, source and body.
        var text = TextMessageDto.newBuilder().setChannel(message.getChannel())
                .setSource(fixture.getPlayer().getName()).setMessage(message.getMessage());
        encode(Message.newBuilder().setMessageMsg(MessageMsg.newBuilder().setMessage(text)).build(),
                () -> commands.message(message));
    }

    Message delta(GUID map, GUID id, Token.Update update, List<TokenPropertyValueDto> values) {
        // The ordered typed values and explicit map were checked against the
        // precomputed effect, including both linked PC targets on other maps.
        var change = UpdateTokenPropertyMsg.newBuilder().setTokenGuid(id.toString()).setZoneGuid(map.toString())
                .setProperty(TokenUpdateDto.valueOf(update.name())).addAllValues(values);
        return encode(Message.newBuilder().setUpdateTokenPropertyMsg(change).build(),
                () -> commands.updateTokenProperty(map, id, update, values));
    }

    Message initiative(InitiativeList list, InitiativeListDto next) {
        return encode(Message.newBuilder().setUpdateInitiativeMsg(UpdateInitiativeMsg.newBuilder().setList(next)).build(),
                () -> commands.updateInitiative(list, null));
    }

    int count() { return capture.count; }

    static int expectedCount(int completedSteps) {
        require(completedSteps >= 0 && completedSteps <= 20);
        int frames = 0;
        for (int step = 0; step < completedSteps; step++) {
            if (step % 2 == 0) frames += 1 + (step % 10 == 2 ? 3 : 0);
            else frames += 2 + (step % 10 == 1 ? 15 : 9) + 1;
        }
        return frames;
    }

    /** One synchronous, exact envelope per call. Return only the decoded stock bytes. */
    static final class Capture implements Connection {
        private volatile int count;
        private int totalBytes;
        private Message pending;
        private Message decoded;
        private Thread owner;
        private boolean failed;

        synchronized Message verify(Message expected, Runnable command) {
            require(!failed && pending == null && owner == null && count < 148);
            failed = true;
            int limit = expected.hasPutTokenMsg() ? 1 << 20
                    : expected.hasExposeFowMsg() || expected.hasUpdateExposedAreaMetaMsg() ? 4 << 20 : 4096;
            int size = expected.getSerializedSize();
            require(size > 0 && size <= limit && totalBytes + size <= (32 << 20));
            owner = Thread.currentThread();
            pending = expected;
            try {
                command.run();
                require(pending == null && decoded != null && owner == Thread.currentThread());
                totalBytes += size;
                count++;
                failed = false;
                return decoded;
            } finally {
                pending = null;
                decoded = null;
                owner = null;
            }
        }

        @Override public synchronized void sendMessage(Object channel, byte[] bytes) {
            var expected = pending;
            var caller = owner;
            owner = null;
            failed = true;
            require(channel == null && expected != null && caller == Thread.currentThread() && bytes != null
                    && bytes.length == expected.getSerializedSize() && Arrays.equals(expected.toByteArray(), bytes));
            try {
                decoded = Message.parseFrom(bytes);
                require(expected.equals(decoded));
            } catch (InvalidProtocolBufferException failure) {
                throw new IllegalStateException("Invalid offline gameplay frame");
            }
            pending = null;
            owner = caller;
        }

        @Override public void open() { throw new IllegalStateException("Capture connection cannot open"); }
        @Override public void close() {}
        @Override public boolean isAlive() { return false; }
        @Override public String getId() { return "fixture-gameplay-encoder"; }
        @Override public String getError() { return null; }
        @Override public void addMessageHandler(MessageHandler handler) {}
        @Override public void removeMessageHandler(MessageHandler handler) {}
        @Override public void addDisconnectHandler(DisconnectHandler handler) {}
        @Override public void removeDisconnectHandler(DisconnectHandler handler) {}
        @Override public void addActivityListener(ActivityListener listener) {}
        @Override public void removeActivityListener(ActivityListener listener) {}
    }
}
