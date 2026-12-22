// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.ByteString;
import com.google.protobuf.StringValue;
import com.google.protobuf.UnknownFieldSet;
import java.awt.EventQueue;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.geom.Area;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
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
import net.rptools.maptool.client.walker.WalkerMetric;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.Mapper;
import net.rptools.maptool.server.ServerCommand;
import net.rptools.maptool.server.ServerPolicy;
import net.rptools.maptool.server.proto.*;
import net.rptools.maptool.server.proto.drawing.IntPointDto;
import static net.rptools.maptool.headless.NativeSpatialTests.check;
import static net.rptools.maptool.headless.NativeSpatialTests.token;
import static net.rptools.maptool.headless.NativeSpatialTests.zone;

/** Offline movement proof with actual native path worker, approval and event reconciliation. */
public final class NativeMovementSessionTests {
    private static final String PLAYER = "movement-session-fixture";

    public static void main(String[] args) {
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(65_000); }
            catch (InterruptedException ignored) { return; }
            Runtime.getRuntime().halt(2);
        });
        int exit = 1;
        try {
            if (args.length != 1) throw new IllegalArgumentException("Expected a movement test scenario");
            switch (args[0]) {
                case "move" -> {
                    var session = new Session();
                    NativeMoveTokenTests.run();
                    session.denialsAndStaleApproval();
                    session.staleWorker(false);
                    session.staleWorker(true);
                    session.cancelBeforeDispatch();
                    var advanced = session.delayedVerification();
                    var detour = session.detour(advanced);
                    session.partialVerification(detour);
                    session.close();
                    System.out.println("PASS synthetic native movement route, approval, transport and reconciliation");
                }
                case "disconnect" -> {
                    var session = new Session();
                    session.disconnectDuringVerification();
                    session.close();
                    System.out.println("PASS synthetic native movement disconnect after possible dispatch");
                }
                default -> throw new IllegalArgumentException("Unknown movement test scenario");
            }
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
        final GUID tokenId;
        final ZoneDto baseline;
        final ZoneDto other;
        final CampaignPropertiesDto properties;
        final ServerPolicyDto policy;
        final NativeMutation coordinator;

        Session() throws Exception {
            MapTool.initializeStageOne(client);
            var serverPolicy = new ServerPolicy();
            serverPolicy.setMovementMetric(WalkerMetric.NO_DIAGONALS);
            serverPolicy.setUsingAstarPathfinding(true);
            serverPolicy.setVblBlocksMove(false);
            client.setServerPolicy(serverPolicy);
            policy = serverPolicy.toDto().toBuilder().setIsMovementLocked(false)
                    .setIsAutoRevealOnMovement(false).build();
            client.setServerPolicy(ServerPolicy.fromDto(policy));
            NativeGameData.receiveHandshake(ConnectionSuccessfulMsg.newBuilder().setServerPolicyDto(policy).build());
            var fixture = onEdt(() -> {
                client.getPlayer().setRole(Player.Role.GM);
                client.addPlayer(client.getPlayer());
                var campaign = new Campaign();
                var target = zone(campaign, new SquareGrid());
                target.setName("Synthetic movement map");
                target.setHasFog(false);
                var actor = token(target, "Medium", 7, -9);
                token(target, "Medium", 507, 491);
                var remote = zone(campaign, new SquareGrid());
                remote.setName("Synthetic other map");
                token(remote, "Medium", -93, -59);
                var rawActor = actor.toDto().toBuilder()
                        .setLabel(StringValue.of("Fixture label")).setNotes(StringValue.of("Fixture notes"))
                        .setGmName(StringValue.of("Fixture GM name")).setGmNotes(StringValue.of("Fixture GM notes"))
                        .putSpeech("headless-fixture", "Fixture speech")
                        .setLastX(-43).setLastY(-9)
                        .setLastPath(path(List.of(point(-1, 0), point(0, 0))))
                        .build();
                var raw = replaceToken(target.toDto(), rawActor);
                var dto = campaign.toDto().toBuilder().clearZones().addZones(raw).addZones(remote.toDto())
                        .setProperties(campaign.toDto().getProperties().toBuilder().setInitiativeMovementLock(false))
                        .build();
                transport.deliver(client, Message.newBuilder().setSetCampaignMsg(
                        SetCampaignMsg.newBuilder().setCampaign(dto)).build());
                return List.of(target.getId(), remote.getId(), actor.getId());
            });
            mapId = fixture.get(0);
            otherId = fixture.get(1);
            tokenId = fixture.get(2);
            // Mark only synthetic lifecycle readiness. The transport cannot open a socket.
            setField(NativeAdapter.class, null, "protocol", new PrintWriter(events, true));
            setField(NativeAdapter.class, null, "ready", true);
            setField(client.getConnection().getClass(), client.getConnection(), "opened", true);
            baseline = onEdt(() -> client.getCampaign().getZone(mapId).toDto());
            other = onEdt(() -> client.getCampaign().getZone(otherId).toDto());
            properties = onEdt(() -> client.getCampaign().toDto().getProperties());
            coordinator = onEdt(() -> {
                NativeAdapter.selection.switchTo(client.getCampaign().getZone(mapId));
                check(Window.getWindows().length == 0 && StageOne.failure.get() == null,
                        "fixture uses healthy passive runtime without a desktop");
                check(NativeAdapter.pathPreviewAvailable(client) && NativeEvents.mutationPolicyAvailable(),
                        "production GM session guard and policy available");
                var actor = actor(baseline);
                check(actor.getLastX() == -43 && actor.getLastY() == -9
                        && actor.getLastPath().equals(path(List.of(point(-1, 0), point(0, 0))))
                        && actor.getGmNotes().getValue().equals("Fixture GM notes"), "fixture starts with prior history and notes");
                check(Token.fromDto(actor).toDto().equals(actor), "authoritative target token is canonical and lossless");
                return NativeMutation.forClient(client);
            });
        }

        void denialsAndStaleApproval() throws Exception {
            onEdt(() -> {
                try {
                    NativeTokenMovement.operation(client, mapId, tokenId, 2, 0, false, transport::capture);
                    throw new AssertionError("Unknown framework eligibility accepted");
                } catch (IllegalArgumentException expected) { }
                return null;
            });
            transport.none();

            updatePolicy(policy.toBuilder().setUsingAstarPathfinding(false).build());
            rejected(onEdt(() -> coordinator.prepare(mapId, operation(2, 0))));
            updatePolicy(policy);
            transport.none();

            transport.deliver(client, Message.newBuilder().setUpdateCampaignMsg(UpdateCampaignMsg.getDefaultInstance()).build());
            onEdt(() -> null);
            rejected(onEdt(() -> coordinator.prepare(mapId, operation(2, 0))));
            transport.none();
            transport.deliver(client, Message.newBuilder().setUpdateCampaignMsg(
                    UpdateCampaignMsg.newBuilder().setProperties(properties)).build());
            onEdt(() -> null);

            rejectRead(baseline.toBuilder().setHasFog(true).build(), 2, 0);
            // Pinned Token.fromDto normalizes absent wrappers; a full-token write must reject
            // that lossy raw DTO instead of silently replacing the absent fields with empties.
            var lossy = replaceToken(baseline, actor(baseline).toBuilder().clearGmName().clearGmNotes().clearNotes().build());
            rejectRead(lossy, 2, 0);
            var oversized = replaceToken(baseline, actor(baseline).toBuilder().putProperties("LargeFixture", "x".repeat(1_048_576)).build());
            rejectRead(oversized, 2, 0);
            var tooMany = baseline.toBuilder();
            var sibling = baseline.getTokensList().stream().filter(value -> !value.getId().equals(tokenId.toString())).findFirst().orElseThrow();
            while (tooMany.getTokensCount() < 129) {
                tooMany.addTokens(sibling.toBuilder().setId(new GUID().toString()).setExposedAreaGuid(new GUID().toString())
                        .setName("Synthetic bound token " + tooMany.getTokensCount()));
            }
            var crowded = tooMany.build();
            check(tokens(crowded).size() == 129 && crowded.getSerializedSize() < 16 * 1_048_576, "token limit fixture has 129 distinct IDs below the byte limit");
            rejectBound(crowded, "Movement map exceeds token limit");

            // The opaque field exceeds the raw map budget without enlarging the canonical
            // target token or filling the active model with unrelated token contents.
            var padding = UnknownFieldSet.Field.newBuilder().addLengthDelimited(ByteString.copyFrom(new byte[16 * 1_048_576])).build();
            var hugeMap = baseline.toBuilder().mergeUnknownFields(UnknownFieldSet.newBuilder().addField(50_000, padding).build()).build();
            check(hugeMap.getSerializedSize() > 16 * 1_048_576 && actor(hugeMap).equals(actor(baseline)),
                    "map size fixture exceeds only the raw byte limit");
            rejectBound(hugeMap, "Movement map exceeds snapshot limit");

            var large = onEdt(() -> {
                var actor = Token.fromDto(actor(baseline));
                var grid = client.getCampaign().getZone(mapId).getGrid();
                actor.setFootprint(grid, grid.getFootprints().stream().filter(footprint -> footprint.getName().equals("Large")).findFirst().orElseThrow());
                return actor.toDto();
            });
            rejectRead(replaceToken(baseline, large), 2, 0);
            // The goal's footprint intersects an MBL mask and no complete route exists.
            var blocked = baseline.toBuilder().setTopologyTerrain(Mapper.map(new Area(new Rectangle(107, -9, 50, 50)))).build();
            rejectRead(blocked, 2, 0);
            // The route is successful but the complete ordered path exceeds the preview's
            // detail cap. Movement cannot send a shortened history.
            rejectRead(baseline, 256, 0);
            var unchanged = onEdt(() -> coordinator.prepare(mapId, operation(0, 0)));
            replyToRead(baseline);
            rejected(unchanged);
            check(onEdt(coordinator::lastResult).reason() == NativeMutation.Reason.NO_CHANGE, "same-cell move creates no approval or history update");
            transport.none();

            var denied = prepare(baseline, 2, 0);
            transport.none();
            var outcome = result(onEdt(() -> coordinator.approve(new NativeMutation.Approval(denied, false))));
            check(outcome.outcome() == NativeMutation.Outcome.UNSENT && outcome.reason() == NativeMutation.Reason.DENIED,
                    "human denial sent no command");
            transport.none();

            var proposal = prepare(baseline, 2, 0);
            var wrong = new NativeMutation.Proposal(UUID.randomUUID(), proposal.sessionId(), proposal.scope(),
                    proposal.operation(), proposal.target(), proposal.expected(), proposal.proposed(), proposal.expiresAtEpochMillis());
            check(result(approve(wrong)).reason() == NativeMutation.Reason.REJECTED_APPROVAL, "mismatched approval rejected");
            transport.none();
            var recheck = approve(proposal);
            // A changed grid still leaves the original token at the origin, but invalidates the
            // approval because cell coordinates and any calculated native route may change.
            replyToRead(baseline.toBuilder().setGrid(baseline.getGrid().toBuilder().setSize(60)).build());
            outcome = result(recheck);
            check(outcome.outcome() == NativeMutation.Outcome.UNSENT && outcome.reason() == NativeMutation.Reason.STALE,
                    "changed grid rejected before dispatch");
            transport.none();
            restore(baseline);

            proposal = prepare(baseline, 2, 0);
            recheck = approve(proposal);
            var edited = replaceToken(baseline, actor(baseline).toBuilder().putProperties("FixtureSecret", "changed by another writer").build());
            replyToRead(edited);
            check(result(recheck).reason() == NativeMutation.Reason.STALE, "unrelated token property change prevents full-token overwrite");
            transport.none();
            restore(baseline);

            proposal = prepare(baseline, 2, 0);
            updatePolicy(policy.toBuilder().setVblBlocksMove(true).build());
            updatePolicy(policy);
            recheck = approve(proposal);
            if (!recheck.isDone()) replyToRead(baseline);
            check(result(recheck).outcome() == NativeMutation.Outcome.UNSENT,
                    "restored server policy still invalidated approval");
            check(transport.writes.get() == 0, "no write before matching, fresh approval");
            transport.none();
        }

        void staleWorker(boolean afterApproval) throws Exception {
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var calls = new AtomicInteger();
            var preparation = onEdt(() -> coordinator.prepare(mapId, NativeTokenMovement.operation(
                    client, mapId, tokenId, 2, 0, true, transport::capture, (snapshot, timeout) -> {
                        check(!EventQueue.isDispatchThread(), "movement search stays off the model thread");
                        var route = snapshot.compute(timeout);
                        if (calls.incrementAndGet() == 1 && afterApproval) return route;
                        entered.countDown();
                        // Hold a completed route while a real movement-input event arrives.
                        // Ignore only the expected stale interrupt until the test releases it.
                        while (release.getCount() != 0) {
                            try { if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("test worker did not release"); }
                            catch (InterruptedException ignored) { }
                        }
                        return route;
                    })));
            CompletableFuture<NativeMutation.Result> completion = null;
            try {
                replyToRead(baseline);
                if (afterApproval) {
                    completion = approve(result(preparation));
                    replyToRead(baseline);
                }
                check(entered.await(5, TimeUnit.SECONDS), "worker captured and calculated native route");
                if (afterApproval) {
                    // Fog is excluded from GM preview but this particular movement proof
                    // prohibits fog effects. A change during the approved recheck must fail.
                    transport.deliver(client, Message.newBuilder().setSetZoneHasFowMsg(SetZoneHasFowMsg.newBuilder()
                            .setZoneGuid(mapId.toString()).setHasFow(true)).build());
                } else {
                    transport.deliver(client, Message.newBuilder().setUpdateMaskTopologyMsg(UpdateMaskTopologyMsg.newBuilder()
                            .setZoneGuid(mapId.toString()).setType(TopologyTypeDto.MBL).setErase(false)
                            .setArea(Mapper.map(new Area(new Rectangle(107, -9, 50, 50))))).build());
                }
                onEdt(() -> null);
                check(StageOne.failure.get() == null, "movement-input event handled while worker held");
                transport.none();
            } finally {
                release.countDown();
            }
            if (afterApproval) {
                var outcome = result(completion);
                check(outcome.outcome() == NativeMutation.Outcome.UNSENT && outcome.reason() == NativeMutation.Reason.STALE,
                        "fog enabled during approved route recheck prevented dispatch");
            } else rejected(preparation);
            check(transport.writes.get() == 0, "stale worker route could not authorize movement");
            restore(baseline);
        }

        void cancelBeforeDispatch() throws Exception {
            var proposal = prepare(baseline, 2, 0);
            var completion = approve(proposal);
            transport.expectRead(mapId);
            onEdt(() -> {
                coordinator.cancel();
                check(NativeEvents.synchronizing(), "cancelled approval read reserved while draining");
                return null;
            });
            var outcome = result(completion);
            check(outcome.outcome() == NativeMutation.Outcome.UNSENT && outcome.reason() == NativeMutation.Reason.CANCELLED,
                    "pre-dispatch cancellation retained");
            receive(baseline);
            onEdt(() -> {
                check(!NativeEvents.synchronizing() && !coordinator.frozen(), "cancelled read drained normally");
                return null;
            });
            check(transport.writes.get() == 0, "cancelled approval did not transmit movement");
            check(result(approve(proposal)).reason() == NativeMutation.Reason.REJECTED_APPROVAL, "cancelled approval cannot replay");
            transport.none();
        }

        ZoneDto delayedVerification() throws Exception {
            var cursor = onEdt(() -> NativeActivity.cursor(client.getCampaign(), client.getCampaign().getZone(mapId)));
            var proposal = prepare(baseline, 2, 0);
            check(TokenDto.parseFrom(proposal.expected()).equals(actor(baseline)), "approval binds exact canonical full baseline token");
            var expected = expectedMove(baseline, 2, 0, path(List.of(point(0, 0), point(1, 0), point(2, 0))));
            check(TokenDto.parseFrom(proposal.proposed()).equals(expected), "approval binds full native token with complete two-cell path");
            transport.none();
            var completion = approve(proposal);
            replyToRead(baseline);
            transport.expectWrite(mapId, expected);
            transport.expectRead(mapId);
            check(transport.writes.get() == 1 && !completion.isDone(), "send alone cannot establish success");
            onEdt(() -> {
                check(actor(client.getCampaign().getZone(mapId).toDto()).equals(actor(baseline)), "send does not mutate local token");
                check(Token.fromDto(expected).toDto().equals(expected), "captured movement survives pinned native token conversion");
                coordinator.cancel();
                check(!completion.isDone(), "post-dispatch cancellation leaves verification running");
                return null;
            });
            var heartbeatClass = Class.forName(MapToolClient.class.getName() + "$HeartBeatTask");
            var ctor = heartbeatClass.getDeclaredConstructor(ServerCommand.class, String.class);
            ctor.setAccessible(true);
            ((Runnable) ctor.newInstance(client.getServerCommand(), PLAYER)).run();
            transport.expectHeartbeat();
            check(events.toString().contains("\"event\":\"heartbeat\""), "native heartbeat continues during verification");
            check(result(approve(proposal)).reason() == NativeMutation.Reason.REJECTED_APPROVAL,
                    "consumed approval cannot send another movement");
            receive(other);
            onEdt(() -> {
                check(!completion.isDone() && NativeEvents.synchronizing(), "another map cannot verify target token");
                return null;
            });
            // The pinned host can snapshot before applying its queued write. A second GetZone
            // alone verifies the new position and history; there is no sender token broadcast.
            receive(baseline);
            transport.expectRead(mapId);
            var authoritative = replaceToken(baseline, expected);
            receive(authoritative);
            assertVerified(result(completion), authoritative);
            onEdt(() -> {
                var map = client.getCampaign().getZone(mapId);
                check(!NativeActivity.cursor(client.getCampaign(), map).equals(cursor), "map history cursor reset after authoritative read");
                return null;
            });
            check(transport.writes.get() == 1, "one movement write across delayed verification");
            transport.none();
            return authoritative;
        }

        ZoneDto detour(ZoneDto current) throws Exception {
            var blockedMiddle = Mapper.map(new Area(new Rectangle(157, -9, 50, 50)));
            var withMask = current.toBuilder().setTopologyTerrain(blockedMiddle).build();
            restore(withMask);
            var proposal = prepare(withMask, 4, 0);
            var proposed = TokenDto.parseFrom(proposal.proposed());
            var route = proposed.getLastPath().getCellsList();
            check(route.size() > 3 && route.getFirst().equals(point(2, 0)) && route.getLast().equals(point(4, 0))
                    && !route.contains(point(3, 0)), "native no-diagonals walker detours around intervening MBL cell");
            for (int i = 1; i < route.size(); i++) {
                var from = route.get(i - 1);
                var to = route.get(i);
                check(Math.abs(to.getX() - from.getX()) + Math.abs(to.getY() - from.getY()) == 1,
                        "detour uses adjacent ordered square cells");
            }
            var expected = expectedMove(withMask, 4, 0, path(route));
            check(proposed.equals(expected) && onEdt(() -> Token.fromDto(expected).toDto().equals(expected)),
                    "detour preserves full canonical token DTO");
            var completion = approve(proposal);
            replyToRead(withMask);
            transport.expectWrite(mapId, expected);
            transport.expectRead(mapId);
            var authoritative = replaceToken(withMask, expected);
            receive(authoritative);
            assertVerified(result(completion), authoritative);
            check(transport.writes.get() == 2, "detour transmitted exactly one additional approved movement");
            transport.none();
            return authoritative;
        }

        void partialVerification(ZoneDto current) throws Exception {
            var proposal = prepare(current, 5, 0);
            var expected = expectedMove(current, 5, 0, path(List.of(point(4, 0), point(5, 0))));
            var completion = approve(proposal);
            replyToRead(current);
            transport.expectWrite(mapId, expected);
            transport.expectRead(mapId);
            // Partial application moves the token while leaving its prior native path intact.
            var partial = replaceToken(current, expected.toBuilder().setLastPath(actor(current).getLastPath()).build());
            receive(partial);
            var outcome = result(completion);
            check(outcome.reason() == NativeMutation.Reason.VERIFICATION_MISMATCH, "changed position with stale history is a partial result");
            assertUncertain(outcome);
            onEdt(() -> {
                check(actor(client.getCampaign().getZone(mapId).toDto()).equals(actor(partial)), "partial authoritative state retained");
                return null;
            });
            check(transport.writes.get() == 3, "partial result caused no automatic resend or restoration");
            transport.none();
        }

        void disconnectDuringVerification() throws Exception {
            var proposal = prepare(baseline, 2, 0);
            var completion = approve(proposal);
            replyToRead(baseline);
            transport.expectWrite(mapId, expectedMove(baseline, 2, 0, path(List.of(point(0, 0), point(1, 0), point(2, 0)))));
            transport.expectRead(mapId);
            onEdt(() -> {
                transport.alive.set(false);
                StageOne.fail("Synthetic movement transport disconnected");
                return null;
            });
            assertUncertain(result(completion));
            check(transport.writes.get() == 1 && !client.getConnection().isAlive(), "disconnect did not resend or restore the possible write");
            transport.none();
        }

        private void assertVerified(NativeMutation.Result result, ZoneDto authoritative) throws Exception {
            check(result.outcome() == NativeMutation.Outcome.VERIFIED && result.activityCursorReset(), "authoritative movement verified with cursor reset");
            onEdt(() -> {
                var live = client.getCampaign().getZone(mapId);
                check(tokens(live.toDto()).equals(tokens(authoritative)), "native model preserves exact complete token DTOs by ID");
                check(live.toDto().toBuilder().clearTokens().build().equals(authoritative.toBuilder().clearTokens().build()),
                        "native model preserves all non-token map fields");
                check(tokens(client.getCampaign().getZone(otherId).toDto()).equals(tokens(other)), "other map tokens preserved");
                check(NativeAdapter.selection.currentZone() == live, "selection reconciled to authoritative map");
                check(!NativeEvents.synchronizing() && !coordinator.frozen(), "verified result releases coordinator");
                return null;
            });
        }

        private void assertUncertain(NativeMutation.Result result) throws Exception {
            check(result.outcome() == NativeMutation.Outcome.UNCERTAIN && result.activityCursorReset(), "possible dispatch with mismatched or untrusted evidence is uncertain");
            onEdt(() -> {
                check(coordinator.frozen() && coordinator.lastResult().equals(result), "uncertain outcome freezes native coordinator");
                check(!NativeEvents.synchronizing(), "failed verification drained");
                return null;
            });
            rejected(onEdt(() -> coordinator.prepare(mapId, operation(2, 0))));
        }

        private NativeMutation.Operation operation(int x, int y) {
            return NativeTokenMovement.operation(client, mapId, tokenId, x, y, true, transport::capture);
        }

        private NativeMutation.Proposal prepare(ZoneDto snapshot, int x, int y) throws Exception {
            var pending = onEdt(() -> coordinator.prepare(mapId, operation(x, y)));
            replyToRead(snapshot);
            return result(pending);
        }

        private void rejectRead(ZoneDto snapshot, int x, int y) throws Exception {
            var preparation = onEdt(() -> coordinator.prepare(mapId, operation(x, y)));
            replyToRead(snapshot);
            rejected(preparation);
            transport.none();
            restore(baseline);
        }

        private void rejectBound(ZoneDto snapshot, String message) throws Exception {
            // The coordinator intentionally reports generic rejection. Isolate the guard on
            // the same raw DTO as well, so an unrelated model or worker error cannot pass.
            onEdt(() -> {
                var guard = operation(2, 0);
                try {
                    guard.observe().apply(snapshot);
                    guard.propose().apply(snapshot);
                    throw new AssertionError("Movement limit guard did not reject");
                } catch (IllegalArgumentException expected) {
                    check(expected.getMessage().equals(message), "specific movement limit guard rejected");
                }
                return null;
            });
            rejectRead(snapshot, 2, 0);
            check(onEdt(() -> coordinator.lastResult().outcome() == NativeMutation.Outcome.UNSENT
                    && coordinator.lastResult().reason() == NativeMutation.Reason.STALE && StageOne.failure.get() == null),
                    "oversized authoritative map refused before approval without session failure");
        }

        private CompletableFuture<NativeMutation.Result> approve(NativeMutation.Proposal proposal) throws Exception {
            return onEdt(() -> coordinator.approve(new NativeMutation.Approval(proposal, true)));
        }

        private TokenDto actor(ZoneDto map) { return tokens(map).get(tokenId.toString()); }

        private TokenDto expectedMove(ZoneDto map, int goalX, int goalY, PathDto history) {
            var actor = actor(map);
            return actor.toBuilder().setLastX(actor.getX()).setLastY(actor.getY())
                    .setX(7 + goalX * 50).setY(-9 + goalY * 50).setLastPath(history).build();
        }

        private void replyToRead(ZoneDto snapshot) throws Exception {
            transport.expectRead(mapId);
            receive(snapshot);
        }

        private void receive(ZoneDto snapshot) {
            transport.deliver(client, Message.newBuilder().setPutZoneMsg(PutZoneMsg.newBuilder().setZone(snapshot)).build());
        }

        private void restore(ZoneDto snapshot) throws Exception {
            receive(snapshot);
            onEdt(() -> null);
            transport.none();
        }

        private void updatePolicy(ServerPolicyDto value) throws Exception {
            transport.deliver(client, Message.newBuilder().setSetServerPolicyMsg(SetServerPolicyMsg.newBuilder().setPolicy(value)).build());
            onEdt(() -> null);
        }

        void close() throws Exception {
            onEdt(() -> {
                coordinator.close();
                NativePathPreview.close();
                transport.alive.set(false);
                check(!client.getConnection().isAlive() && Window.getWindows().length == 0, "synthetic session closed");
                return null;
            });
            NativePathPreview.awaitCleanup();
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

    /** Only scripted reads, heartbeat and full-token writes can enter this transport. */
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
                case PUT_TOKEN_MSG -> writes.incrementAndGet();
                default -> throw new AssertionError("Unexpected outbound message " + message.getMessageTypeCase());
            }
            outgoing.add(wire(message));
        }

        void deliver(Fixture client, Message message) { NativeEvents.enqueue(client, wire(message)); }

        void expectRead(GUID mapId) throws InterruptedException {
            check(take().equals(Message.newBuilder().setGetZoneMsg(GetZoneMsg.newBuilder().setZoneGuid(mapId.toString())).build()),
                    "exact target-map read");
        }

        void expectWrite(GUID mapId, TokenDto expected) throws InterruptedException {
            check(take().equals(Message.newBuilder().setPutTokenMsg(PutTokenMsg.newBuilder().setZoneGuid(mapId.toString())
                    .setToken(expected)).build()), "one full approved native token preserving all unrelated fields");
        }

        void expectHeartbeat() throws InterruptedException {
            check(take().equals(Message.newBuilder().setHeartbeatMsg(HeartbeatMsg.newBuilder().setData(PLAYER)).build()),
                    "heartbeat passes during refresh");
        }

        void none() { check(outgoing.isEmpty(), "no other outbound frames"); }

        private Message take() throws InterruptedException {
            var message = outgoing.poll(5, TimeUnit.SECONDS);
            check(message != null, "expected outbound native frame");
            return message;
        }

        private static Message wire(Message message) {
            try { return Message.parseFrom(message.toByteArray()); }
            catch (com.google.protobuf.InvalidProtocolBufferException error) { throw new AssertionError(error); }
        }
    }

    private static Map<String, TokenDto> tokens(ZoneDto map) {
        return map.getTokensList().stream().collect(Collectors.toMap(TokenDto::getId, Function.identity()));
    }

    private static ZoneDto replaceToken(ZoneDto map, TokenDto actor) {
        var builder = map.toBuilder();
        for (int i = 0; i < map.getTokensCount(); i++) {
            if (map.getTokens(i).getId().equals(actor.getId())) return builder.setTokens(i, actor).build();
        }
        throw new AssertionError("Synthetic target token absent");
    }

    private static IntPointDto point(int x, int y) { return IntPointDto.newBuilder().setX(x).setY(y).build(); }

    private static PathDto path(List<IntPointDto> cells) {
        return PathDto.newBuilder().setPointType(PathDto.PointType.CELL_POINT).addAllCells(cells)
                .addWaypoints(cells.getFirst()).addWaypoints(cells.getLast()).build();
    }

    private static void setField(Class<?> owner, Object instance, String name, Object value) throws Exception {
        var field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(instance, value);
    }

    private static <T> T onEdt(Callable<T> work) throws Exception {
        var task = new FutureTask<>(work);
        EventQueue.invokeAndWait(task);
        return task.get();
    }

    private static <T> T result(CompletableFuture<T> pending) throws Exception { return pending.get(10, TimeUnit.SECONDS); }

    private static void rejected(CompletableFuture<?> pending) throws Exception {
        try {
            result(pending);
            throw new AssertionError("Invalid movement preparation completed successfully");
        } catch (ExecutionException expected) {
            check(expected.getCause() instanceof IllegalStateException, "preparation rejected by coordinator");
        }
    }
}
