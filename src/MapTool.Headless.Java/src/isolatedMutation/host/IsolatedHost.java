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
import net.rptools.maptool.headless.IsolatedNetworkGuard;
import net.rptools.maptool.headless.IsolatedPreferencesFactory;
import net.rptools.maptool.headless.VanillaFixture;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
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
import net.rptools.maptool.server.proto.UpdateDataMsg;
import net.rptools.maptool.server.proto.UpdateInitiativeMsg;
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
    private static final AtomicInteger admissions = new AtomicInteger();
    private static final AtomicInteger departures = new AtomicInteger();
    private static volatile boolean ready, stopping, armed, authenticated, admitted, departed;
    private static volatile int sessionNumber;
    private static volatile int armedOperation, verifiedOperations;
    private static volatile String sessionName = WRITER;
    private static volatile Connection connection;
    private static volatile String stage = "startup";
    private static Path report;
    private static boolean reportCreated;
    private static String gmPassword, playerPassword;
    private static CampaignDto campaignBaseline;
    private static ZoneDto originalZone, nextZone, movedZone;
    private static Message nextFrame, moveFrame, readFrame;
    private static DataStoreDto dataBaseline;
    private static ServerPolicyDto policyBaseline;

    private IsolatedHost() {}

    public static void main(String[] args) {
        try {
            if (args.length != 1) throw new IllegalArgumentException("Invalid host arguments");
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
            var source = edt(() -> {
                VanillaFixture.installImage();
                var campaign = VanillaFixture.createCampaign();
                var expected = campaign.toDto();
                VanillaFixture.assertBaseline(VanillaFixture.zone(campaign));
                MapTool.disconnect();
                MapTool.stopServer();
                var config = new ServerConfig(HOST, gmPassword, playerPassword, 0, "", "127.0.0.1", false, false);
                var database = PlayerDatabaseFactory.getDefaultPlayerDatabase(playerPassword, gmPassword);
                var player = new LocalPlayer(HOST, Player.Role.GM, gmPassword);
                var policy = new ServerPolicy();
                policy.setUsingAstarPathfinding(true);
                // Null announcement ID, ephemeral loopback socket, no registration, WebRTC or UPnP.
                MapTool.startServer(null, config, false, policy, campaign, database, player);
                return expected;
            });
            var authoritative = edt(() -> MapTool.getServer().getCampaign().toDto());
            require(authoritative.getZonesCount() == 1, "Unexpected server zone count");
            originalZone = authoritative.getZones(0);
            // Stock Campaign copies generate new token exposed-area IDs. Validate the
            // resulting complete zone against the independent synthetic fixture here.
            VanillaFixture.assertBaseline(originalZone);
            nextZone = VanillaFixture.expectedNext(originalZone);
            movedZone = VanillaFixture.expectedMoved(originalZone);
            nextFrame = VanillaFixture.nextEnvelope(originalZone);
            moveFrame = VanillaFixture.moveEnvelope(originalZone);
            readFrame = Message.newBuilder().setGetZoneMsg(GetZoneMsg.newBuilder()
                    .setZoneGuid(VanillaFixture.MAP_ID)).build();
            campaignBaseline = source;
            dataBaseline = new DataStoreManager().toDto().get(5, TimeUnit.SECONDS);
            policyBaseline = edt(() -> MapTool.getServer().getPolicy().toDto());
            var settled = settle(originalZone, false, 0);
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

    public static void requireObserverSuccess(Player player, ConnectionSuccessfulMsg message) {
        try {
            require(validIdentity(handshakeFrames.get(), authenticated, sessionName, player.getName(), player.isGM())
                    && message.hasGameDataDto() && dataBaseline.equals(message.getGameDataDto())
                    && message.hasServerPolicyDto() && policyBaseline.equals(message.getServerPolicyDto())
                    && message.getAddOnLibraryListDto().getLibrariesCount() == 0, "Unexpected GM handshake model");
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
            assertCampaign(dto, sessionNumber == 0 ? originalZone : movedZone);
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
                    && sessionName.equals(player.getName()) && verifiedOperations == 2 && reads.get() > 0,
                    "Incomplete authorized remote session");
            awaitRoster(false);
            var event = named("clientDeparted");
            event.addProperty("rosterCount", 1);
            event.addProperty("getZoneCount", reads.get());
            departed = true;
            departures.incrementAndGet();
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
        if (matches(readFrame, bytes, message) && reads.incrementAndGet() <= (sessionNumber == 0 ? 128 : 8)) return;
        int count = acceptedWrites.get();
        if (permittedWrite(sessionNumber, armedOperation, count, nextFrame, moveFrame, bytes, message)
                && acceptedWrites.compareAndSet(count, count + 1)) return;
        abort("remote protocol frame rejected");
    }

    public static void requireHostOutgoing(byte[] bytes, Message message) {
        if (ready && !matchesHeartbeat("local-client", bytes, message)) abort("unexpected native host outgoing message");
    }

    public static void requireHostIncoming(Message message) {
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
        if (sessionNumber == 0 && message.equals(nextFrame) && acceptedWrites.get() == 1
                && desktopWrites.compareAndSet(0, 1)) return;
        if (sessionNumber == 0 && message.equals(moveFrame) && acceptedWrites.get() == 2
                && desktopWrites.compareAndSet(1, 2)) return;
        abort("unexpected native host incoming message");
    }

    private static boolean matches(Message expected, byte[] bytes, Message actual) {
        return actual.equals(expected) && Arrays.equals(bytes, expected.toByteArray());
    }

    private static boolean permittedWrite(int session, int armed, int sent, Message next, Message move,
                                          byte[] bytes, Message message) {
        return session == 0 && ((armed == 1 && sent == 0 && matches(next, bytes, message))
                || (armed == 2 && sent == 1 && matches(move, bytes, message)));
    }

    private static boolean matchesHeartbeat(String name, byte[] bytes, Message actual) {
        return matches(Message.newBuilder().setHeartbeatMsg(HeartbeatMsg.newBuilder().setData(name)).build(),
                bytes, actual);
    }

    private static void control(BufferedReader input) {
        try {
            require("ADMIT_WRITER".equals(input.readLine()) && ready && !armed, "Unexpected writer admission request");
            arm(originalZone);
            require("NEXT".equals(input.readLine()) && activeWriter(), "Unexpected Next authorization");
            verifyOperation(1, "next", originalZone, nextZone);
            require("MOVE".equals(input.readLine()) && activeWriter(), "Unexpected move authorization");
            verifyOperation(2, "move", nextZone, movedZone);
            require("ADMIT_OBSERVER".equals(input.readLine()), "Unexpected fresh observer request");
            requireCompleteSession();
            settle(movedZone, false, 2);
            armed = false;
            admitted = false;
            authenticated = false;
            departed = false;
            connection = null;
            sessionNumber = 1;
            sessionName = OBSERVER;
            handshakeFrames.set(0);
            rosterJoins.set(0);
            rosterLeaves.set(0);
            reads.set(0);
            arm(movedZone);
            require("stop".equals(input.readLine()), "Unexpected shutdown request");
            requireCompleteSession();
            stage = "final-baseline";
            var settled = settle(movedZone, false, 2);
            stopping = true;
            ready = false;
            edt(() -> { MapTool.disconnect(); MapTool.stopServer(); return null; });
            var event = evidence("shutdown", settled);
            event.addProperty("admissionCount", admissions.get());
            event.addProperty("departureCount", departures.get());
            event.addProperty("nextCount", Math.min(acceptedWrites.get(), 1));
            event.addProperty("moveCount", Math.max(acceptedWrites.get() - 1, 0));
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
        write(named("admissionArmed"));
    }

    private static boolean activeWriter() {
        return ready && armed && authenticated && admitted && !departed && connection != null
                && connection.isAlive() && sessionNumber == 0;
    }

    private static void verifyOperation(int number, String name, ZoneDto before, ZoneDto after) throws Exception {
        stage = name;
        settle(before, true, number - 1);
        require(armedOperation == 0 && verifiedOperations == number - 1, "Unexpected operation stage");
        armedOperation = number;
        write(named(name + "Armed"));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        while (System.nanoTime() < deadline && (acceptedWrites.get() < number || desktopWrites.get() < number)) {
            require(activeWriter(), "Writer departed during operation");
            Thread.sleep(25);
        }
        require(acceptedWrites.get() == number && desktopWrites.get() == number, "Native write did not arrive");
        // Native receipt is not application evidence. Verify the authoritative server
        // DTO after its queued EDT work and take repeated independent observations.
        var settled = settle(after, true, number);
        armedOperation = 0;
        verifiedOperations = number;
        write(evidence(name + "Verified", settled));
    }

    private static void requireCompleteSession() {
        require(armed && authenticated && admitted && departed && connection != null && !connection.isAlive()
                && handshakeFrames.get() == 2 && rosterJoins.get() == 1 && rosterLeaves.get() == 1
                && reads.get() > 0 && acceptedWrites.get() == 2 && desktopWrites.get() == 2
                && verifiedOperations == 2 && armedOperation == 0, "Incomplete remote session");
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

    private static ZoneDto settle(ZoneDto expected, boolean withRemote, int writes) throws Exception {
        ZoneDto last = null;
        // Repeated bounded EDT observations also detect delayed local work and unrelated changes.
        for (int i = 0; i < 6; i++) {
            Thread.sleep(250);
            var data = new DataStoreManager().toDto().get(5, TimeUnit.SECONDS);
            require(dataBaseline.equals(data), "Unexpected native datastore changes");
            last = edt(() -> {
                require(rosterMatches(withRemote) && acceptedWrites.get() == writes && desktopWrites.get() == writes,
                        "Unexpected roster or write count");
                require(policyBaseline.equals(MapTool.getServer().getPolicy().toDto()), "Unexpected server policy changes");
                var campaign = MapTool.getServer().getCampaign().toDto();
                assertCampaign(campaign, expected);
                return campaign.getZones(0);
            });
        }
        return last;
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
    public static void hostDataImported(UpdateDataMsg message) { abort("unexpected data import"); }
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
        event.addProperty("zoneSha256", VanillaFixture.zoneSha256(zone));
        return event;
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
            event.addProperty("reason", reason);
            event.addProperty("admissionCount", admissions.get());
            event.addProperty("departureCount", departures.get());
            event.addProperty("nextCount", Math.min(acceptedWrites.get(), 1));
            event.addProperty("moveCount", Math.max(acceptedWrites.get() - 1, 0));
            if (error != null) {
                Throwable cause = error;
                for (int i = 0; i < 5 && cause.getCause() != null; i++) cause = cause.getCause();
                event.addProperty("errorType", cause.getClass().getName());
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

    /** Exercise the same pure wire predicates used by the host before native dispatch. */
    public static final class PolicyTests {
        public static void main(String[] args) {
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
            require(validIdentity(2, false, WRITER, WRITER, true), "Valid writer role rejected");
            require(!validIdentity(2, false, WRITER, WRITER, false), "Player role accepted");
            require(!validIdentity(2, false, WRITER, OBSERVER, true), "Wrong session identity accepted");
            require(!validIdentity(2, true, WRITER, WRITER, true), "Repeated admission accepted");
            require(!validIdentity(1, false, WRITER, WRITER, true), "Partial handshake accepted");
            require(permittedWrite(0, 1, 0, next, move, next.toByteArray(), next), "Authorized Next rejected");
            require(permittedWrite(0, 2, 1, next, move, move.toByteArray(), move), "Authorized move rejected");
            require(!permittedWrite(0, 0, 0, next, move, next.toByteArray(), next), "Unarmed write accepted");
            require(!permittedWrite(1, 1, 0, next, move, next.toByteArray(), next), "Observer write accepted");
            require(!permittedWrite(1, 2, 1, next, move, move.toByteArray(), move), "Observer move accepted");
            require(!permittedWrite(0, 1, 1, next, move, next.toByteArray(), next), "Next replay accepted");
            require(!permittedWrite(0, 2, 2, next, move, move.toByteArray(), move), "Move replay accepted");
            require(!permittedWrite(0, 1, 0, next, move, move.toByteArray(), move), "Unexpected operation accepted");
            require(!permittedWrite(0, 2, 1, next, move, next.toByteArray(), next), "Out-of-order write accepted");
            for (var bad : List.of(wrongMap, wrongTarget, changedPosition, changedPath, read)) {
                require(!permittedWrite(0, 2, 1, next, move, bad.toByteArray(), bad), "Unexpected move accepted");
            }
            require(!permittedWrite(0, 1, 0, next, move, changedNext.toByteArray(), changedNext), "Changed Next accepted");
            require(!permittedWrite(0, 1, 0, next, move, move.toByteArray(), next), "Wrong wire bytes accepted");
            require(matches(read, read.toByteArray(), read), "Canonical zone read rejected");
            require(!matches(read, readWrongMap.toByteArray(), readWrongMap), "Wrong read target accepted");
            System.out.println("Isolated mutation host policy tests passed");
        }
    }
}
