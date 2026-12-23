// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.ByteString;
import java.awt.EventQueue;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.library.proto.AddOnLibraryListDto;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.ServerCommand;
import net.rptools.maptool.server.proto.*;

import static net.rptools.maptool.headless.VanillaFixture.*;

/** Test-classpath writer for one closed four-approval sequence. No user-provided campaign or scripts. */
public final class IsolatedGameplayIpc extends MapToolClient implements NativeMutationIpc.Fixture {
    private static final List<String> PHASES = List.of("move", "reset", "prefix", "next");
    private static final GUID MAP = GUID.valueOf(MAP_ID);
    private final IsolatedGameplayCallbacks callbacks = new IsolatedGameplayCallbacks();
    private final ServerCommand commands;
    private final Offline offline;
    private ZoneDto baseline;
    private Zone library;
    private ZoneDto localState;
    private int completed;
    private int sent;
    private Attempt attempt;

    private IsolatedGameplayIpc(LocalPlayer player, Connection transport, Offline offline) {
        super(player, transport);
        this.offline = offline;
        commands = callbacks.commands(offline == null ? super.getServerCommand() : offline.commands(this));
    }

    static int launch(Configuration config, LocalPlayer player, Connection transport) throws Exception {
        IsolatedNetworkGuard.requireMode("client");
        require(transport instanceof IsolatedGameplayTransport && IsolatedEncounterTransport.WRITER.equals(player.getName()),
                "Restricted gameplay transport required");
        var client = new IsolatedGameplayIpc(player, transport, null);
        return NativeAdapter.launch(config, transport, client);
    }

    public static void main(String[] args) {
        Thread.ofVirtual().start(() -> {
            try { TimeUnit.SECONDS.sleep(90); }
            catch (InterruptedException stopped) { return; }
            Runtime.getRuntime().halt(2);
        });
        int exit = 1;
        try {
            IsolatedNetworkGuard.requireMode("offline");
            require(IsolatedPreferencesFactory.isActive() && (args.length == 0
                    || args.length == 1 && List.of("mismatch", "partial").contains(args[0])), "Invalid offline fixture");
            var offline = new Offline(args.length == 1 ? args[0] : "normal");
            String name = IsolatedEncounterTransport.WRITER;
            var transport = offline.connection();
            var client = new IsolatedGameplayIpc(new LocalPlayer(name, "fixture"), transport, offline);
            exit = NativeAdapter.launch(new Configuration("127.0.0.1", 1, name, 15, 30), transport, client);
        } catch (Throwable failure) {
            System.err.println("Offline gameplay fixture failed: " + failure.getClass().getSimpleName());
        }
        System.exit(exit);
    }

    @Override public void start() throws IOException {
        if (offline == null) {
            super.start();
            return;
        }
        // Match NativeMutationIpcTests' disconnected transport. This object has no socket
        // delegate. Simulate only the handshake and the initial campaign on the native EDT.
        try {
            var opened = getConnection().getClass().getDeclaredField("opened");
            opened.setAccessible(true);
            opened.setBoolean(getConnection(), true);
            var empty = AddOnLibraryListDto.getDefaultInstance();
            NativeGameData.receiveHandshake(ConnectionSuccessfulMsg.newBuilder()
                    .setServerPolicyDto(getServerPolicy().toDto()).setAddOnLibraryListDto(empty).build());
            NativeAddOns.receiveHandshake(empty);
            EventQueue.invokeAndWait(() -> {
                getPlayer().setRole(Player.Role.GM);
                addPlayer(getPlayer());
                NativeEvents.enqueue(this, Message.newBuilder().setSetCampaignMsg(
                        SetCampaignMsg.newBuilder().setCampaign(initialCampaign())).build());
            });
        } catch (ReflectiveOperationException failure) {
            throw new IOException("Offline campaign startup failed", failure);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Offline startup interrupted", interrupted);
        }
    }

    @Override public State getState() { return offline == null ? super.getState() : State.Connected; }
    @Override public ServerCommand getServerCommand() { return commands; }

    @Override public GUID fixtureMap() {
        var initial = getCampaign().getZone(MAP).toDto();
        baseline = VanillaFixture.baselineFor(initial);
        VanillaFixture.assertCampaign(getCampaign().toDto(), baseline);
        return MAP;
    }

    @Override public boolean localLibrary(Zone zone) {
        return zone == library && localState.equals(zone.toDto()) && callbacks.localLibrary(this, zone);
    }

    @Override public void cleanup() {
        if (library != null) callbacks.uninstall(this);
    }

    @Override public NativeMutation.Operation operation(String name, GUID token, int x, int y) {
        // Wrong-phase requests receive a normal UNSENT/STALE before a read or grant.
        // A veto cannot be bypassed by Next, another move, or a replayed reset.
        boolean allowed = switch (completed) {
            case 0, 1, 2 -> name.equals("move_token") && token != null && FIRST_ID.equals(token.toString())
                    && y == 0 && x == (completed == 0 ? 4 : completed == 1 ? 0 : 2);
            case 3 -> name.equals("advance_initiative") && token == null;
            default -> false;
        };
        var work = new Attempt(completed);
        attempt = work;
        return new NativeMutation.Operation(name, token == null ? MAP_ID : token.toString(),
                work::observe, work::plan, work::dispatch, scope -> allowed && attempt == work
                        && completed == work.step && CAMPAIGN_ID.equals(scope.campaignId())
                        && MAP_ID.equals(scope.mapId()) && NativeContext.currentZone() == getCampaign().getZone(MAP)
                        && NativeContext.selection(NativeContext.currentZone()).getSelectedTokenIds().isEmpty());
    }

