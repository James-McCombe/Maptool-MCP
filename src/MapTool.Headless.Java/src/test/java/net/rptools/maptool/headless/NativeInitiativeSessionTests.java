// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.StringValue;
import java.awt.EventQueue;
import java.awt.Window;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.InitiativeList;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.ServerCommand;
import net.rptools.maptool.server.proto.*;

/** Native event reconciliation and the session approval coordinator with scripted, socket-free frames. */
public final class NativeInitiativeSessionTests {
    private static final String PLAYER = "initiative-session-fixture";

    public static void main(String[] args) {
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(65_000); }
            catch (InterruptedException ignored) { return; }
            Runtime.getRuntime().halt(2);
        });
        int exit = 1;
        try {
            if (args.length == 0) {
                NativeInitiativeAdvanceTests.run();
                var session = new Session();
                session.denialsAndStaleApproval();
                session.cancelBeforeDispatch();
                var advanced = session.delayedVerification();
                session.ambiguousVerification(advanced);
                System.out.println("PASS synthetic native initiative approval, transport and reconciliation");
                session.close();
            } else if (args.length == 1 && args[0].equals("disconnect")) {
                var session = new Session();
                session.disconnectDuringVerification();
                System.out.println("PASS synthetic native initiative disconnect after possible dispatch");
                session.close();
            } else throw new IllegalArgumentException("Unknown initiative test scenario");
            exit = 0;
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
        } finally {
            System.exit(exit);
        }
    }

    private static final class Session {
        final ScriptedTransport transport = new ScriptedTransport();
        final Fixture client = new Fixture(transport);
        final StringWriter events = new StringWriter();
        final GUID mapId;
        final GUID otherId;
        final ZoneDto baseline;
        final ZoneDto other;
        final CampaignPropertiesDto properties;
        final NativeMutation coordinator;

        Session() throws Exception {
            MapTool.initializeStageOne(client);
            NativeGameData.receiveHandshake(ConnectionSuccessfulMsg.newBuilder()
                    .setServerPolicyDto(client.getServerPolicy().toDto()).build());
            var fixture = onEdt(() -> {
                client.getPlayer().setRole(Player.Role.GM);
                client.addPlayer(client.getPlayer());
                var campaign = new Campaign();
                campaign.setInitiativePanelButtonsDisabled(false);
                var target = map(campaign, "Synthetic initiative map");
                var a = NativeSpatialTests.token(target, null, 4, 8);
                var b = NativeSpatialTests.token(target, null, 6, 10);
                var c = NativeSpatialTests.token(target, null, 15, 20);
                var list = InitiativeListDto.newBuilder().setZoneId(target.getId().toString())
                        .setCurrent(0).setRound(3).setHideNpc(true)
                        .addTokens(TokenInitiativeDto.newBuilder().setTokenId(a.getId().toString())
                                .setState(StringValue.of("19")))
                        .addTokens(TokenInitiativeDto.newBuilder().setTokenId(b.getId().toString())
                                .setState(StringValue.of("16")))
                        .addTokens(TokenInitiativeDto.newBuilder().setTokenId(c.getId().toString())
                                .setHolding(true).setState(StringValue.of("held"))).build();
                var raw = target.toDto().toBuilder().setInitiative(list).build();
                var unrelated = map(campaign, "Synthetic other map").toDto();
                var dto = campaign.toDto().toBuilder().clearZones().addZones(raw).addZones(unrelated).build();
                transport.deliver(client, Message.newBuilder().setSetCampaignMsg(
                        SetCampaignMsg.newBuilder().setCampaign(dto)).build());
                return dto;
            });
            baseline = fixture.getZones(0);
            other = fixture.getZones(1);
            mapId = GUID.valueOf(baseline.getId());
            otherId = GUID.valueOf(other.getId());
            properties = fixture.getProperties();
            // Mark only synthetic lifecycle readiness. The transport has no socket implementation.
            setField(NativeAdapter.class, null, "protocol", new PrintWriter(events, true));
            setField(NativeAdapter.class, null, "ready", true);
            setField(client.getConnection().getClass(), client.getConnection(), "opened", true);
            coordinator = onEdt(() -> {
                NativeAdapter.selection.switchTo(client.getCampaign().getZone(mapId));
                check(Window.getWindows().length == 0 && StageOne.failure.get() == null,
                        "fixture uses healthy passive runtime without a desktop");
                check(NativeAdapter.pathPreviewAvailable(client) && NativeEvents.mutationPolicyAvailable(),
                        "production GM session guard and policy are available");
                check(client.getCampaign().getZone(mapId).getInitiativeList().toDto().equals(baseline.getInitiative()),
                        "synthetic native list installed");
                return NativeMutation.forClient(client);
            });
        }

        void denialsAndStaleApproval() throws Exception {
            onEdt(() -> {
                try {
                    NativeInitiativeAdvance.operation(mapId, false, transport::capture);
                    throw new AssertionError("Unknown framework eligibility accepted");
                } catch (IllegalArgumentException expected) { }
                return null;
            });
            transport.none();

            var disabled = properties.toBuilder().setInitiativePanelButtonsDisabled(true).build();
            policy(disabled);
            rejected(onEdt(() -> coordinator.prepare(mapId, operation())));
            transport.none();
            policy(properties);

            // Unknown campaign properties cannot authorize a write, even though the observer
            // can still work with native defaults.
            transport.deliver(client, Message.newBuilder().setUpdateCampaignMsg(
                    UpdateCampaignMsg.getDefaultInstance()).build());
            rejected(onEdt(() -> coordinator.prepare(mapId, operation())));
            transport.none();
            policy(properties);

            var denied = prepare(baseline);
            var result = result(onEdt(() -> coordinator.approve(new NativeMutation.Approval(denied, false))));
            check(result.outcome() == NativeMutation.Outcome.UNSENT && result.reason() == NativeMutation.Reason.DENIED,
                    "human denial sent no command");
            transport.none();

            var changed = prepare(baseline);
            policy(disabled);
            // Return to the original policy before approval to exercise epoch invalidation.
            policy(properties);
            var approval = approve(changed);
            if (!approval.isDone()) replyToRead(baseline);
            check(result(approval).outcome() == NativeMutation.Outcome.UNSENT, "restored policy invalidated approval");
            transport.none();

            var changedDuringRead = approve(prepare(baseline));
            transport.expectRead(mapId);
            policy(disabled);
            check(result(changedDuringRead).outcome() == NativeMutation.Outcome.UNSENT,
                    "disabled initiative panel invalidated an approved recheck");
            receive(baseline); // drain the response that was already in flight
            onEdt(() -> {
                check(!NativeEvents.synchronizing(), "policy-invalidated read drained");
                return null;
            });
            policy(properties);
            transport.none();

            var stale = prepare(baseline);
            var changedList = baseline.getInitiative().toBuilder()
                    .setTokens(1, baseline.getInitiative().getTokens(1).toBuilder().setState(StringValue.of("changed"))).build();
            var pending = approve(stale);
            replyToRead(baseline.toBuilder().setInitiative(changedList).build());
            var outcome = result(pending);
            check(outcome.outcome() == NativeMutation.Outcome.UNSENT && outcome.reason() == NativeMutation.Reason.STALE,
                    "changed authoritative initiative rejected before dispatch");
            check(outcome.activityCursorReset() && transport.writes.get() == 0, "stale recheck reconciled without writes");
            transport.none();
        }

        void cancelBeforeDispatch() throws Exception {
            var proposal = prepare(baseline);
            var completion = approve(proposal);
            transport.expectRead(mapId);
            var outcome = onEdt(() -> {
                check(NativeEvents.synchronizing(), "approval refresh still outstanding");
                coordinator.cancel();
                check(NativeEvents.synchronizing(), "cancelled read remains reserved for draining");
                return coordinator.lastResult();
            });
            check(outcome.equals(result(completion)) && outcome.outcome() == NativeMutation.Outcome.UNSENT
                    && outcome.reason() == NativeMutation.Reason.CANCELLED, "pre-dispatch cancellation retained");
            receive(baseline);
            onEdt(() -> {
                check(!NativeEvents.synchronizing() && !coordinator.frozen(), "cancelled read drained normally");
                return null;
            });
            check(transport.writes.get() == 0, "cancel did not transmit initiative");
            check(result(approve(proposal)).reason() == NativeMutation.Reason.REJECTED_APPROVAL, "cancelled approval cannot replay");
            transport.none();
        }

        ZoneDto delayedVerification() throws Exception {
            var cursor = onEdt(() -> NativeActivity.cursor(client.getCampaign(), client.getCampaign().getZone(mapId)));
            var proposal = prepare(baseline);
            // Token.fromDto (1.18.9) defaults the three absent note/name wrappers to empty
            // strings, which Token.toDto serializes as present empty wrappers. Confirm this
            // exact native normalization, then compare all fields across each replacement.
            var nativeBefore = onEdt(() -> tokenStateById(client.getCampaign().getZone(mapId).toDto().getTokensList()));
            var expectedNative = tokenStateById(baseline.getTokensList().stream().map(token -> {
                check(!token.hasGmName() && !token.hasGmNotes() && !token.hasNotes(), "fixture starts with absent wrappers");
                var empty = StringValue.of("");
                return token.toBuilder().setGmName(empty).setGmNotes(empty).setNotes(empty).build();
            }).toList());
            check(nativeBefore.equals(expectedNative), "initial native model contains exact normalized wire token DTOs");
            var expected = baseline.getInitiative().toBuilder().setCurrent(1).build();
            check(proposal.expected().equals(baseline.getInitiative().toByteString())
                    && proposal.proposed().equals(expected.toByteString()), "exact expected and proposed list bound to approval");
            var outcome = approve(proposal);
            replyToRead(baseline);
            var sent = transport.expectWrite(expected);
            transport.expectRead(mapId);
            check(transport.writes.get() == 1 && !outcome.isDone(), "send alone cannot establish success");
            onEdt(() -> {
                check(NativeEvents.synchronizing(), "verification read outstanding");
                checkNativeTokens(nativeBefore, client.getCampaign().getZone(mapId).toDto().getTokensList());
                // The pinned server converts the incoming list to a native model. Exercise that
                // representation independently before letting the fixture deliver any result.
                var nativeList = InitiativeList.fromDto(sent.getUpdateInitiativeMsg().getList());
                nativeList.setZone(client.getCampaign().getZone(mapId));
                check(nativeList.toDto().equals(expected), "captured initiative survives native model conversion");
                coordinator.cancel(); // cancellation after possible dispatch must not interrupt verification
                check(!outcome.isDone(), "post-dispatch cancellation kept native verification alive");
                return null;
            });
            // Invoke the pinned heartbeat task itself, outside the EDT as the native scheduler
            // would. No actual session startup or scheduler interval is needed for this proof.
            var heartbeatClass = Class.forName(MapToolClient.class.getName() + "$HeartBeatTask");
            var heartbeatConstructor = heartbeatClass.getDeclaredConstructor(ServerCommand.class, String.class);
            heartbeatConstructor.setAccessible(true);
            ((Runnable) heartbeatConstructor.newInstance(client.getServerCommand(), PLAYER)).run();
            transport.expectHeartbeat();
            check(events.toString().contains("\"event\":\"heartbeat\""), "adapter heartbeat delivered during native refresh");
            check(result(approve(proposal)).reason() == NativeMutation.Reason.REJECTED_APPROVAL,
                    "consumed approval cannot send another command");
            receive(other);
            onEdt(() -> {
                check(!outcome.isDone() && NativeEvents.synchronizing(), "other map replacement cannot verify target list");
                return null;
            });

            // A pinned host can snapshot before it applies the queued update. Keep verifying and
            // retry only GetZone when a read still returns the exact original list.
            receive(baseline);
            transport.expectRead(mapId);
            transport.deliver(client, sent); // synthetic server self-broadcast, not a verification reply
            onEdt(() -> {
                check(!outcome.isDone() && NativeEvents.synchronizing(), "initiative broadcast cannot complete verification");
                return null;
            });
            var authoritative = baseline.toBuilder().setInitiative(expected).build();
            check(authoritative.getTokensList().equals(baseline.getTokensList()),
                    "scripted authoritative wire preserves every original token field and order");
            receive(authoritative);
            var verified = result(outcome);
            check(verified.outcome() == NativeMutation.Outcome.VERIFIED && verified.activityCursorReset(),
                    "delayed matching map verified with cursor reset");
            onEdt(() -> {
                var map = client.getCampaign().getZone(mapId);
                check(map.getInitiativeList().toDto().equals(expected), "authoritative native model reconciled");
                checkNativeTokens(nativeBefore, map.toDto().getTokensList());
                check(client.getCampaign().getZone(otherId).toDto().getInitiative().equals(other.getInitiative()),
                        "other map initiative preserved");
                check(!NativeActivity.cursor(client.getCampaign(), map).equals(cursor), "native map history cursor replaced");
                check(NativeAdapter.selection.currentZone() == map, "selection reconciled to authoritative map");
                check(!NativeEvents.synchronizing() && !coordinator.frozen(), "clean result releases the coordinator");
                return null;
            });
            check(transport.writes.get() == 1, "one initiative write across delayed verification");
            transport.none();
            return authoritative;
        }

        void ambiguousVerification(ZoneDto current) throws Exception {
            var proposal = prepare(current);
            var outcome = approve(proposal);
            replyToRead(current);
            // The next write is explicitly scripted too. Only the response is ambiguous.
            var expected = InitiativeListDto.parseFrom(proposal.proposed());
            transport.expectWrite(expected);
            transport.expectRead(mapId);
            var authoritative = current.toBuilder().setInitiative(expected).build();
            onEdt(() -> {
                // Queue both same-map candidates before either is applied; the pinned protocol
                // has no read identifier to distinguish which of these was the actual reply.
                receive(authoritative);
                receive(current);
                return null;
            });
            assertUncertain(result(outcome));
            check(transport.writes.get() == 2, "ambiguity caused no automatic write or restoration");
            transport.none();
        }

        void disconnectDuringVerification() throws Exception {
            var proposal = prepare(baseline);
            var outcome = approve(proposal);
            replyToRead(baseline);
            transport.expectWrite(baseline.getInitiative().toBuilder().setCurrent(1).build());
            transport.expectRead(mapId);
            onEdt(() -> {
                transport.alive.set(false);
                StageOne.fail("Synthetic transport disconnected");
                return null;
            });
            assertUncertain(result(outcome));
            check(transport.writes.get() == 1 && !client.getConnection().isAlive(),
                    "disconnect did not retry or restore the possible write");
            transport.none();
        }

        private void assertUncertain(NativeMutation.Result result) throws Exception {
            check(result.outcome() == NativeMutation.Outcome.UNCERTAIN && result.activityCursorReset(),
                    "possible dispatch with untrusted verification is uncertain");
            onEdt(() -> {
                check(coordinator.frozen() && coordinator.lastResult().equals(result), "uncertain outcome freezes native coordinator");
                check(StageOne.failure.get() != null && !NativeEvents.synchronizing(), "failed native refresh is drained");
                return null;
            });
            rejected(onEdt(() -> coordinator.prepare(mapId, operation())));
        }

        private NativeMutation.Operation operation() {
            return NativeInitiativeAdvance.operation(mapId, true, transport::capture);
        }

        private NativeMutation.Proposal prepare(ZoneDto snapshot) throws Exception {
            var preparation = onEdt(() -> coordinator.prepare(mapId, operation()));
            replyToRead(snapshot);
            return result(preparation);
        }

        private CompletableFuture<NativeMutation.Result> approve(NativeMutation.Proposal proposal) throws Exception {
            return onEdt(() -> coordinator.approve(new NativeMutation.Approval(proposal, true)));
        }

        private void replyToRead(ZoneDto snapshot) throws Exception {
            transport.expectRead(mapId);
            receive(snapshot);
        }

        private void receive(ZoneDto raw) {
            transport.deliver(client, Message.newBuilder().setPutZoneMsg(PutZoneMsg.newBuilder().setZone(raw)).build());
        }

        private void policy(CampaignPropertiesDto value) throws Exception {
            transport.deliver(client, Message.newBuilder().setUpdateCampaignMsg(
                    UpdateCampaignMsg.newBuilder().setProperties(value)).build());
            onEdt(() -> null); // wait for the policy event before attempting the operation
        }

        void close() throws Exception {
            onEdt(() -> {
                coordinator.close();
                transport.alive.set(false);
                check(!client.getConnection().isAlive() && Window.getWindows().length == 0, "synthetic session closed");
                return null;
            });
            setField(NativeAdapter.class, null, "ready", false);
        }
    }

    private static final class Fixture extends MapToolClient {
        private final ScriptedTransport transport;
        private final ServerCommand commands;

        Fixture(ScriptedTransport transport) throws Exception {
            super(new LocalPlayer(PLAYER, "fixture"), transport.connection());
            this.transport = transport;
            commands = (ServerCommand) Proxy.newProxyInstance(ServerCommand.class.getClassLoader(), new Class<?>[]{ServerCommand.class},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "getZone" -> transport.capture(Message.newBuilder().setGetZoneMsg(
                                    GetZoneMsg.newBuilder().setZoneGuid(args[0].toString())).build());
                            case "heartbeat" -> transport.capture(Message.newBuilder().setHeartbeatMsg(
                                    HeartbeatMsg.newBuilder().setData(args[0].toString())).build());
                            default -> throw new AssertionError("Unexpected fixture server command " + method.getName());
                        }
                        return null;
                    });
        }

        @Override public ServerCommand getServerCommand() { return commands; }
        @Override public State getState() { return transport.alive.get() ? State.Connected : State.Closed; }
    }

    /** Only the explicitly scripted read, heartbeat and initiative frames can enter this transport. */
    private static final class ScriptedTransport {
        final AtomicBoolean alive = new AtomicBoolean(true);
        final AtomicInteger writes = new AtomicInteger();
        final LinkedBlockingQueue<Message> outgoing = new LinkedBlockingQueue<>();

        Connection connection() {
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getId" -> PLAYER;
                        case "isAlive" -> alive.get();
                        case "close" -> { alive.set(false); yield null; }
                        case "getError", "addMessageHandler", "removeMessageHandler", "addDisconnectHandler",
                                "removeDisconnectHandler", "addActivityListener", "removeActivityListener" -> null;
                        default -> throw new AssertionError("Unexpected real transport action " + method.getName());
                    });
        }

        void capture(Message message) {
            check(alive.get(), "scripted transport alive at send");
            switch (message.getMessageTypeCase()) {
                case GET_ZONE_MSG, HEARTBEAT_MSG -> { }
                case UPDATE_INITIATIVE_MSG -> writes.incrementAndGet();
                default -> throw new AssertionError("Unexpected outbound message " + message.getMessageTypeCase());
            }
            outgoing.add(wire(message));
        }

        void deliver(Fixture client, Message message) { NativeEvents.enqueue(client, wire(message)); }

        void expectRead(GUID mapId) throws InterruptedException {
            check(take().equals(Message.newBuilder().setGetZoneMsg(
                    GetZoneMsg.newBuilder().setZoneGuid(mapId.toString())).build()), "exact target-map read");
        }

        void expectHeartbeat() throws InterruptedException {
            check(take().equals(Message.newBuilder().setHeartbeatMsg(
                    HeartbeatMsg.newBuilder().setData(PLAYER)).build()), "heartbeat can pass during refresh");
        }

        Message expectWrite(InitiativeListDto expected) throws InterruptedException {
            var message = take();
            check(message.equals(Message.newBuilder().setUpdateInitiativeMsg(
                    UpdateInitiativeMsg.newBuilder().setList(expected)).build()),
                    "only full native initiative list is transmitted, preserving all other fields");
            return message;
        }

        void none() { check(outgoing.isEmpty(), "no other outbound frames"); }

        private Message take() throws InterruptedException {
            var message = outgoing.poll(3, TimeUnit.SECONDS);
            check(message != null, "expected outbound native frame");
            return message;
        }

        private static Message wire(Message message) {
            try { return Message.parseFrom(message.toByteArray()); }
            catch (com.google.protobuf.InvalidProtocolBufferException error) { throw new AssertionError(error); }
        }
    }

    private static Zone map(Campaign campaign, String name) {
        var map = new Zone();
        map.setName(name);
        map.setGrid(new SquareGrid());
        map.setBackgroundPaint(new DrawableColorPaint(0));
        campaign.putZone(map);
        return map;
    }

    private static Map<String, TokenDto> tokenStateById(List<TokenDto> tokens) {
        // Zone stores tokens by ID; token list ordering in Zone.toDto is not model state.
        return tokens.stream().collect(Collectors.toMap(TokenDto::getId, Function.identity()));
    }

    private static void checkNativeTokens(Map<String, TokenDto> before, List<TokenDto> afterTokens) {
        check(before.equals(tokenStateById(afterTokens)), "native full token DTOs preserved by ID");
    }

    private static void setField(Class<?> owner, Object instance, String fieldName, Object value) throws Exception {
        var field = owner.getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(instance, value);
    }

    private static <T> T onEdt(Callable<T> work) throws Exception {
        var task = new FutureTask<>(work);
        EventQueue.invokeAndWait(task);
        return task.get();
    }

    private static <T> T result(CompletableFuture<T> pending) throws Exception { return pending.get(5, TimeUnit.SECONDS); }

    private static void rejected(CompletableFuture<?> pending) throws Exception {
        try {
            result(pending);
            throw new AssertionError("Invalid initiative preparation completed successfully");
        } catch (ExecutionException expected) {
            check(expected.getCause() instanceof IllegalStateException, "preparation rejected by coordinator");
        }
    }

    private static void check(boolean condition, String failure) {
        if (!condition) throw new AssertionError(failure);
    }
}
