// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.isolatedhost;

import com.google.gson.JsonObject;
import java.awt.AWTEvent;
import java.awt.Dialog;
import java.awt.EventQueue;
import java.awt.Toolkit;
import java.awt.event.WindowEvent;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.AppPreferences;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.walker.WalkerMetric;
import net.rptools.maptool.headless.ChaseFixture;
import net.rptools.maptool.headless.CombinedFixture;
import net.rptools.maptool.headless.DatastoreFixture;
import net.rptools.maptool.headless.EncounterFixture;
import net.rptools.maptool.headless.FrameworkPursuitFixture;
import net.rptools.maptool.headless.GameplayFixture;
import net.rptools.maptool.headless.IsolatedNetworkGuard;
import net.rptools.maptool.headless.IsolatedPreferencesFactory;
import net.rptools.maptool.headless.LinkedFixture;
import net.rptools.maptool.headless.OrdinaryFixture;
import net.rptools.maptool.headless.RestrictedFixture;
import net.rptools.maptool.headless.RestrictedFog;
import net.rptools.maptool.headless.VanillaFixture;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.GameDataImporter;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.library.proto.AddOnLibraryListDto;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.model.player.PlayerDatabaseFactory;
import net.rptools.maptool.server.MapToolServer;
import net.rptools.maptool.server.ServerConfig;
import net.rptools.maptool.server.ServerPolicy;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.ClientAuthMsg;
import net.rptools.maptool.server.proto.ClientInitMsg;
import net.rptools.maptool.server.proto.ConnectionSuccessfulMsg;
import net.rptools.maptool.server.proto.GetZoneMsg;
import net.rptools.maptool.server.proto.HandshakeMsg;
import net.rptools.maptool.server.proto.HeartbeatMsg;
import net.rptools.maptool.server.proto.InitiativeListDto;
import net.rptools.maptool.server.proto.drawing.IntPointDto;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.PathDto;
import net.rptools.maptool.server.proto.PutTokenMsg;
import net.rptools.maptool.server.proto.ServerPolicyDto;
import net.rptools.maptool.server.proto.TokenDto;
import net.rptools.maptool.server.proto.TokenUpdateDto;
import net.rptools.maptool.server.proto.UpdateDataMsg;
import net.rptools.maptool.server.proto.UpdateInitiativeMsg;
import net.rptools.maptool.server.proto.UpdateTokenPropertyMsg;
import net.rptools.maptool.server.proto.ZoneDto;

/** Synthetic-only host compiled in a separate test output, using the existing desktop host overlay. */
public final class IsolatedHost {
    private static final String HOST = "mvp2e-host";
    private static final String WRITER = "mvp2e-writer";
    private static final String OBSERVER = "mvp2e-observer";
    private static final AtomicBoolean failed = new AtomicBoolean();
    private static final AtomicBoolean opened = new AtomicBoolean();
    private static final AtomicInteger handshakeFrames = new AtomicInteger();
    private static final AtomicInteger rosterJoins = new AtomicInteger();
    private static final AtomicInteger rosterLeaves = new AtomicInteger();
    private static final AtomicInteger reads = new AtomicInteger();
    private static final AtomicInteger acceptedWrites = new AtomicInteger();
    private static final AtomicInteger desktopWrites = new AtomicInteger();
    private static final AtomicInteger importedWrites = new AtomicInteger();
    private static final AtomicInteger admissions = new AtomicInteger();
    private static final AtomicInteger departures = new AtomicInteger();
    private static volatile boolean ready, stopping, armed, authenticated, admitted, departed;
    private static volatile int sessionNumber;
    private static volatile int armedOperation, verifiedOperations;
    private static volatile String sessionName = WRITER;
    private static volatile Connection connection;
    private static volatile String stage = "startup";
    private static volatile String modelCheck;
    private static Path report;
    private static boolean reportCreated;
    private static boolean encounter, chase, gameplay, datastore, ordinary, framework, combined, linked, restricted;
    private static RestrictedHostEvidence restrictedEvidence;
    private static String gmPassword, playerPassword;
    private static CampaignDto campaignBaseline;
    private static ZoneDto originalZone, finalZone, desktopBaseline;
    private static List<ZoneDto> expectedZones;
    private static List<Message> expectedFrames;
    private static Message readFrame;
    private static List<Message> linkedReadFrames;
    private static List<CampaignDto> linkedExpectedCampaigns;
    private static CampaignDto linkedDesktopBaseline;
    private static volatile CampaignDto linkedSettledCampaign, linkedAdmissionCampaign;
    private static DataStoreDto dataBaseline;
    private static ServerPolicyDto policyBaseline;

    private IsolatedHost() {}

    public static void main(String[] args) {
        try {
            if (args.length != 1 && !(args.length == 2
                    && List.of("encounter", "chase", "gameplay", "datastore", "ordinary", "framework", "combined", "linked", "restricted").contains(args[1]))) {
                throw new IllegalArgumentException("Invalid host arguments");
            }
            encounter = args.length == 2 && "encounter".equals(args[1]);
            restricted = args.length == 2 && "restricted".equals(args[1]);
            linked = restricted || (args.length == 2 && "linked".equals(args[1]));
            combined = linked || (args.length == 2 && "combined".equals(args[1]));
            framework = combined || (args.length == 2 && "framework".equals(args[1]));
            chase = framework || (args.length == 2 && "chase".equals(args[1]));
            gameplay = args.length == 2 && "gameplay".equals(args[1]);
            ordinary = combined || (args.length == 2 && "ordinary".equals(args[1]));
            datastore = ordinary || (args.length == 2 && "datastore".equals(args[1]));
            IsolatedNetworkGuard.requireMode("host");
            if (!IsolatedPreferencesFactory.isActive() || java.awt.GraphicsEnvironment.isHeadless()) {
                throw new IllegalStateException("Isolated graphical runtime required");
            }
            report = Path.of(args[0]).normalize();
            if (!report.isAbsolute()) throw new IllegalArgumentException("Absolute report path required");
            Files.createFile(report);
            reportCreated = true;
            var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            gmPassword = input.readLine();
            playerPassword = input.readLine();
            if (gmPassword == null || playerPassword == null || gmPassword.length() < 24
                    || playerPassword.length() < 24 || gmPassword.equals(playerPassword)) {
                throw new IllegalArgumentException("Invalid disposable credentials");
            }
            Thread.setDefaultUncaughtExceptionHandler((thread, error) -> abort("uncaught host exception", error));
            Toolkit.getDefaultToolkit().addAWTEventListener(event -> {
                if (event instanceof WindowEvent window && event.getID() == WindowEvent.WINDOW_OPENED
                        && window.getWindow() instanceof Dialog) abort("unexpected desktop dialog");
            }, AWTEvent.WINDOW_EVENT_MASK);
            AppPreferences.skipAutoUpdate.set(true);
            var control = new Thread(() -> control(input), "isolated-mutation-control");
            control.setDaemon(true);
            control.start();
            MapTool.main(new String[]{"--version", "1.18.9"});
        } catch (Throwable error) {
            abort("host startup failed", error);
        }
    }

    /** Called by the overlay after desktop startup, instead of reading any campaign file. */
    public static void openCampaign() {
        if (!opened.compareAndSet(false, true)) abort("duplicate synthetic campaign startup");
        var startup = new Thread(IsolatedHost::startSynthetic, "isolated-mutation-startup");
        startup.setDaemon(true);
        startup.start();
    }