    @Override public Map<String, Object> evidence() {
        var plan = attempt.plan;
        return Map.of("phase", plan.phase(), "handler", plan.handler(), "effects", plan.effects(),
                "expectedVeto", plan.expectedVeto());
    }

    @Override public void verified() {
        // Only the coordinator's independently verified terminal response releases the
        // next proposal. Cancellation, a denied reset, and a preview leave the hold intact.
        completed++;
    }

    private final class Attempt {
        final int step;
        ZoneDto before;
        IsolatedGameplayCallbacks.Plan plan;
        boolean dispatched;

        Attempt(int step) { this.step = step; }

        private ByteString target(ZoneDto raw) {
            return step == 3 ? raw.getInitiative().toByteString() : token(raw, FIRST_ID).toByteString();
        }

        ByteString observe(ZoneDto raw) {
            VanillaFixture.assertZone(raw, getCampaign().getZone(MAP).toDto());
            var previous = GameplayFixture.expectedZone(baseline, GameplayFixture.framesAfterStep(step));
            if (!dispatched) {
                VanillaFixture.assertZone(previous, raw);
                if (library == null) {
                    // The first read independently checks the pristine, one-map import.
                    callbacks.install(IsolatedGameplayIpc.this);
                    library = getCampaign().getZones().stream().filter(zone -> !zone.getId().equals(MAP))
                            .findFirst().orElseThrow();
                    localState = library.toDto();
                }
            } else if (target(raw).equals(target(previous))) {
                VanillaFixture.assertZone(previous, raw);
            } else if (target(raw).equals(target(plan.after()))) {
                VanillaFixture.assertZone(plan.after(), raw);
            }
            // A different target, including only the first frame of a vetoed move, is a
            // coordinator verification mismatch. It must not be retried or normalized.
            return target(raw);
        }

        CompletableFuture<ByteString> plan(ZoneDto raw) {
            var current = callbacks.plan(IsolatedGameplayIpc.this, raw, PHASES.get(step));
            VanillaFixture.assertZone(GameplayFixture.expectedZone(baseline, GameplayFixture.framesAfterStep(step + 1)),
                    current.after());
            if (plan == null) {
                before = raw;
                plan = current;
            } else {
                VanillaFixture.assertZone(before, raw);
                require(plan.equals(current), "Gameplay authorization changed");
            }
            return CompletableFuture.completedFuture(target(current.after()));
        }

        void dispatch(NativeMutation.Proposal proposal) {
            require(!dispatched && attempt == this && proposal.expected().equals(target(before))
                    && proposal.proposed().equals(target(plan.after())), "Gameplay proposal mismatch");
            dispatched = true;
            int limit = GameplayFixture.framesAfterStep(step + 1);
            callbacks.execute(IsolatedGameplayIpc.this, before, plan, message -> {
                require(sent < limit && GameplayFixture.envelope(baseline, sent + 1).equals(message),
                        "Unexpected gameplay command");
                sent++;
                if (offline == null) getConnection().sendMessage(message);
                else offline.publish(message);
            });
            require(sent == limit, "Incomplete gameplay effects");
        }
    }

    /** A detached readback source with no access to the native client model or callback plans. */
    private static final class Offline {
        private final String scenario;
        private ZoneDto zone = initialZone();
        private int writes;

        Offline(String scenario) { this.scenario = scenario; }

        Connection connection() {
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getId" -> IsolatedEncounterTransport.WRITER;
                        case "isAlive" -> true;
                        case "getError", "close", "addMessageHandler", "removeMessageHandler",
                                "addDisconnectHandler", "removeDisconnectHandler", "addActivityListener",
                                "removeActivityListener" -> null;
                        default -> throw new IllegalStateException("Unexpected offline transport call");
                    });
        }

        void publish(Message message) {
            require(GameplayFixture.envelope(initialZone(), ++writes).equals(message), "Unexpected offline frame");
            if (writes == 2 && scenario.equals("partial")) {
                // Both commands were attempted. Only the initial movement reached the
                // detached model, so the next read must expose exactly frame one.
                VanillaFixture.assertZone(GameplayFixture.expectedZone(initialZone(), 1), zone);
                return;
            }
            if (message.hasPutTokenMsg()) {
                var actor = token(zone, FIRST_ID);
                zone = zone.toBuilder().setTokens(zone.getTokensList().indexOf(actor),
                        message.getPutTokenMsg().getToken()).build();
            } else {
                zone = zone.toBuilder().setInitiative(message.getUpdateInitiativeMsg().getList()).build();
            }
            if (writes == 2 && scenario.equals("mismatch")) {
                var actor = token(zone, FIRST_ID);
                zone = zone.toBuilder().setTokens(zone.getTokensList().indexOf(actor), actor.toBuilder().setX(150)).build();
            }
        }

        ServerCommand commands(MapToolClient client) {
            return (ServerCommand) Proxy.newProxyInstance(ServerCommand.class.getClassLoader(),
                    new Class<?>[]{ServerCommand.class}, (proxy, method, args) -> {
                        require(method.getName().equals("getZone") && MAP.equals(args[0]), "Unexpected offline read");
                        NativeEvents.enqueue(client, Message.newBuilder().setPutZoneMsg(
                                PutZoneMsg.newBuilder().setZone(zone)).build());
                        return null;
                    });
        }
    }
}