    private static void startSynthetic() {
        try {
            stage = "synthetic-source-baseline";
            var source = edt(() -> {
                VanillaFixture.installImage();
                var campaign = restricted ? RestrictedFixture.createCampaign()
                        : linked ? LinkedFixture.createCampaign() : chase ? ChaseFixture.createCampaign()
                        : encounter ? EncounterFixture.createCampaign() : VanillaFixture.createCampaign();
                var expected = campaign.toDto();
                if (restricted) RestrictedFixture.assertBaseline(expected);
                else if (linked) LinkedFixture.assertBaseline(expected);
                else assertBaseline(VanillaFixture.zone(campaign));
                stage = "synthetic-start-server";
                MapTool.disconnect();
                MapTool.stopServer();
                var config = new ServerConfig(HOST, gmPassword, playerPassword, 0, "", "127.0.0.1", false, false);
                var database = PlayerDatabaseFactory.getDefaultPlayerDatabase(playerPassword, gmPassword);
                var player = new LocalPlayer(HOST, Player.Role.GM, gmPassword);
                var policy = new ServerPolicy();
                policy.setUsingAstarPathfinding(true);
                if (encounter || gameplay) policy.setMovementMetric(WalkerMetric.NO_DIAGONALS);
                if (chase) {
                    policy.setMovementMetric(WalkerMetric.ONE_TWO_ONE);
                    policy.setVblBlocksMove(false);
                }
                if (restricted) RestrictedFog.configurePolicy(policy);
                // Null announcement ID, ephemeral loopback socket, no registration, WebRTC or UPnP.
                MapTool.startServer(null, config, false, policy, campaign, database, player);
                return expected;
            });
            stage = "synthetic-server-baseline";
            var authoritative = edt(() -> MapTool.getServer().getCampaign().toDto());
            require(authoritative.getZonesCount() == (linked ? 3 : 1), "Unexpected server zone count");
            originalZone = linked ? LinkedFixture.zone(authoritative, VanillaFixture.MAP_ID) : authoritative.getZones(0);
            // Stock Campaign copies generate new token exposed-area IDs. Validate the
            // resulting complete zone against the independent synthetic fixture here.
            if (restricted) RestrictedFixture.assertBaseline(authoritative);
            else if (linked) LinkedFixture.assertBaseline(authoritative);
            else assertBaseline(originalZone);
            stage = "synthetic-expected-frames";
            RestrictedFixture.Timeline restrictedTimeline = null;
            if (linked) {
                var campaigns = new ArrayList<CampaignDto>();
                var frames = new ArrayList<Message>();
                campaigns.add(authoritative);
                for (int i = 1; i <= LinkedFixture.DATA_COUNT; i++) {
                    campaigns.add(authoritative);
                    frames.add(LinkedFixture.update(i));
                }
                if (restricted) {
                    restrictedTimeline = edt(() -> RestrictedFixture.timeline(authoritative));
                    for (int i = 1; i <= RestrictedFixture.FRAME_COUNT; i++) {
                        campaigns.add(restrictedTimeline.campaign(i));
                        frames.add(restrictedTimeline.envelope(i));
                    }
                } else {
                    for (int i = 1; i <= LinkedFixture.FRAME_COUNT; i++) {
                        campaigns.add(LinkedFixture.expectedCampaign(authoritative, i));
                        frames.add(LinkedFixture.envelope(authoritative, i));
                    }
                }
                linkedExpectedCampaigns = List.copyOf(campaigns);
                expectedZones = campaigns.stream().map(campaign -> LinkedFixture.zone(campaign, VanillaFixture.MAP_ID)).toList();
                expectedFrames = List.copyOf(frames);
                linkedReadFrames = List.of(LinkedFixture.MASTER_MAP_ID, LinkedFixture.COPY_MAP_ID, VanillaFixture.MAP_ID)
                        .stream().map(IsolatedHost::mapReadFrame).toList();
            } else if (encounter || chase || gameplay) {
                var zones = new ArrayList<ZoneDto>();
                var frames = new ArrayList<Message>();
                zones.add(originalZone);
                // The ordinary write changes only the datastore. The independent
                // pursuit oracle remains indexed by gameplay frame number.
                if (combined) {
                    zones.add(originalZone);
                    frames.add(DatastoreFixture.update());
                }
                for (int step = 1; step <= operationCount() - (combined ? 1 : 0); step++) {
                    zones.add(framework ? FrameworkPursuitFixture.expectedZone(originalZone, step)
                            : chase ? ChaseFixture.expectedZone(originalZone, step)
                            : encounter ? EncounterFixture.expectedZone(originalZone, step)
                            : GameplayFixture.expectedZone(originalZone, step));
                    frames.add(framework ? FrameworkPursuitFixture.envelope(originalZone, step)
                            : chase ? ChaseFixture.envelope(originalZone, step)
                            : encounter ? EncounterFixture.envelope(originalZone, step)
                            : GameplayFixture.envelope(originalZone, step));
                }
                expectedZones = List.copyOf(zones);
                expectedFrames = List.copyOf(frames);
            } else if (datastore) {
                expectedZones = List.of(originalZone, originalZone);
                expectedFrames = List.of(DatastoreFixture.update());
            } else {
                expectedZones = List.of(originalZone, VanillaFixture.expectedNext(originalZone),
                        VanillaFixture.expectedMoved(originalZone));
                expectedFrames = List.of(VanillaFixture.nextEnvelope(originalZone),
                        VanillaFixture.moveEnvelope(originalZone));
            }
            finalZone = expectedZones.getLast();
            readFrame = mapReadFrame(VanillaFixture.MAP_ID);
            campaignBaseline = source;
            if (gameplay || datastore || framework) {
                stage = "synthetic-desktop-baseline";
                if (linked) {
                    linkedDesktopBaseline = linkedDesktopBaseline(source);
                    LinkedFixture.assertCampaign(linkedDesktopBaseline, edt(() -> MapTool.getCampaign().toDto()));
                    if (restricted) {
                        var timeline = restrictedTimeline;
                        restrictedEvidence = edt(() -> new RestrictedHostEvidence(
                                linkedDesktopBaseline, linkedExpectedCampaigns, expectedFrames, timeline));
                    }
                } else {
                    desktopBaseline = expectedDesktopBaseline();
                    VanillaFixture.assertZone(desktopBaseline, edt(() -> VanillaFixture.zone(MapTool.getCampaign())));
                }
            }
            stage = "synthetic-datastore-baseline";
            if (datastore) {
                // Seed the disposable store directly through the same passive native importer
                // used for remote updates. This must never generate a host outgoing frame.
                edt(() -> {
                    new GameDataImporter(new DataStoreManager().getDefaultDataStoreForRemoteUpdate())
                            .importData(linked ? LinkedFixture.data(0) : DatastoreFixture.data(false));
                    return null;
                });
            }
            dataBaseline = new DataStoreManager().toDto().get(5, TimeUnit.SECONDS);
            if (linked) LinkedFixture.assertData(dataBaseline, 0);
            else if (datastore) DatastoreFixture.assertData(dataBaseline, false);
            stage = "synthetic-policy-baseline";
            policyBaseline = edt(() -> MapTool.getServer().getPolicy().toDto());
            stage = "synthetic-settle";
            var settled = settle(originalZone, false, 0);
            stage = "synthetic-server-ready";
            int port = edt(() -> {
                var server = MapTool.getServer();
                require(MapTool.isHostingServer() && server.getState() == MapToolServer.State.Started
                        && server.getPort() > 0 && MapTool.getPlayer().isGM(), "Host unavailable");
                return server.getPort();
            });
            stage = "admission";
            ready = true;
            var event = evidence("ready", settled);
            event.addProperty("address", "127.0.0.1");
            event.addProperty("port", port);
            event.addProperty("hostName", HOST);
            if (restricted) event.add("gameplaySchedule", restrictedEvidence.schedule());
            if (gameplay || datastore || chase) writeCounts(event);
            write(event);
        } catch (Throwable error) {
            abort("synthetic startup failed", error);
        }
    }

    /** Only one armed remote admission at a time, with sequential native loopback IDs. */
    public static synchronized void claimObserver(Connection incoming) {
        if (!armed || !ready || stopping || connection != null
                || !("127.0.0.1-" + sessionNumber).equals(incoming.getId())) {
            incoming.close();
            abort("unexpected remote connection");
        }
        connection = incoming;
    }

    public static void requireObserverHandshake(String id, byte[] bytes) {
        try {
            require(matchesConnection(id) && !authenticated && ready && !stopping, "Handshake unavailable");
            int count = handshakeFrames.get();
            var msg = HandshakeMsg.parseFrom(bytes);
            HandshakeMsg expected;
            if (count == 0 && msg.hasClientInitMsg()) {
                var init = msg.getClientInitMsg();
                require(sessionName.equals(init.getPlayerName()) && "1.18.9".equals(init.getVersion())
                        && init.getPublicKeyMd5().matches("[0-9a-f]{32}"), "Invalid peer identity");
                expected = HandshakeMsg.newBuilder().setClientInitMsg(ClientInitMsg.newBuilder()
                        .setPlayerName(sessionName).setVersion("1.18.9")
                        .setPublicKeyMd5(init.getPublicKeyMd5())).build();
            } else if (count == 1 && msg.hasClientAuthMessage()) {
                var auth = msg.getClientAuthMessage();
                require(auth.getIv().size() == 16 && auth.getChallengeResponse().size() > 16, "Invalid auth shape");
                expected = HandshakeMsg.newBuilder().setClientAuthMessage(ClientAuthMsg.newBuilder()
                        .setIv(auth.getIv()).setChallengeResponse(auth.getChallengeResponse())).build();
            } else throw new IllegalStateException("Unexpected handshake stage");
            require(Arrays.equals(bytes, expected.toByteArray()) && handshakeFrames.compareAndSet(count, count + 1),
                    "Noncanonical handshake frame");
        } catch (Exception error) {
            abort("remote handshake rejected", error);
        }
    }

    public static AddOnLibraryListDto fixtureAdvertisement(AddOnLibraryListDto original) {
        require(original.getLibrariesCount() == 0, "Unexpected native add-on advertisement");
        return restricted ? RestrictedFixture.advertisement()
                : linked ? LinkedFixture.advertisement() : combined ? CombinedFixture.advertisement()
                : ordinary ? OrdinaryFixture.advertisement() : original;
    }

    public static void requireObserverSuccess(Player player, ConnectionSuccessfulMsg message) {
        try {
            require(validIdentity(handshakeFrames.get(), authenticated, sessionName, player.getName(), player.isGM())
                    && message.hasGameDataDto()
                    && message.hasServerPolicyDto() && policyBaseline.equals(message.getServerPolicyDto())
                    && message.getAddOnLibraryListDto().equals(fixtureAdvertisement(
                            AddOnLibraryListDto.getDefaultInstance())), "Unexpected GM handshake model");
            if (linked) LinkedFixture.assertData(message.getGameDataDto(), sessionNumber == 1 ? LinkedFixture.DATA_COUNT : 0);
            else if (datastore) DatastoreFixture.assertData(message.getGameDataDto(), sessionNumber == 1);
            else require(dataBaseline.equals(message.getGameDataDto()), "Unexpected GM handshake datastore");
            authenticated = true;
        } catch (Exception error) {
            abort("remote authentication rejected", error);
        }
    }

    private static boolean validIdentity(int handshakes, boolean authenticated, String expected, String actual, boolean gm) {
        return handshakes == 2 && !authenticated && expected.equals(actual) && gm;
    }

    public static void requireObserverInstallation(Connection incoming, Player player) {
        if (incoming != connection || !authenticated || admitted || !sessionName.equals(player.getName())
                || !player.isGM() || !incoming.isAlive()) abort("remote installation rejected");
    }

    public static void requireObserverCampaign(CampaignDto dto) {
        try {
            if (linked) {
                LinkedFixture.assertCampaign(linkedExpectedCampaigns.get(sessionNumber == 0 ? 0 : operationCount()), dto);
                linkedAdmissionCampaign = dto;
            } else assertCampaign(dto, sessionNumber == 0 ? originalZone : finalZone);
        } catch (Throwable error) {
            abort("remote campaign evidence rejected", error);
        }
    }

    public static void observerInstalled() {
        try {
            awaitRoster(true);
            admitted = true;
            admissions.incrementAndGet();
            var event = named("clientAdmitted");
            event.addProperty("role", "GM");
            event.addProperty("rosterCount", 2);
            if (linked) {
                addLinkedCampaignEvidence(event, linkedAdmissionCampaign);
                writeDataEvidence(event);
                writeCounts(event);
            }
            write(event);
        } catch (Throwable error) {
            abort("remote roster installation failed", error);
        }
    }

    public static void observerReleased(Connection outgoing, Player player) {
        // Native server startup/shutdown also releases its own direct local connection.
        if ("local-server".equals(outgoing.getId()) && (!ready || stopping)) return;
        if (outgoing != connection) abort("unexpected remote release");
        try {
            require(admitted && !departed && !outgoing.isAlive() && player != null && player.isGM()
                    && sessionName.equals(player.getName()), "Unexpected remote departure");
            if (!gameplay && !datastore) {
                require(verifiedOperations == operationCount() && reads.get() > 0,
                        "Incomplete authorized remote session");
            }
            awaitRoster(false);
            var event = departureEvidence();
            departures.incrementAndGet();
            departed = true;
            // The supervisor may issue its next command as soon as it sees this record.
            write(event);
        } catch (Throwable error) {
            abort("remote departure rejected", error);
        }
    }

    private static boolean matchesConnection(String id) {
        return connection != null && connection.getId().equals(id);
    }

    /** Overlay guard runs on the native server before any message dispatch. */
    public static void requireObserverMessage(String id, byte[] bytes, Message message) {
        if (!matchesConnection(id) || !admitted || departed || stopping) abort("unexpected remote protocol message");
        if (matchesHeartbeat(sessionName, bytes, message)) return;
        if (linked && message.hasGetZoneMsg()) {
            int count = reads.get();
            if (permittedLinkedRead(sessionNumber, count, linkedReadFrames, bytes, message)
                    && reads.compareAndSet(count, count + 1)) return;
            abort("linked map read rejected");
        } else if (!linked && matches(readFrame, bytes, message)
                && reads.incrementAndGet() <= (sessionNumber == 0 ? (encounter || chase ? 512 : 128) : 8)) return;
        int count = acceptedWrites.get();
        if (permittedArmedWrite(sessionNumber, verifiedOperations, armedOperation, count, expectedFrames, bytes, message)
                && acceptedWrites.compareAndSet(count, count + 1)) {
            if (restricted && !restrictedEvidence.record(count, message)) abort("remote protocol frame rejected");
            return;
        }
        abort("remote protocol frame rejected");
    }

    public static void requireHostOutgoing(byte[] bytes, Message message) {
        if (datastore && message.hasUpdateDataMsg()) abort("unexpected native host outgoing message");
        if (ready && !matchesHeartbeat("local-client", bytes, message)) abort("unexpected native host outgoing message");
    }

    public static void requireHostIncoming(byte[] bytes, Message message) {
        if (!ready) return;
        if (authenticated && !admitted && message.hasPlayerConnectedMsg()) {
            var player = message.getPlayerConnectedMsg().getPlayer();
            if (sessionName.equals(player.getName()) && "GM".equals(player.getRole())
                    && rosterJoins.compareAndSet(0, 1)) return;
        }
        if (admitted && message.hasPlayerDisconnectedMsg()) {
            var player = message.getPlayerDisconnectedMsg().getPlayer();
            if (sessionName.equals(player.getName()) && "GM".equals(player.getRole())
                    && rosterLeaves.compareAndSet(0, 1)) return;
        }
        int received = desktopWrites.get();
        if (sessionNumber == 0 && received < operationCount() && received >= verifiedOperations
                && received < armedOperation && acceptedWrites.get() >= received + 1
                && acceptedWrites.get() <= armedOperation && message.equals(expectedFrames.get(received))
                && (!linked || Arrays.equals(bytes, expectedFrames.get(received).toByteArray()))
                && desktopWrites.compareAndSet(received, received + 1)) return;
        abort("unexpected native host incoming message");
    }

    private static boolean matches(Message expected, byte[] bytes, Message actual) {
        return actual.equals(expected) && Arrays.equals(bytes, expected.toByteArray());
    }

    private static Message mapReadFrame(String mapId) {
        return Message.newBuilder().setGetZoneMsg(GetZoneMsg.newBuilder().setZoneGuid(mapId)).build();
    }

    private static boolean permittedLinkedRead(int session, int count, List<Message> frames, byte[] bytes, Message actual) {
        // Do not begin a group that would exceed the writer's 512-read bound.
        int limit = session == 0 ? 510 : 3;
        return (session == 0 || session == 1) && count >= 0 && count < limit
                && matches(frames.get(count % 3), bytes, actual);
    }

    private static boolean permittedWrite(int session, int armed, int sent, List<Message> frames,
                                          byte[] bytes, Message message) {
        return session == 0 && sent >= 0 && sent < frames.size() && armed == sent + 1
                && matches(frames.get(sent), bytes, message);
    }

    private static boolean permittedArmedWrite(int session, int verified, int armed, int sent, List<Message> frames,
                                               byte[] bytes, Message message) {
        // A fixed synthetic move may have two separately identified native frames. Only the
        // next exact frame in that pre-approved group is allowed; subsequent approvals remain closed.
        return verified <= sent && sent < armed && permittedWrite(session, sent + 1, sent, frames, bytes, message);
    }

    private static boolean matchesHeartbeat(String name, byte[] bytes, Message actual) {
        return matches(Message.newBuilder().setHeartbeatMsg(HeartbeatMsg.newBuilder().setData(name)).build(),
                bytes, actual);
    }

    private static void control(BufferedReader input) {
        try {
            require("ADMIT_WRITER".equals(input.readLine()) && ready && !armed, "Unexpected writer admission request");
            arm(originalZone);
            if (combined) {
                require("DATA".equals(input.readLine()) && activeWriter(), "Unexpected ordinary authorization");
                verifyOperation(0, 0, linked ? LinkedFixture.DATA_COUNT : 1, "data");
            }
            for (int step = 1; step <= approvalCount(); step++) {
                int lastFrame = framesAfterStep(step);
                String name = operationName(step);
                require(name.toUpperCase(java.util.Locale.ROOT).equals(input.readLine()) && activeWriter(),
                        "Unexpected operation authorization");
                verifyOperation(step, framesAfterStep(step - 1), lastFrame, name);
            }
            require("ADMIT_OBSERVER".equals(input.readLine()), "Unexpected fresh observer request");
            requireCompleteSession();
            settle(finalZone, false, operationCount());
            armed = false;
            admitted = false;
            authenticated = false;
            departed = false;
            connection = null;
            sessionNumber = 1;
            sessionName = OBSERVER;
            linkedAdmissionCampaign = null;
            handshakeFrames.set(0);
            rosterJoins.set(0);
            rosterLeaves.set(0);
            reads.set(0);
            arm(finalZone);
            require("stop".equals(input.readLine()), "Unexpected shutdown request");
            requireCompleteSession();
            stage = "final-baseline";
            var settled = settle(finalZone, false, operationCount());
            stopping = true;
            ready = false;
            edt(() -> {
                if (restricted) restrictedEvidence.close();
                MapTool.disconnect();
                MapTool.stopServer();
                return null;
            });
            var event = evidence("shutdown", settled);
            event.addProperty("admissionCount", admissions.get());
            event.addProperty("departureCount", departures.get());
            writeCounts(event);
            write(event);
            System.exit(0);
        } catch (Throwable error) {
            abort("host control or verification failed", error);
        }
    }

    private static void arm(ZoneDto expected) throws Exception {
        stage = "admission-" + sessionName;
        settle(expected, false, verifiedOperations);
        armed = true;
        var record = named("admissionArmed");
        if (linked) {
            addLinkedCampaignEvidence(record, linkedSettledCampaign);
            writeDataEvidence(record);
            writeCounts(record);
        }
        write(record);
    }

    private static boolean activeWriter() {
        return ready && armed && authenticated && admitted && !departed && connection != null
                && connection.isAlive() && sessionNumber == 0;
    }

    private static void verifyOperation(int step, int before, int lastFrame, String name) throws Exception {
        stage = name;
        var settledBefore = settle(expectedZones.get(before), true, before);
        require(armedOperation == 0 && verifiedOperations == before, "Unexpected operation stage");
        if (linked) require(reads.get() >= 3 && reads.get() % 3 == 0 && (step != 0 || reads.get() == 3),
                "Linked map read group incomplete before authorization");
        armedOperation = lastFrame;
        write(armedEvidence(name + "Armed", settledBefore, step));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        int imports = linked ? LinkedFixture.DATA_COUNT : datastore ? 1 : 0;
        while (System.nanoTime() < deadline && (acceptedWrites.get() < lastFrame || desktopWrites.get() < lastFrame
                || importedWrites.get() < imports)) {
            // For the new profiles, distinguish socket departure from incomplete writes. A
            // release in flight can finish its independent roster observation and record first.
            require(activeWriter() || ((gameplay || datastore) && !departed && connection != null
                    && !connection.isAlive()), "Writer departed during operation");
            Thread.sleep(25);
        }
        require(acceptedWrites.get() == lastFrame && desktopWrites.get() == lastFrame
                && importedWrites.get() == imports, "Native write did not arrive");
        // Native receipt is not application evidence. Verify the authoritative server
        // DTO after its queued EDT work and take repeated independent observations.
        var settled = settle(expectedZones.get(lastFrame), true, lastFrame);
        armedOperation = 0;
        verifiedOperations = lastFrame;
        write(verifiedEvidence(name + "Verified", settled, step));
    }

    private static boolean completeWrites() {
        return acceptedWrites.get() == operationCount() && desktopWrites.get() == operationCount()
                && verifiedOperations == operationCount() && armedOperation == 0
                && importedWrites.get() == (linked ? LinkedFixture.DATA_COUNT : datastore ? 1 : 0);
    }

    private static void requireCompleteSession() {
        require(armed && authenticated && admitted && departed && connection != null && !connection.isAlive()
                && handshakeFrames.get() == 2 && rosterJoins.get() == 1 && rosterLeaves.get() == 1
                && reads.get() > 0 && completeWrites(), "Incomplete remote session");
        if (linked) require(reads.get() % 3 == 0 && (sessionNumber == 0 || reads.get() == 3),
                "Incomplete linked map read groups");
    }

    private static void awaitRoster(boolean withRemote) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (edt(() -> rosterMatches(withRemote)) && rosterJoins.get() == 1
                    && rosterLeaves.get() == (withRemote ? 0 : 1)) return;
            Thread.sleep(50);
        }
        throw new IllegalStateException("Host roster did not settle");
    }

    private static boolean rosterMatches(boolean withRemote) {
        var roster = MapTool.getClient().getPlayerList();
        long hosts = roster.stream().filter(p -> HOST.equals(p.getName()) && p.isGM()).count();
        long remotes = roster.stream().filter(p -> sessionName.equals(p.getName()) && p.isGM()).count();
        return roster.size() == (withRemote ? 2 : 1) && hosts == 1 && remotes == (withRemote ? 1 : 0)
                && MapTool.getServer().isPlayerConnected(HOST)
                && MapTool.getServer().isPlayerConnected(sessionName) == withRemote
                && !MapTool.getServer().isPlayerConnected(sessionNumber == 0 ? OBSERVER : WRITER);
    }

    private static void assertCampaign(CampaignDto campaign, ZoneDto expected) {
        require(campaign.getZonesCount() == 1 && campaign.toBuilder().clearZones().build()
                .equals(campaignBaseline.toBuilder().clearZones().build()), "Unexpected campaign fields");
        VanillaFixture.assertZone(expected, campaign.getZones(0));
    }

    private static void assertBaseline(ZoneDto zone) {
        if (chase) ChaseFixture.assertBaseline(zone);
        else if (encounter) EncounterFixture.assertBaseline(zone);
        else VanillaFixture.assertBaseline(zone);
    }

    private static int operationCount() {
        if (restricted) return LinkedFixture.DATA_COUNT + RestrictedFixture.FRAME_COUNT;
        if (linked) return LinkedFixture.DATA_COUNT + LinkedFixture.FRAME_COUNT;
        if (combined) return 1 + FrameworkPursuitFixture.FRAME_COUNT;
        if (gameplay) return 5;
        if (datastore) return 1;
        if (framework) return FrameworkPursuitFixture.FRAME_COUNT;
        if (chase) return ChaseFixture.OPERATION_COUNT;
        return encounter ? EncounterFixture.OPERATION_COUNT : 2;
    }

    private static int approvalCount() {
        if (restricted) return RestrictedFixture.OPERATION_COUNT;
        if (linked) return LinkedFixture.OPERATION_COUNT;
        return framework ? FrameworkPursuitFixture.OPERATION_COUNT : gameplay ? 4 : operationCount();
    }

    private static int framesAfterStep(int step) {
        if (restricted) return LinkedFixture.DATA_COUNT + RestrictedFixture.framesAfterStep(step);
        if (linked) return LinkedFixture.DATA_COUNT + LinkedFixture.framesAfterStep(step);
        if (combined) return 1 + FrameworkPursuitFixture.framesAfterStep(step);
        if (framework) return FrameworkPursuitFixture.framesAfterStep(step);
        return gameplay && step > 0 ? step + 1 : step;
    }

    private static String operationName(int step) {
        if (gameplay) return List.of("move", "reset", "prefix", "next").get(step - 1);
        if (datastore && !combined) return "data";
        return expectedFrames.get(framesAfterStep(step - 1)).hasPutTokenMsg() ? "move" : "next";
    }

    private static void writeCounts(JsonObject event) {
        int accepted = acceptedWrites.get();
        if (restricted) {
            if (restrictedEvidence != null) {
                restrictedEvidence.counts(event, accepted, desktopWrites.get(), verifiedOperations,
                        importedWrites.get(), reads.get());
            }
        } else if (linked) {
            int data = Math.min(accepted, LinkedFixture.DATA_COUNT);
            int moves = accepted > LinkedFixture.DATA_COUNT ? 1 : 0;
            int deltas = Math.max(0, Math.min(4, accepted - LinkedFixture.DATA_COUNT - moves));
            int initiative = accepted == operationCount() ? 1 : 0;
            event.addProperty("dataWrites", data);
            event.addProperty("importedWrites", importedWrites.get());
            event.addProperty("moveWrites", moves);
            event.addProperty("initiativeWrites", initiative);
            event.addProperty("deltaWrites", deltas);
            event.addProperty("moveCount", moves);
            event.addProperty("nextCount", initiative);
            event.addProperty("deltaCount", deltas);
            event.addProperty("wireWrites", accepted);
            event.addProperty("desktopWrites", desktopWrites.get());
            event.addProperty("verifiedWrites", verifiedOperations);
            event.addProperty("getZoneCount", reads.get());
        } else if (combined) {
            int data = Math.min(accepted, 1);
            int gameplayFrames = accepted - data;
            event.addProperty("nextCount", gameplayFrames / 3);
            event.addProperty("moveCount", (gameplayFrames + 2) / 3);
            event.addProperty("deltaCount", (gameplayFrames + 1) / 3);
            event.addProperty("dataWrites", data);
            event.addProperty("importedWrites", importedWrites.get());
            event.addProperty("wireWrites", accepted);
            event.addProperty("desktopWrites", desktopWrites.get());
            event.addProperty("verifiedWrites", verifiedOperations);
        } else if (framework) {
            event.addProperty("nextCount", accepted / 3);
            event.addProperty("moveCount", (accepted + 2) / 3);
            event.addProperty("deltaCount", (accepted + 1) / 3);
            event.addProperty("wireWrites", accepted);
            event.addProperty("desktopWrites", desktopWrites.get());
            event.addProperty("verifiedWrites", verifiedOperations);
        } else if (gameplay || datastore) {
            event.addProperty("nextCount", gameplay && accepted == 5 ? 1 : 0);
            event.addProperty("moveCount", gameplay ? Math.min(accepted, 4) : 0);
            event.addProperty("dataCount", datastore ? accepted : 0);
            event.addProperty("importCount", importedWrites.get());
            event.addProperty("wireWrites", accepted);
            event.addProperty("desktopWrites", desktopWrites.get());
            event.addProperty("verifiedWrites", verifiedOperations);
        } else {
            event.addProperty("nextCount", encounter || chase ? accepted / 2 : Math.min(accepted, 1));
            event.addProperty("moveCount", encounter || chase ? (accepted + 1) / 2 : Math.max(accepted - 1, 0));
            if (chase) {
                event.addProperty("wireWrites", accepted);
                event.addProperty("desktopWrites", desktopWrites.get());
                event.addProperty("verifiedWrites", verifiedOperations);
            }
        }
    }

    private static ZoneDto settle(ZoneDto expected, boolean withRemote, int writes) throws Exception {
        ZoneDto last = null;
        // Repeated bounded EDT observations also detect delayed local work and unrelated changes.
        for (int i = 0; i < (encounter || chase || gameplay ? 2 : 6); i++) {
            Thread.sleep(250);
            var data = new DataStoreManager().toDto().get(5, TimeUnit.SECONDS);
            if (linked) LinkedFixture.assertData(data, Math.min(writes, LinkedFixture.DATA_COUNT));
            else if (datastore) DatastoreFixture.assertData(data, combined ? writes >= 1 : writes == 1);
            else require(dataBaseline.equals(data), "Unexpected native datastore changes");
            last = edt(() -> {
                require(rosterMatches(withRemote) && acceptedWrites.get() == writes && desktopWrites.get() == writes
                                && importedWrites.get() == (linked ? Math.min(writes, LinkedFixture.DATA_COUNT)
                                : datastore && writes > 0 ? 1 : 0),
                        "Unexpected roster or write count");
                require(policyBaseline.equals(MapTool.getServer().getPolicy().toDto()), "Unexpected server policy changes");
                var campaign = MapTool.getServer().getCampaign().toDto();
                modelCheck = "server-campaign";
                if (linked) {
                    var expectedCampaign = linkedExpectedCampaigns.get(writes);
                    LinkedFixture.assertCampaign(expectedCampaign, campaign);
                    modelCheck = "desktop-campaign";
                    if (restricted) restrictedEvidence.verifyDesktop(MapTool.getCampaign().toDto(), writes);
                    else LinkedFixture.assertCampaign(expectedLinkedDesktopCampaign(expectedCampaign, writes),
                                MapTool.getCampaign().toDto());
                    modelCheck = null;
                    // Evidence comes from the observed authoritative DTO after both independent
                    // model comparisons, including both linked off-map tokens and the decoy.
                    linkedSettledCampaign = campaign;
                    return LinkedFixture.zone(campaign, VanillaFixture.MAP_ID);
                }
                assertCampaign(campaign, expected);
                if (gameplay || datastore || framework) {
                    modelCheck = "desktop-campaign";
                    assertDesktop(expected, writes);
                }
                modelCheck = null;
                return campaign.getZones(0);
            });
        }
        return last;
    }

    private static void assertDesktop(ZoneDto serverExpected, int writes) {
        var expected = framework ? expectedFrameworkDesktopZone(serverExpected, desktopBaseline,
                combined ? Math.max(0, writes - 1) : writes)
                : expectedDesktopZone(serverExpected, desktopBaseline, writes, datastore);
        assertCampaign(MapTool.getCampaign().toDto(), expected);
    }

    private static ZoneDto expectedDesktopBaseline() {
        var source = framework ? ChaseFixture.initialZone() : VanillaFixture.initialZone();
        var baseline = source.toBuilder();
        // Pinned Zone(Zone, true) calls getExposedAreaMetaData on the original
        // for each token before copying it. The getter creates empty history in
        // the source, while exposeArea ignores it in the server copy. Expect
        // exactly these fixture-defined keys and the native empty area encoding.
        for (var token : source.getTokensList()) {
            baseline.putExposedAreaMeta(token.getExposedAreaGuid(), source.getExposedArea());
        }
        return baseline.build();
    }

    private static CampaignDto linkedDesktopBaseline(CampaignDto source) {
        var campaign = source.toBuilder();
        for (int index = 0; index < campaign.getZonesCount(); index++) {
            var zone = campaign.getZones(index).toBuilder();
            for (var token : zone.getTokensList()) {
                // Zone's copy constructor calls getExposedAreaMetaData on the
                // source, creating empty token histories even with global fog.
                zone.putExposedAreaMeta(token.getExposedAreaGuid(),
                        net.rptools.maptool.server.Mapper.map(new java.awt.geom.Area()));
            }
            campaign.setZones(index, zone);
        }
        return campaign.build();
    }

    private static CampaignDto expectedLinkedDesktopCampaign(CampaignDto server, int writes) {
        // The desktop and server have distinct native exposure identities after host copy.
        // A complete movement publication adopts the server token identity. Narrow token
        // deltas leave the local exposure identity and per-map metadata unchanged.
        var expected = server.toBuilder();
        for (int zoneIndex = 0; zoneIndex < expected.getZonesCount(); zoneIndex++) {
            var zone = expected.getZones(zoneIndex).toBuilder();
            var baseline = LinkedFixture.zone(linkedDesktopBaseline, zone.getId());
            zone.clearExposedAreaMeta().putAllExposedAreaMeta(baseline.getExposedAreaMetaMap());
            for (int tokenIndex = 0; tokenIndex < zone.getTokensCount(); tokenIndex++) {
                var token = zone.getTokens(tokenIndex);
                boolean published = writes > LinkedFixture.DATA_COUNT && VanillaFixture.MAP_ID.equals(zone.getId())
                        && ChaseFixture.turn(0).tokenId().equals(token.getId());
                if (!published) {
                    zone.setTokens(tokenIndex, token.toBuilder().setExposedAreaGuid(
                            VanillaFixture.token(baseline, token.getId()).getExposedAreaGuid()));
                }
            }
            expected.setZones(zoneIndex, zone);
        }
        return expected.build();
    }

    private static ZoneDto expectedDesktopZone(ZoneDto serverExpected, ZoneDto desktopBaseline,
                                               int writes, boolean datastore) {
        // The desktop retains the pre-copy campaign at startup. Unpublished tokens keep
        // their original exposure GUIDs. Published token DTOs are received intact by both
        // native models, so the desktop must adopt their authoritative wire identities.
        // Zone.putToken does not replace or prune the separate exposure history map.
        var expected = serverExpected.toBuilder().clearExposedAreaMeta()
                .putAllExposedAreaMeta(desktopBaseline.getExposedAreaMetaMap());
        for (int i = 0; i < expected.getTokensCount(); i++) {
            var token = expected.getTokens(i);
            if (datastore || writes == 0 || !VanillaFixture.FIRST_ID.equals(token.getId())) {
                expected.setTokens(i, token.toBuilder().setExposedAreaGuid(
                        VanillaFixture.token(desktopBaseline, token.getId()).getExposedAreaGuid()));
            }
        }
        return expected.build();
    }

    private static ZoneDto expectedFrameworkDesktopZone(ZoneDto serverExpected, ZoneDto desktopBaseline, int writes) {
        // Each complete PutToken adopts the wire's exposure GUID, while a narrow delta
        // leaves exposure metadata intact. The desktop's separate exposure-history map
        // retains its original keys, including actors that have since moved.
        var expected = serverExpected.toBuilder().clearExposedAreaMeta()
                .putAllExposedAreaMeta(desktopBaseline.getExposedAreaMetaMap());
        int moved = Math.min(ChaseFixture.ACTOR_IDS.size(), (writes + 2) / 3);
        for (int index = 0; index < expected.getTokensCount(); index++) {
            var token = expected.getTokens(index);
            if (ChaseFixture.ACTOR_IDS.indexOf(token.getId()) >= moved) {
                expected.setTokens(index, token.toBuilder().setExposedAreaGuid(
                        VanillaFixture.token(desktopBaseline, token.getId()).getExposedAreaGuid()));
            }
        }
        return expected.build();
    }

    private static <T> T edt(Callable<T> work) throws Exception {
        var future = new FutureTask<>(work);
        EventQueue.invokeLater(future);
        return future.get(10, TimeUnit.SECONDS);
    }

    // An in-memory vanilla case has no permitted file load, library registration,
    // data imports, hooks or peer execution at any phase, including startup.
    public static void requireFileLoad(File file) { abort("campaign file loading is disabled"); }
    public static void campaignLoaded() { abort("unexpected campaign file load completed"); }
    public static void requireInitialized(String namespace) { abort("library registration is disabled"); }
    public static void callbackScheduled() { abort("unexpected callback"); }
    public static void callbackFinished(Throwable error) { abort("unexpected callback completion", error); }
    public static void blockedPeer(String kind) { abort("unexpected peer execution"); }
    public static void blockExecFunction(String name, List<Object> arguments, boolean deferred, Collection<String> targets) {
        abort("unexpected peer function execution");
    }
    public static void blockedGameplay() { abort("unexpected gameplay callback"); }
    public static void hostDataImported(UpdateDataMsg message) {
        try {
            if (linked) {
                int previous = importedWrites.get();
                int next = previous + 1;
                require(activeWriter() && armedOperation == LinkedFixture.DATA_COUNT && verifiedOperations == 0
                        && next <= LinkedFixture.DATA_COUNT && acceptedWrites.get() >= next && desktopWrites.get() == next
                        && LinkedFixture.update(next).getUpdateDataMsg().equals(message), "Unexpected linked data import");
                LinkedFixture.assertData(new DataStoreManager().toDto().get(5, TimeUnit.SECONDS), next);
                require(importedWrites.compareAndSet(previous, next), "Repeated linked data import");
                return;
            }
            require(datastore && activeWriter() && armedOperation == 1 && acceptedWrites.get() == 1
                    && desktopWrites.get() == 1 && importedWrites.get() == 0
                    && DatastoreFixture.update().getUpdateDataMsg().equals(message), "Unexpected data import");
            DatastoreFixture.assertData(new DataStoreManager().toDto().get(5, TimeUnit.SECONDS), true);
            require(importedWrites.compareAndSet(0, 1), "Repeated data import");
        } catch (Exception error) {
            abort("unexpected data import", error);
        }
    }
    public static void hostMessageFailed(Exception error) { abort("native desktop message failed", error); }
    public static void applicationMessage(String key, Throwable cause) { abort("unexpected application message", cause); }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }

    private static JsonObject event(String type) {
        var event = new JsonObject();
        event.addProperty("type", type);
        return event;
    }

    private static JsonObject named(String type) {
        var event = event(type);
        event.addProperty("name", sessionName);
        return event;
    }

    private static JsonObject evidence(String type, ZoneDto zone) throws Exception {
        var event = event(type);
        if (linked) addLinkedCampaignEvidence(event, linkedSettledCampaign);
        else event.addProperty("zoneSha256", VanillaFixture.zoneSha256(zone));
        if (datastore) writeDataEvidence(event);
        return event;
    }

    private static void addLinkedCampaignEvidence(JsonObject event, CampaignDto campaign) {
        var maps = new JsonObject();
        for (String mapId : LinkedFixture.MAP_IDS) {
            maps.addProperty(mapId, VanillaFixture.zoneSha256(LinkedFixture.zone(campaign, mapId)));
        }
        event.addProperty("zoneSha256", maps.get(VanillaFixture.MAP_ID).getAsString());
        event.add("mapSha256", maps);
    }

    private static JsonObject armedEvidence(String type, ZoneDto zone, int step) throws Exception {
        var event = linked || combined && step == 0 ? evidence(type, zone) : named(type);
        if (restricted && step > 0) event.add("gameplay", restrictedEvidence.schedule().get(step - 1));
        if (linked || combined && step == 0) {
            event.addProperty("name", sessionName);
            writeCounts(event);
        }
        if (encounter || chase || gameplay || datastore) event.addProperty("step", step);
        return event;
    }

    private static JsonObject verifiedEvidence(String type, ZoneDto zone, int step) throws Exception {
        var event = evidence(type, zone);
        if (combined && step == 0) event.addProperty("name", sessionName);
        if (encounter || chase || gameplay || datastore) event.addProperty("step", step);
        if (gameplay || datastore || chase) writeCounts(event);
        return event;
    }

    private static JsonObject departureEvidence() {
        var event = named("clientDeparted");
        event.addProperty("rosterCount", 1);
        event.addProperty("getZoneCount", reads.get());
        if (gameplay || datastore || chase) {
            event.addProperty("writesComplete", completeWrites());
            writeCounts(event);
        }
        if (combined) writeDataEvidence(event);
        if (linked && completeWrites()) addLinkedCampaignEvidence(event, linkedSettledCampaign);
        return event;
    }

    private static void writeDataEvidence(JsonObject event) {
        if (linked) {
            int count = importedWrites.get();
            event.addProperty("dataChanged", count > 0);
            event.addProperty("dataSha256", LinkedFixture.digest(count));
            return;
        }
        boolean changed = importedWrites.get() == 1;
        event.addProperty("dataChanged", changed);
        event.addProperty("dataSha256", DatastoreFixture.digest(changed));
    }

    private static synchronized void write(JsonObject event) {
        try {
            Files.writeString(report, event + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        } catch (Exception error) {
            System.err.println("Isolated mutation host could not record evidence");
            Runtime.getRuntime().halt(1);
        }
    }

    public static void abort(String reason) { abort(reason, null); }

    public static void abort(String reason, Throwable error) {
        if (failed.compareAndSet(false, true)) {
            var event = event("failure");
            event.addProperty("stage", stage);
            if (modelCheck != null) event.addProperty("modelCheck", modelCheck);
            event.addProperty("reason", reason);
            event.addProperty("admissionCount", admissions.get());
            event.addProperty("departureCount", departures.get());
            writeCounts(event);
            if (error != null) {
                Throwable cause = error;
                for (int i = 0; i < 5 && cause.getCause() != null; i++) cause = cause.getCause();
                event.addProperty("errorType", cause.getClass().getName());
                var fields = fixtureFieldPaths(cause);
                if (fields != null) event.addProperty("fieldPaths", fields);
                var frames = new java.util.StringJoiner(" ");
                for (var frame : cause.getStackTrace()) {
                    if (frames.length() > 550) break;
                    frames.add(frame.getClassName() + "." + frame.getMethodName() + ":" + frame.getLineNumber());
                }
                event.addProperty("trace", frames.toString());
            }
            if (reportCreated) write(event);
            System.err.println("Isolated mutation host stopped: " + reason);
        }
        Runtime.getRuntime().halt(1);
    }

    // Only the known fixture comparator may supply field-path diagnostics. The
    // complete exception message and all protobuf values remain private.
    private static String fixtureFieldPaths(Throwable cause) {
        var frames = cause.getStackTrace();
        if (frames.length == 0 || !VanillaFixture.class.getName().equals(frames[0].getClassName())
                || !"assertMessage".equals(frames[0].getMethodName())) return null;
        String message = cause.getMessage();
        if (message == null) return null;
        int start = message.lastIndexOf(" (fields: ");
        if (start < 0 || !message.endsWith(")")) return null;
        String paths = message.substring(start + " (fields: ".length(), message.length() - 1);
        var individual = paths.split(", ", -1);
        if (individual.length > 8 || paths.length() > 512) return null;
        for (var path : individual) {
            if (!path.matches("[a-z][a-z0-9_]*(?:\\[[0-9]+\\])?(?:\\.[a-z][a-z0-9_]*(?:\\[[0-9]+\\])?)*")) return null;
        }
        return paths;
    }

    /** Exercise the same pure wire predicates used by the host before native dispatch. */
    public static final class PolicyTests {
        public static void main(String[] args) throws Exception {
            IsolatedNetworkGuard.requireMode("offline");
            require(args.length == 0, "Unexpected policy test arguments");
            var init = InitiativeListDto.newBuilder().setZoneId("map").setCurrent(1).setRound(1);
            var next = Message.newBuilder().setUpdateInitiativeMsg(UpdateInitiativeMsg.newBuilder().setList(init)).build();
            var token = TokenDto.newBuilder().setId("token").setX(100).setY(50)
                    .setLastPath(PathDto.newBuilder().addCells(IntPointDto.newBuilder().setX(1).setY(1))
                            .addCells(IntPointDto.newBuilder().setX(2).setY(1)));
            var move = Message.newBuilder().setPutTokenMsg(PutTokenMsg.newBuilder().setZoneGuid("map").setToken(token)).build();
            var wrongMap = Message.newBuilder().setPutTokenMsg(move.getPutTokenMsg().toBuilder().setZoneGuid("other")).build();
            var wrongTarget = Message.newBuilder().setPutTokenMsg(move.getPutTokenMsg().toBuilder()
                    .setToken(token.clone().setId("another"))).build();
            var changedPosition = Message.newBuilder().setPutTokenMsg(move.getPutTokenMsg().toBuilder()
                    .setToken(token.clone().setX(200))).build();
            var changedPath = Message.newBuilder().setPutTokenMsg(move.getPutTokenMsg().toBuilder()
                    .setToken(token.clone().clearLastPath())).build();
            var changedNext = Message.newBuilder().setUpdateInitiativeMsg(next.getUpdateInitiativeMsg().toBuilder()
                    .setList(init.clone().setRound(2))).build();
            var read = Message.newBuilder().setGetZoneMsg(GetZoneMsg.newBuilder().setZoneGuid("map")).build();
            var readWrongMap = Message.newBuilder().setGetZoneMsg(GetZoneMsg.newBuilder().setZoneGuid("other")).build();
            var frames = List.of(next, move);
            require(validIdentity(2, false, WRITER, WRITER, true), "Valid writer role rejected");
            require(!validIdentity(2, false, WRITER, WRITER, false), "Player role accepted");
            require(!validIdentity(2, false, WRITER, OBSERVER, true), "Wrong session identity accepted");
            require(!validIdentity(2, true, WRITER, WRITER, true), "Repeated admission accepted");
            require(!validIdentity(1, false, WRITER, WRITER, true), "Partial handshake accepted");
            require(permittedWrite(0, 1, 0, frames, next.toByteArray(), next), "Authorized Next rejected");
            require(permittedWrite(0, 2, 1, frames, move.toByteArray(), move), "Authorized move rejected");
            require(!permittedWrite(0, 0, 0, frames, next.toByteArray(), next), "Unarmed write accepted");
            require(!permittedWrite(1, 1, 0, frames, next.toByteArray(), next), "Observer write accepted");
            require(!permittedWrite(1, 2, 1, frames, move.toByteArray(), move), "Observer move accepted");
            require(!permittedWrite(0, 1, 1, frames, next.toByteArray(), next), "Next replay accepted");
            require(!permittedWrite(0, 2, 2, frames, move.toByteArray(), move), "Move replay accepted");
            require(!permittedWrite(0, 1, 0, frames, move.toByteArray(), move), "Unexpected operation accepted");
            require(!permittedWrite(0, 2, 1, frames, next.toByteArray(), next), "Out-of-order write accepted");
            for (var bad : List.of(wrongMap, wrongTarget, changedPosition, changedPath, read)) {
                require(!permittedWrite(0, 2, 1, frames, bad.toByteArray(), bad), "Unexpected move accepted");
            }
            require(!permittedWrite(0, 1, 0, frames, changedNext.toByteArray(), changedNext), "Changed Next accepted");
            require(!permittedWrite(0, 1, 0, frames, move.toByteArray(), next), "Wrong wire bytes accepted");
            require(matches(read, read.toByteArray(), read), "Canonical zone read rejected");
            require(!matches(read, readWrongMap.toByteArray(), readWrongMap), "Wrong read target accepted");
            encounterPolicyTests();
            chasePolicyTests();
            frameworkPolicyTests();
            combinedPolicyTests();
            linkedPolicyTests();
            gameplayPolicyTests();
            datastorePolicyTests();
            desktopBaselineTests();
            combinedReportTests();
            linkedDesktopAndReportTests();
            System.out.println("Isolated mutation host policy tests passed");
        }

        public static final class RestrictedPolicyTests {
            public static void main(String[] args) {
                IsolatedNetworkGuard.requireMode("offline");
                require(args.length == 0, "Unexpected restricted test arguments");
                restrictedPolicyTests();
                System.out.println("PASS restricted synthetic host policy");
            }
        }

        private static void restrictedPolicyTests() {
            restrictedTargetTests();
            var source = RestrictedFixture.initialCampaign();
            var desktop = linkedDesktopBaseline(source);
            var active = LinkedFixture.zone(desktop, VanillaFixture.MAP_ID);
            require(!net.rptools.maptool.server.Mapper.map(active.getExposedArea()).isEmpty()
                    && active.getExposedAreaMetaCount() == active.getTokensCount()
                    && active.getExposedAreaMetaMap().values().stream()
                            .allMatch(area -> net.rptools.maptool.server.Mapper.map(area).isEmpty()),
                    "Desktop copied global exposure into individual histories");

            var first = ChaseFixture.ACTOR_IDS.getFirst();
            var actor = VanillaFixture.token(active, first).toBuilder().setExposedAreaGuid("new-id").build();
            var server = source.toBuilder();
            var serverZone = LinkedFixture.zone(source, VanillaFixture.MAP_ID);
            server.getZonesBuilder(source.getZonesList().indexOf(serverZone))
                    .setTokens(serverZone.getTokensList().indexOf(VanillaFixture.token(serverZone, first)), actor);
            var put = Message.newBuilder().setPutTokenMsg(PutTokenMsg.newBuilder()
                    .setZoneGuid(VanillaFixture.MAP_ID).setToken(actor)).build();
            var result = RestrictedHostEvidence.project(desktop, server.build(), put);
            var after = LinkedFixture.zone(result, VanillaFixture.MAP_ID);
            require(VanillaFixture.token(after, first).equals(actor)
                            && after.getExposedAreaMetaMap().equals(active.getExposedAreaMetaMap()),
                    "Restricted desktop did not preserve exposure identities");

            restricted = linked = true;
            try {
                require(approvalCount() == 20 && operationCount() == 150 && framesAfterStep(0) == 2
                        && framesAfterStep(20) == 150, "Unexpected restricted timeline");
                for (int step = 1; step <= 20; step++) {
                    int size = switch (step) {
                        case 2, 12 -> 18;
                        case 3, 13 -> 4;
                        default -> step % 2 == 0 ? 12 : 1;
                    };
                    require(framesAfterStep(step) - framesAfterStep(step - 1) == size,
                            "Unexpected restricted frame group");
                }
                var messages = net.rptools.maptool.headless.RestrictedChat.envelopes(first);
                var notGm = messages.getFirst();
                var gm = messages.getLast();
                require(permittedArmedWrite(0, 0, 2, 0, messages, notGm.toByteArray(), notGm)
                                && !permittedArmedWrite(0, 0, 2, 0, messages, gm.toByteArray(), gm)
                                && !permittedArmedWrite(0, 0, 1, 1, messages, gm.toByteArray(), gm)
                                && !permittedArmedWrite(1, 0, 2, 1, messages, gm.toByteArray(), gm)
                                && !permittedArmedWrite(0, 0, 2, 1, messages, notGm.toByteArray(), gm),
                        "Restricted recipient, ordering or arm checks failed");
            } finally {
                restricted = linked = false;
            }
        }

        private static Message target(String map, String token, TokenUpdateDto kind) {
            return Message.newBuilder().setUpdateTokenPropertyMsg(UpdateTokenPropertyMsg.newBuilder()
                    .setZoneGuid(map).setTokenGuid(token).setProperty(kind)).build();
        }

        private static void restrictedTargetTests() {
            var targets = new RestrictedHostEvidence.Targets();
            var master = target(RestrictedFixture.MASTER_MAP_ID, RestrictedFixture.MASTER_ID, TokenUpdateDto.setState);
            var copy = target(RestrictedFixture.COPY_MAP_ID, RestrictedFixture.COPY_ID, TokenUpdateDto.setState);
            var next = Message.newBuilder().setUpdateInitiativeMsg(UpdateInitiativeMsg.getDefaultInstance()).build();
            for (int turn = 1; turn <= 10; turn++) {
                var actor = ChaseFixture.ACTOR_IDS.get(turn % 5);
                var state = target(VanillaFixture.MAP_ID, actor, TokenUpdateDto.setState);
                for (int i = 0; i < 6; i++) {
                    require(turn % 5 == 1 ? targets.record(master) && targets.record(copy) : targets.record(state),
                            "Restricted target rejected");
                }
                require(!targets.closed(), "Partial restricted turn accepted");
                for (int i = 0; i < 3; i++) {
                    require(targets.record(target(VanillaFixture.MAP_ID, actor, TokenUpdateDto.setProperty)),
                            "Restricted actor counter rejected");
                }
                require(targets.record(next) && targets.closed(), "Complete restricted turn rejected");
            }
            require(targets.encounterState == 48 && targets.encounterProperty == 30 && targets.masterState == 12
                    && targets.copyState == 12 && targets.decoy == 0, "Wrong restricted target totals");
            var invalid = new RestrictedHostEvidence.Targets();
            require(!invalid.record(target(RestrictedFixture.MASTER_MAP_ID, RestrictedFixture.COPY_ID, TokenUpdateDto.setState))
                    && !invalid.record(target(VanillaFixture.MAP_ID, RestrictedFixture.PC, TokenUpdateDto.setState))
                    && !invalid.record(target(RestrictedFixture.COPY_MAP_ID, RestrictedFixture.DECOY_ID, TokenUpdateDto.setState))
                    && invalid.decoy == 1 && !invalid.closed() && !new RestrictedHostEvidence.Targets().record(next),
                    "Restricted target mismatch accepted");
        }

        private static void desktopBaselineTests() {
            var initial = VanillaFixture.initialZone();
            var desktop = expectedDesktopBaseline();
            String first = VanillaFixture.token(initial, VanillaFixture.FIRST_ID).getExposedAreaGuid();
            String second = VanillaFixture.token(initial, VanillaFixture.SECOND_ID).getExposedAreaGuid();
            String extra = "A0000000000000000000000000000099";
            var empty = initial.getExposedArea();
            require(empty.equals(net.rptools.maptool.server.Mapper.map(new java.awt.geom.Area())),
                    "Unexpected native empty exposure history encoding");
            require(desktop.getExposedAreaMetaMap().equals(java.util.Map.of(first, empty, second, empty)),
                    "Unexpected desktop source history oracle");
            VanillaFixture.assertZone(initial, desktop.toBuilder().clearExposedAreaMeta().build());
            var nonempty = net.rptools.maptool.server.Mapper.map(
                    new java.awt.geom.Area(new java.awt.Rectangle(0, 0, 10, 10)));
            for (var altered : List.of(
                    desktop.toBuilder().clearExposedAreaMeta().putExposedAreaMeta(first, empty).build(),
                    desktop.toBuilder().clearExposedAreaMeta().putExposedAreaMeta(first, empty).putExposedAreaMeta(extra, empty).build(),
                    desktop.toBuilder().putExposedAreaMeta(extra, empty).build(),
                    desktop.toBuilder().putExposedAreaMeta(first, nonempty).build())) {
                boolean rejected = false;
                try { VanillaFixture.assertZone(desktop, altered); }
                catch (IllegalStateException difference) { rejected = true; }
                require(rejected, "Unexpected desktop exposure history accepted");
            }
            String hostedFirst = "A0000000000000000000000000000098";
            String hostedSecond = "A0000000000000000000000000000097";
            var hosted = initial.toBuilder().setTokens(0, initial.getTokens(0).toBuilder().setExposedAreaGuid(hostedFirst))
                    .setTokens(1, initial.getTokens(1).toBuilder().setExposedAreaGuid(hostedSecond)).build();
            VanillaFixture.assertBaseline(hosted);
            for (int writes = 0; writes <= 5; writes++) {
                var server = GameplayFixture.expectedZone(hosted, writes);
                var expected = expectedDesktopZone(server, desktop, writes, false);
                require(server.getExposedAreaMetaCount() == 0 && expected.getExposedAreaMetaMap().equals(desktop.getExposedAreaMetaMap()),
                        "Native server and desktop histories were not kept distinct");
                require(VanillaFixture.token(expected, VanillaFixture.FIRST_ID).getExposedAreaGuid()
                        .equals(writes == 0 ? first : hostedFirst), "Desktop actor exposure identity incorrect");
                require(VanillaFixture.token(expected, VanillaFixture.SECOND_ID).getExposedAreaGuid().equals(second),
                        "Unpublished desktop token exposure identity changed");
                var compare = expected.toBuilder().clearExposedAreaMeta();
                for (int i = 0; i < compare.getTokensCount(); i++) {
                    var token = compare.getTokens(i);
                    compare.setTokens(i, token.toBuilder().setExposedAreaGuid(
                            VanillaFixture.token(server, token.getId()).getExposedAreaGuid()));
                }
                VanillaFixture.assertZone(server, compare.build());
            }
            VanillaFixture.assertZone(desktop, expectedDesktopZone(hosted, desktop, 1, true));
        }

        private static void gameplayPolicyTests() {
            var baseline = VanillaFixture.initialZone();
            var frames = new ArrayList<Message>();
            for (int frame = 1; frame <= 5; frame++) frames.add(GameplayFixture.envelope(baseline, frame));
            int verified = 0;
            for (int last : List.of(2, 3, 4, 5)) {
                for (int sent = verified; sent < last; sent++) {
                    var correct = frames.get(sent);
                    require(permittedArmedWrite(0, verified, last, sent, frames, correct.toByteArray(), correct),
                            "Authorized gameplay frame rejected");
                    require(!permittedArmedWrite(1, verified, last, sent, frames, correct.toByteArray(), correct),
                            "Gameplay observer write accepted");
                    require(!permittedArmedWrite(0, verified, 0, sent, frames, correct.toByteArray(), correct),
                            "Unarmed gameplay write accepted");
                    for (int other = 0; other < frames.size(); other++) {
                        if (other == sent) continue;
                        var wrong = frames.get(other);
                        require(!permittedArmedWrite(0, verified, last, sent, frames, wrong.toByteArray(), wrong),
                                "Wrong gameplay frame accepted");
                        require(!permittedArmedWrite(0, verified, last, sent, frames, wrong.toByteArray(), correct),
                                "Wrong gameplay bytes accepted");
                    }
                }
                if (last < frames.size()) {
                    var next = frames.get(last);
                    require(!permittedArmedWrite(0, verified, last, last, frames, next.toByteArray(), next),
                            "Gameplay frame beyond current approval accepted");
                }
                verified = last;
            }
        }

        private static void datastorePolicyTests() {
            var update = DatastoreFixture.update();
            var expected = List.of(update);
            require(permittedArmedWrite(0, 0, 1, 0, expected, update.toByteArray(), update),
                    "Authorized changed datastore value rejected");
            require(!permittedArmedWrite(1, 0, 1, 0, expected, update.toByteArray(), update),
                    "Datastore observer write accepted");
            require(!permittedArmedWrite(0, 0, 0, 0, expected, update.toByteArray(), update),
                    "Unarmed datastore write accepted");
            require(!permittedArmedWrite(0, 1, 1, 0, expected, update.toByteArray(), update),
                    "Previously verified datastore write accepted");
            var prior = update.toBuilder().setUpdateDataMsg(update.getUpdateDataMsg().toBuilder()
                    .setValue(update.getUpdateDataMsg().getValue().toBuilder().setJsonValue(DatastoreFixture.BEFORE_JSON)))
                    .build();
            require(!permittedArmedWrite(0, 0, 1, 0, expected, prior.toByteArray(), prior),
                    "Unchanged datastore value accepted");
            require(!permittedArmedWrite(0, 0, 1, 0, expected, prior.toByteArray(), update),
                    "Wrong datastore wire bytes accepted");
        }

        private static void encounterPolicyTests() {
            var baseline = EncounterFixture.initialZone();
            var frames = new ArrayList<Message>();
            for (int step = 1; step <= EncounterFixture.OPERATION_COUNT; step++) {
                frames.add(EncounterFixture.envelope(baseline, step));
            }
            for (int step = 1; step <= frames.size(); step++) {
                var frame = frames.get(step - 1);
                require(permittedWrite(0, step, step - 1, frames, frame.toByteArray(), frame),
                        "Authorized encounter operation rejected");
                require(!permittedWrite(0, 0, step - 1, frames, frame.toByteArray(), frame),
                        "Unarmed encounter write accepted");
                require(!permittedWrite(1, step, step - 1, frames, frame.toByteArray(), frame),
                        "Encounter observer write accepted");
                require(!permittedWrite(0, step, step, frames, frame.toByteArray(), frame),
                        "Encounter replay accepted");
                for (int other = 0; other < frames.size(); other++) {
                    if (other == step - 1) continue;
                    var wrongFrame = frames.get(other);
                    require(!permittedWrite(0, step, step - 1, frames, wrongFrame.toByteArray(), wrongFrame),
                            "Out-of-order encounter write accepted");
                    require(!permittedWrite(0, step, step - 1, frames, wrongFrame.toByteArray(), frame),
                            "Noncanonical encounter wire bytes accepted");
                }
            }
            var laterMove = frames.get(10).getPutTokenMsg();
            var oldMove = frames.getFirst().getPutTokenMsg();
            var staleHistory = Message.newBuilder().setPutTokenMsg(laterMove.toBuilder()
                    .setToken(laterMove.getToken().toBuilder().setLastX(oldMove.getToken().getLastX())
                            .setLastPath(oldMove.getToken().getLastPath()))).build();
            require(!permittedWrite(0, 11, 10, frames, staleHistory.toByteArray(), staleHistory),
                    "Second-round move with stale history accepted");
        }

        private static void chasePolicyTests() {
            var baseline = ChaseFixture.initialZone();
            var frames = new ArrayList<Message>();
            for (int step = 1; step <= ChaseFixture.OPERATION_COUNT; step++) {
                frames.add(ChaseFixture.envelope(baseline, step));
            }
            for (int sent = 0; sent < frames.size(); sent++) {
                var frame = frames.get(sent);
                int armed = sent + 1;
                require(permittedArmedWrite(0, sent, armed, sent, frames, frame.toByteArray(), frame),
                        "Authorized chase operation rejected");
                require(!permittedArmedWrite(1, sent, armed, sent, frames, frame.toByteArray(), frame),
                        "Chase observer write accepted");
                require(!permittedArmedWrite(0, sent, 0, sent, frames, frame.toByteArray(), frame),
                        "Unarmed chase write accepted");
                require(!permittedArmedWrite(0, armed, armed, sent, frames, frame.toByteArray(), frame),
                        "Previously verified chase write accepted");
                for (int other = 0; other < frames.size(); other++) {
                    if (other == sent) continue;
                    var wrong = frames.get(other);
                    require(!permittedArmedWrite(0, sent, armed, sent, frames, wrong.toByteArray(), wrong),
                            "Out-of-order chase write accepted");
                    require(!permittedArmedWrite(0, sent, armed, sent, frames, wrong.toByteArray(), frame),
                            "Wrong chase frame bytes accepted");
                }
            }
            var frame = frames.get(10);
            var move = frame.getPutTokenMsg();
            var token = move.getToken();
            var path = token.getLastPath();
            List<TokenDto> changed = List.of(
                    token.toBuilder().setX(token.getX() + 50).build(),
                    token.toBuilder().setLastY(token.getLastY() - 50).build(),
                    token.toBuilder().clearLastPath().build(),
                    token.toBuilder().setLastPath(path.toBuilder().setCells(1, path.getCells(0))).build(),
                    token.toBuilder().setLastPath(frames.getFirst().getPutTokenMsg().getToken().getLastPath()).build(),
                    token.toBuilder().setName("Unexpected actor data").build());
            for (var alteredToken : changed) {
                var wrong = frame.toBuilder().setPutTokenMsg(move.toBuilder().setToken(alteredToken)).build();
                require(!permittedArmedWrite(0, 10, 11, 10, frames, wrong.toByteArray(), wrong),
                        "Changed chase movement frame accepted");
            }
        }

        private static void frameworkPolicyTests() {
            var baseline = ChaseFixture.initialZone();
            var frames = new ArrayList<Message>();
            for (int frame = 1; frame <= FrameworkPursuitFixture.FRAME_COUNT; frame++) {
                frames.add(FrameworkPursuitFixture.envelope(baseline, frame));
            }
            int before = 0;
            for (int step = 1; step <= FrameworkPursuitFixture.OPERATION_COUNT; step++) {
                int last = FrameworkPursuitFixture.framesAfterStep(step);
                require(last - before == (step % 2 == 1 ? 1 : 2), "Unexpected framework group size");
                for (int sent = before; sent < last; sent++) {
                    var correct = frames.get(sent);
                    require(permittedArmedWrite(0, before, last, sent, frames, correct.toByteArray(), correct),
                            "Authorized framework pursuit frame rejected");
                    require(!permittedArmedWrite(1, before, last, sent, frames, correct.toByteArray(), correct),
                            "Framework pursuit observer write accepted");
                    require(!permittedArmedWrite(0, before, 0, sent, frames, correct.toByteArray(), correct),
                            "Unarmed framework pursuit write accepted");
                    for (int other = 0; other < frames.size(); other++) {
                        if (other == sent) continue;
                        var wrong = frames.get(other);
                        require(!permittedArmedWrite(0, before, last, sent, frames, wrong.toByteArray(), wrong),
                                "Out-of-order framework pursuit write accepted");
                        require(!permittedArmedWrite(0, before, last, sent, frames, wrong.toByteArray(), correct),
                                "Wrong framework pursuit frame bytes accepted");
                    }
                }
                if (last < frames.size()) {
                    var next = frames.get(last);
                    require(!permittedArmedWrite(0, before, last, last, frames, next.toByteArray(), next),
                            "Framework pursuit frame beyond current approval accepted");
                }
                before = last;
            }
            // Construct a distinct hosted exposure GUID for each actor and compare
            // the desktop oracle throughout both rounds, including delta-only prefixes.
            var desktop = baseline.toBuilder();
            var hosted = baseline.toBuilder();
            for (int i = 0; i < baseline.getTokensCount(); i++) {
                var token = baseline.getTokens(i);
                desktop.putExposedAreaMeta(token.getExposedAreaGuid(), baseline.getExposedArea());
                hosted.setTokens(i, token.toBuilder().setExposedAreaGuid(
                        "B000000000000000000000000000000" + i));
            }
            for (int writes = 0; writes <= FrameworkPursuitFixture.FRAME_COUNT; writes++) {
                var server = FrameworkPursuitFixture.expectedZone(hosted.build(), writes);
                var expected = expectedFrameworkDesktopZone(server, desktop.build(), writes);
                require(expected.getExposedAreaMetaMap().equals(desktop.getExposedAreaMetaMap()),
                        "Unexpected framework desktop exposure history change");
                var normalized = expected.toBuilder().clearExposedAreaMeta();
                for (int actor = 0; actor < expected.getTokensCount(); actor++) {
                    var token = expected.getTokens(actor);
                    var hostToken = VanillaFixture.token(server, token.getId());
                    require(token.getExposedAreaGuid().equals((writes + 2) / 3 > actor
                                    ? hostToken.getExposedAreaGuid() : desktop.getTokens(actor).getExposedAreaGuid()),
                            "Unexpected framework desktop exposure identity");
                    normalized.setTokens(actor, token.toBuilder().setExposedAreaGuid(hostToken.getExposedAreaGuid()));
                }
                VanillaFixture.assertZone(server, normalized.build());
            }
        }

        private static void combinedPolicyTests() {
            var baseline = ChaseFixture.initialZone();
            var frames = new ArrayList<Message>();
            var data = DatastoreFixture.update();
            frames.add(data);
            for (int frame = 1; frame <= FrameworkPursuitFixture.FRAME_COUNT; frame++) {
                frames.add(FrameworkPursuitFixture.envelope(baseline, frame));
            }
            require(permittedArmedWrite(0, 0, 1, 0, frames, data.toByteArray(), data),
                    "Combined ordinary prefix rejected");
            var firstMove = frames.get(1);
            require(!permittedArmedWrite(0, 0, 1, 0, frames, firstMove.toByteArray(), firstMove)
                    && !permittedArmedWrite(0, 0, 1, 1, frames, firstMove.toByteArray(), firstMove),
                    "Gameplay allowed under ordinary authorization");
            int before = 1;
            for (int step = 1; step <= FrameworkPursuitFixture.OPERATION_COUNT; step++) {
                int last = 1 + FrameworkPursuitFixture.framesAfterStep(step);
                for (int sent = before; sent < last; sent++) {
                    var correct = frames.get(sent);
                    require(permittedArmedWrite(0, before, last, sent, frames, correct.toByteArray(), correct)
                                    && !permittedArmedWrite(0, before, last, sent, frames, data.toByteArray(), data),
                            "Combined gameplay sequence or repeated data guard failed");
                    require(!permittedArmedWrite(1, before, last, sent, frames, correct.toByteArray(), correct),
                            "Combined observer write accepted");
                }
                before = last;
            }
            require(before == frames.size() && frames.size() == 31, "Combined frame count mismatch");
        }

        private static void linkedPolicyTests() {
            var baseline = LinkedFixture.initialCampaign();
            var frames = new ArrayList<Message>();
            for (int i = 1; i <= LinkedFixture.DATA_COUNT; i++) frames.add(LinkedFixture.update(i));
            for (int i = 1; i <= LinkedFixture.FRAME_COUNT; i++) frames.add(LinkedFixture.envelope(baseline, i));
            require(frames.size() == 8, "Unexpected linked fixture frame count");
            int before = 0;
            for (int end : List.of(2, 3, 8)) {
                for (int i = before; i < end; i++) {
                    var frame = frames.get(i);
                    require(permittedArmedWrite(0, before, end, i, frames, frame.toByteArray(), frame)
                                    && !permittedArmedWrite(1, before, end, i, frames, frame.toByteArray(), frame),
                            "Linked writer or observer admission differed");
                    if (i + 1 < frames.size()) {
                        var wrongOrder = frames.get(i + 1);
                        require(!permittedArmedWrite(0, before, end, i, frames, wrongOrder.toByteArray(), wrongOrder),
                                "Out-of-order linked wire frame accepted");
                    }
                }
                if (end < frames.size()) {
                    var future = frames.get(end);
                    require(!permittedArmedWrite(0, before, end, end, frames, future.toByteArray(), future),
                            "Future linked operation accepted before authorization");
                }
                before = end;
            }
            var mapFrames = List.of(LinkedFixture.MASTER_MAP_ID, LinkedFixture.COPY_MAP_ID, VanillaFixture.MAP_ID)
                    .stream().map(IsolatedHost::mapReadFrame).toList();
            for (int read = 0; read < 7; read++) {
                var expected = mapFrames.get(read % 3);
                var wrong = mapFrames.get((read + 1) % 3);
                require(permittedLinkedRead(0, read, mapFrames, expected.toByteArray(), expected)
                                && !permittedLinkedRead(0, read, mapFrames, wrong.toByteArray(), wrong)
                                && permittedLinkedRead(1, read, mapFrames, expected.toByteArray(), expected) == (read < 3),
                        "Unexpected linked map read group admission");
            }
            var activeRead = mapFrames.get(2);
            require(permittedLinkedRead(0, 509, mapFrames, activeRead.toByteArray(), activeRead),
                    "Last complete writer read group rejected");
            require(!permittedLinkedRead(0, 510, mapFrames, mapFrames.getFirst().toByteArray(), mapFrames.getFirst()),
                    "Incomplete additional writer read group admitted");
            byte[] repeated = new byte[activeRead.getSerializedSize() * 2];
            System.arraycopy(activeRead.toByteArray(), 0, repeated, 0, activeRead.getSerializedSize());
            System.arraycopy(activeRead.toByteArray(), 0, repeated, activeRead.getSerializedSize(), activeRead.getSerializedSize());
            require(!permittedLinkedRead(1, 2, mapFrames, repeated, activeRead), "Noncanonical linked map read accepted");
        }

        private static void linkedDesktopAndReportTests() throws Exception {
            require(!linked && !combined && acceptedWrites.get() == 0 && desktopWrites.get() == 0
                    && importedWrites.get() == 0 && verifiedOperations == 0, "Unexpected linked report test state");
            var source = LinkedFixture.initialCampaign();
            linkedDesktopBaseline = linkedDesktopBaseline(source);
            var copied = source.toBuilder();
            int identity = 1;
            for (int z = 0; z < copied.getZonesCount(); z++) {
                var zone = copied.getZones(z).toBuilder();
                for (int t = 0; t < zone.getTokensCount(); t++) {
                    zone.setTokens(t, zone.getTokens(t).toBuilder()
                            .setExposedAreaGuid("B" + String.format("%031X", identity++)));
                }
                copied.setZones(z, zone);
            }
            var baseline = copied.build();
            LinkedFixture.assertBaseline(baseline);
            linked = combined = framework = chase = ordinary = datastore = true;
            try {
                for (int writes : List.of(0, 2, 3, 8)) {
                    var server = LinkedFixture.expectedCampaign(baseline, Math.max(0, writes - 2));
                    var desktop = expectedLinkedDesktopCampaign(server, writes);
                    for (String mapId : LinkedFixture.MAP_IDS) {
                        var serverZone = LinkedFixture.zone(server, mapId);
                        var desktopZone = LinkedFixture.zone(desktop, mapId);
                        var initialDesktop = LinkedFixture.zone(linkedDesktopBaseline, mapId);
                        require(desktopZone.getExposedAreaMetaMap().equals(initialDesktop.getExposedAreaMetaMap()),
                                "Linked desktop map history changed");
                        var projected = desktopZone.toBuilder().clearExposedAreaMeta()
                                .putAllExposedAreaMeta(serverZone.getExposedAreaMetaMap());
                        for (int i = 0; i < desktopZone.getTokensCount(); i++) {
                            var token = desktopZone.getTokens(i);
                            var serverToken = VanillaFixture.token(serverZone, token.getId());
                            boolean moved = writes >= 3 && VanillaFixture.MAP_ID.equals(mapId)
                                    && ChaseFixture.turn(0).tokenId().equals(token.getId());
                            require(token.getExposedAreaGuid().equals(moved ? serverToken.getExposedAreaGuid()
                                            : VanillaFixture.token(initialDesktop, token.getId()).getExposedAreaGuid()),
                                    "Linked desktop token exposure identity changed without publication");
                            projected.setTokens(i, token.toBuilder().setExposedAreaGuid(serverToken.getExposedAreaGuid()));
                        }
                        VanillaFixture.assertZone(serverZone, projected.build());
                    }
                    linkedSettledCampaign = server;
                    int data = Math.min(writes, 2);
                    acceptedWrites.set(writes);
                    desktopWrites.set(writes);
                    importedWrites.set(data);
                    verifiedOperations = writes;
                    var result = verifiedEvidence("linkedVerified", LinkedFixture.zone(server, VanillaFixture.MAP_ID), 0);
                    var hashes = result.getAsJsonObject("mapSha256");
                    require(hashes.keySet().equals(new java.util.HashSet<>(LinkedFixture.MAP_IDS))
                                    && result.get("zoneSha256").equals(hashes.get(VanillaFixture.MAP_ID))
                                    && result.get("wireWrites").getAsInt() == writes
                                    && result.get("dataWrites").getAsInt() == data
                                    && result.get("dataSha256").getAsString().equals(LinkedFixture.digest(data))
                                    && result.get("moveWrites").getAsInt() == (writes >= 3 ? 1 : 0)
                                    && result.get("deltaWrites").getAsInt() == (writes == 8 ? 4 : 0)
                                    && result.get("initiativeWrites").getAsInt() == (writes == 8 ? 1 : 0),
                            "Unexpected linked group evidence");
                    require(completeWrites() == (writes == 8), "Unexpected linked completion state");
                }
                importedWrites.set(1);
                require(!completeWrites(), "A missing second data import was treated as complete");
            } finally {
                linked = combined = framework = chase = ordinary = datastore = false;
                acceptedWrites.set(0);
                desktopWrites.set(0);
                importedWrites.set(0);
                verifiedOperations = 0;
                linkedDesktopBaseline = null;
                linkedSettledCampaign = null;
            }
        }

        private static void combinedReportTests() throws Exception {
            // Exercise the actual builders with the combined profile's counters at each
            // relevant stage. This offline entry starts with an unused host state.
            require(!combined && !framework && !chase && !ordinary && !datastore
                    && acceptedWrites.get() == 0 && desktopWrites.get() == 0 && importedWrites.get() == 0
                    && verifiedOperations == 0 && armedOperation == 0 && reads.get() == 0
                    && sessionName.equals(WRITER), "Unexpected offline report state");
            combined = framework = chase = ordinary = datastore = true;
            var baseline = ChaseFixture.initialZone();
            var operationFields = java.util.Set.of("type", "name", "step", "zoneSha256", "dataChanged", "dataSha256",
                    "wireWrites", "desktopWrites", "verifiedWrites", "dataWrites", "importedWrites",
                    "moveCount", "nextCount", "deltaCount");
            var departureFields = java.util.Set.of("type", "name", "rosterCount", "getZoneCount", "writesComplete",
                    "dataChanged", "dataSha256", "wireWrites", "desktopWrites", "verifiedWrites", "dataWrites",
                    "importedWrites", "moveCount", "nextCount", "deltaCount");
            try {
                armedOperation = 1;
                var armed = armedEvidence("dataArmed", baseline, 0);
                require(armed.keySet().equals(operationFields) && armed.get("type").getAsString().equals("dataArmed")
                        && armed.get("step").getAsInt() == 0 && armed.get("name").getAsString().equals(WRITER)
                        && armed.get("zoneSha256").getAsString().equals(VanillaFixture.zoneSha256(baseline)),
                        "Unexpected combined initialization arm report");
                assertReportCounts(armed, 0, 0, 0, 0, 0);

                // Dispatch and desktop receipt alone cannot attest that import completed.
                acceptedWrites.set(1);
                desktopWrites.set(1);
                reads.set(1);
                var incomplete = departureEvidence();
                require(incomplete.keySet().equals(departureFields) && !incomplete.get("writesComplete").getAsBoolean(),
                        "Unexpected combined incomplete departure report");
                assertReportCounts(incomplete, 1, 0, 0, 0, 0);

                importedWrites.set(1);
                armedOperation = 0;
                verifiedOperations = 1;
                var verified = verifiedEvidence("dataVerified", baseline, 0);
                require(verified.keySet().equals(operationFields)
                                && verified.get("type").getAsString().equals("dataVerified")
                                && verified.get("step").getAsInt() == 0 && verified.get("name").getAsString().equals(WRITER)
                                && verified.get("zoneSha256").getAsString().equals(armed.get("zoneSha256").getAsString()),
                        "Unexpected combined initialization verification report");
                assertReportCounts(verified, 1, 1, 1, 0, 0);

                acceptedWrites.set(31);
                desktopWrites.set(31);
                verifiedOperations = 31;
                for (String name : List.of(WRITER, OBSERVER)) {
                    sessionName = name;
                    reads.set(name.equals(WRITER) ? 21 : 1);
                    var departure = departureEvidence();
                    require(departure.keySet().equals(departureFields)
                                    && departure.get("type").getAsString().equals("clientDeparted")
                                    && departure.get("name").getAsString().equals(name)
                                    && departure.get("rosterCount").getAsInt() == 1
                                    && departure.get("getZoneCount").getAsInt() == reads.get()
                                    && departure.get("writesComplete").getAsBoolean(),
                            "Unexpected combined complete departure report");
                    assertReportCounts(departure, 31, 31, 1, 10, 10);
                }
            } finally {
                combined = framework = chase = ordinary = datastore = false;
                acceptedWrites.set(0);
                desktopWrites.set(0);
                importedWrites.set(0);
                reads.set(0);
                verifiedOperations = 0;
                armedOperation = 0;
                sessionName = WRITER;
            }
        }

        private static void assertReportCounts(JsonObject event, int wire, int verified, int imported, int moves, int next) {
            require(event.get("wireWrites").getAsInt() == wire && event.get("desktopWrites").getAsInt() == wire
                    && event.get("verifiedWrites").getAsInt() == verified
                    && event.get("dataWrites").getAsInt() == Math.min(wire, 1)
                    && event.get("importedWrites").getAsInt() == imported
                    && event.get("moveCount").getAsInt() == moves && event.get("nextCount").getAsInt() == next
                    && event.get("deltaCount").getAsInt() == next
                    && event.get("dataChanged").getAsBoolean() == (imported == 1)
                    && event.get("dataSha256").getAsString().equals(DatastoreFixture.digest(imported == 1)),
                    "Unexpected combined report counts or datastore evidence");
        }
    }
}
