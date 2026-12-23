// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.EventQueue;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.MacroButtonProperties;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.proto.AddOnLibraryListDto;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.ServerCommand;
import net.rptools.maptool.server.proto.*;

/** Offline control-envelope tests with the real coordinator, events and native messages. */
public final class NativeMutationIpcTests {
    private static final String PLAYER = "mutation-ipc-fixture";
    private static final String CALLBACK_CAMPAIGN = "00000000000000000000000000000001";
    private static final String CALLBACK_MAP = "00000000000000000000000000000002";
    private static final String CALLBACK_LIBRARY = "Lib:CallbackBoundaryFixture";
    private static final String CALLBACK_MARKER = "callbackMarker";

    private final LinkedBlockingQueue<Message> outgoing = new LinkedBlockingQueue<>();
    private final StringWriter responses = new StringWriter();
    private Fixture client;
    private CampaignDto campaign;
    private ZoneDto baseline;
    private int requestNumber;

    public static void main(String[] args) {
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(40_000); }
            catch (InterruptedException ignored) { return; }
            Runtime.getRuntime().halt(2);
        });
        int exit = 1;
        try {
            var tests = new NativeMutationIpcTests();
            if (args.length == 1 && args[0].equals("missing-advertisement")) {
                tests.initialize(false);
            } else if (args.length == 1 && args[0].equals("callback-boundary-stdio")) {
                var protocolOut = System.out;
                System.setOut(System.err);
                requireCallbackIsolation();
                tests.initialize(true, true);
                tests.serveCallbackBoundary(protocolOut);
            } else if (args.length == 0) {
                tests.initialize(true);
                tests.cancelBeforeDrain();
                tests.deniedAndWrongGrants();
                tests.staleBaseline();
                tests.verifiedAndReplay();
                tests.scopeLoss();
            } else throw new IllegalArgumentException("Unknown IPC test scenario");
            System.out.println("PASS native mutation IPC opt-in, exact approval, cancellation, verification and scope loss");
            exit = 0;
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
        } finally {
            System.exit(exit);
        }
    }

    private static void requireCallbackIsolation() {
        IsolatedNetworkGuard.requireMode("offline");
        check(IsolatedPreferencesFactory.isActive(), "isolated preferences required");
    }

    private void initialize(boolean explicitAdvertisement) throws Exception {
        initialize(explicitAdvertisement, false);
    }

    private void initialize(boolean explicitAdvertisement, boolean callbackBoundary) throws Exception {
        client = new Fixture();
        MapTool.initializeStageOne(client);
        var handshake = ConnectionSuccessfulMsg.newBuilder().setServerPolicyDto(client.getServerPolicy().toDto());
        if (explicitAdvertisement) handshake.setAddOnLibraryListDto(AddOnLibraryListDto.getDefaultInstance());
        NativeGameData.receiveHandshake(handshake.build());
        NativeAddOns.receiveHandshake(AddOnLibraryListDto.getDefaultInstance());
        campaign = onEdt(() -> {
            client.getPlayer().setRole(Player.Role.GM);
            client.addPlayer(client.getPlayer());
            var model = new Campaign();
            if (callbackBoundary) model.setId(GUID.valueOf(CALLBACK_CAMPAIGN));
            model.setInitiativePanelButtonsDisabled(false);
            var zone = new Zone();
            zone.setName("Mutation IPC test");
            zone.setGrid(new SquareGrid());
            zone.setBackgroundPaint(new DrawableColorPaint(0));
            zone.setHasFog(false);
            model.putZone(zone);
            var first = NativeSpatialTests.token(zone, null, 0, 0);
            var second = NativeSpatialTests.token(zone, null, 50, 0);
            String mapId = callbackBoundary ? CALLBACK_MAP : zone.getId().toString();
            if (callbackBoundary) {
                var libraryToken = new Token();
                libraryToken.setName(CALLBACK_LIBRARY);
                libraryToken.setAllowURIAccess(true);
                var hooks = new String[]{"onInitiativeChangeRequest", "onInitiativeChange", "onTokenMove"};
                for (int i = 0; i < hooks.length; i++) {
                    int index = i + 1;
                    libraryToken.getMacroPropertiesMap(false).put(index, MacroButtonProperties.fromDto(
                            MacroButtonPropertiesDto.newBuilder().setIndex(index).setLabel(hooks[i])
                                    .setCommand("[h: setProperty('callbackMarker', 'fixture-private-diagnostic')]").build()));
                }
                zone.putToken(libraryToken);
            }
            var list = InitiativeListDto.newBuilder().setZoneId(mapId)
                    .setCurrent(0).setRound(1)
                    .addTokens(TokenInitiativeDto.newBuilder().setTokenId(first.getId().toString()))
                    .addTokens(TokenInitiativeDto.newBuilder().setTokenId(second.getId().toString()));
            var raw = zone.toDto().toBuilder().setId(mapId).setInitiative(list).build();
            var fixture = model.toDto().toBuilder().clearZones().addZones(raw).build();
            deliver(Message.newBuilder().setSetCampaignMsg(SetCampaignMsg.newBuilder().setCampaign(fixture)).build());
            return fixture;
        });
        baseline = campaign.getZones(0);
        setField(NativeAdapter.class, null, "protocol", new PrintWriter(responses, true));
        setField(NativeAdapter.class, null, "ready", true);
        setField(client.getConnection().getClass(), client.getConnection(), "opened", true);
        System.setProperty("maptool.mcpObserver", "true");
        // Even explicit inherited JVM properties cannot opt this process into writes.
        System.setProperty("maptool.vanillaCampaign", campaign.getId());
        System.setProperty("maptool.vanillaMap", baseline.getId());
        var unscoped = new Configuration("127.0.0.1", 12345, PLAYER, 30, 30);
        onEdt(() -> {
            check(NativeMutationIpc.activate(client, unscoped) == null, "disabled by default with injected properties");
            return null;
        });
        failRequest(send("prepare_mutation", preparation(UUID.randomUUID().toString())), "state_unavailable");
        var wrong = new Configuration("127.0.0.1", 12345, PLAYER, 30, 30,
                "00000000000000000000000000000000:" + baseline.getId());
        onEdt(() -> {
            check(NativeMutationIpc.activate(client, wrong) == null, "wrong campaign remains read-only");
            return null;
        });
        String scope = campaign.getId() + ":" + baseline.getId();
        var remote = new Configuration("localhost", 12345, PLAYER, 30, 30, scope);
        try {
            remote.requireMutationMode();
            throw new AssertionError("nonliteral loopback accepted");
        } catch (IllegalArgumentException expected) {}
        var scoped = new Configuration("127.0.0.1", 12345, PLAYER, 30, 30, scope);
        System.clearProperty("maptool.mcpObserver");
        try {
            scoped.requireMutationMode();
            throw new AssertionError("non-MCP mutation scope accepted");
        } catch (IllegalArgumentException expected) {}
        System.setProperty("maptool.mcpObserver", "true");
        onEdt(() -> {
            var ipc = NativeMutationIpc.activate(client, scoped);
            if (callbackBoundary) {
                check(ipc == null, "callback-bearing campaign cannot establish vanilla mutation scope");
            } else if (explicitAdvertisement) {
                check(ipc != null, "explicit test campaign and map activate");
                setField(NativeAdapter.class, null, "mutation", ipc);
            } else check(ipc == null, "missing add-on advertisement cannot establish vanilla scope");
            return null;
        });
        check(outgoing.isEmpty(), "activation does not send a command");
    }

    /** Test-only pipe endpoint: production responder and mutation gate, socket-free model and transport. */
    private void serveCallbackBoundary(PrintStream protocolOut) throws Exception {
        var nativeBefore = onEdt(() -> client.getCampaign().toDto());
        var manager = new LibraryManager();
        for (String hook : new String[]{"onInitiativeChangeRequest", "onInitiativeChange", "onTokenMove"})
            check(manager.getLegacyEventTargets(hook).get(3, TimeUnit.SECONDS).size() == 1,
                    "synthetic legacy callback is discoverable: " + hook);
        checkCallbackMarkerAbsent();
        setField(NativeAdapter.class, null, "protocol", new PrintWriter(
                new OutputStreamWriter(protocolOut, StandardCharsets.UTF_8), true));
        NativeAdapter.event("ready", Map.of());

        String preparedKey = null;
        String requestedOperation = null;
        boolean cancelled = false;
        int requests = 0;
        try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            for (String line; (line = readCallbackRequest(input)) != null;) {
                check(++requests <= 32, "unexpected number of test IPC requests");
                var request = JsonParser.parseString(line).getAsJsonObject();
                String operation = request.get("operation").getAsString();
                var parameters = request.getAsJsonObject("parameters");
                switch (operation) {
                    case "get_observer_status", "get_encounter", "list_tokens", "list_token_macros" -> {}
                    case "prepare_mutation" -> {
                        check(preparedKey == null && !cancelled, "one eligible MCP request reaches vanilla preparation");
                        preparedKey = parameters.get("requestKey").getAsString();
                        UUID.fromString(preparedKey);
                        check(parameters.get("mapId").getAsString().equals(CALLBACK_MAP), "exact fixture map");
                        requestedOperation = parameters.get("operation").getAsString();
                        check(requestedOperation.equals("advance_initiative") || requestedOperation.equals("move_token"),
                                "supported vanilla operation only");
                        check(parameters.keySet().equals(requestedOperation.equals("move_token")
                                ? Set.of("requestKey", "operation", "mapId", "tokenId", "to")
                                : Set.of("requestKey", "operation", "mapId")), "no callback or approval fields");
                    }
                    case "cancel_mutation" -> {
                        check(preparedKey != null && !cancelled
                                && preparedKey.equals(parameters.get("requestKey").getAsString()),
                                "only correlated cleanup allowed");
                        cancelled = true;
                    }
                    case "shutdown" -> {
                        check(preparedKey != null && cancelled, "MCP attempted and settled preparation");
                        check(outgoing.isEmpty(), "no map refresh, mutation or native command");
                        check(onEdt(() -> client.getCampaign().toDto()).equals(nativeBefore),
                                "native model unchanged across MCP calls");
                        checkCallbackMarkerAbsent();
                    }
                    default -> throw new AssertionError("Unexpected test IPC operation " + operation);
                }
                onEdt(() -> {
                    NativeAdapter.respond(client, request.toString());
                    return null;
                });
                if (operation.equals("shutdown")) {
                    NativeAdapter.event("callback_boundary_checked",
                            Map.of("prepared", 1, "cancelled", 1, "operation", requestedOperation));
                    return;
                }
            }
        }
        throw new AssertionError("Expected explicit fixture shutdown");
    }

    private static String readCallbackRequest(BufferedReader input) throws IOException {
        var line = new StringBuilder();
        for (int next; (next = input.read()) != -1;) {
            if (next == '\n') return line.toString();
            check(line.length() < 4096, "test IPC request exceeds size limit");
            line.append((char) next);
        }
        check(line.isEmpty(), "incomplete test IPC request");
        return null;
    }

    private void checkCallbackMarkerAbsent() throws Exception {
        onEdt(() -> {
            var zone = client.getCampaign().getZone(GUID.valueOf(CALLBACK_MAP));
            check(zone.getAllTokens().stream().noneMatch(token -> token.getProperty(CALLBACK_MARKER) != null),
                    "no callback marker in fixture tokens");
            return null;
        });
    }

    private void deniedAndWrongGrants() throws Exception {
        String key = UUID.randomUUID().toString();
        var proposal = prepare(key, baseline);
        var wrong = grant(key, proposal);
        wrong.addProperty("id", UUID.randomUUID().toString());
        failRequest(send("approve_mutation", wrong), "state_unavailable");
        wrong = grant(key, proposal);
        wrong.addProperty("sessionId", UUID.randomUUID().toString());
        failRequest(send("approve_mutation", wrong), "state_unavailable");
        failRequest(send("approve_mutation", grant(UUID.randomUUID().toString(), proposal)), "state_unavailable");
        wrong = grant(key, proposal);
        wrong.addProperty("approved", true);
        failRequest(send("approve_mutation", wrong), "invalid_request");
        check(outgoing.isEmpty(), "wrong or caller-supplied grants cause no reads or writes");
        var cancelled = result(send("cancel_mutation", key(key)));
        checkOutcome(cancelled, proposal, "UNSENT", "CANCELLED");
        check(result(send("cancel_mutation", key(key))).equals(cancelled), "same cancellation returns same outcome");
        failRequest(send("approve_mutation", grant(key, proposal)), "state_unavailable");
        check(outgoing.isEmpty(), "cancelled proposal cannot be dispatched");
    }

    private void cancelBeforeDrain() throws Exception {
        String key = UUID.randomUUID().toString();
        String preparation = send("prepare_mutation", preparation(key));
        expectRead();
        var cancelled = result(send("cancel_mutation", key(key)));
        check(cancelled.get("id").isJsonNull() && cancelled.get("outcome").getAsString().equals("UNSENT")
                && cancelled.get("reason").getAsString().equals("CANCELLED"),
                "cancellation before a proposal settles without a grant");
        check(cancelled.equals(result(preparation)), "cancel also settles original preparation");
        var draining = result(send("prepare_mutation", preparation(UUID.randomUUID().toString())));
        check(draining.get("id").isJsonNull() && draining.get("sessionId").equals(cancelled.get("sessionId"))
                && draining.get("outcome").getAsString().equals("UNSENT")
                && draining.get("reason").getAsString().equals("REFRESH_FAILED"),
                "outstanding cancelled read temporarily prevents another proposal");
        check(outgoing.isEmpty(), "no second uncorrelated native map read");
        putZone(baseline);
        onEdt(() -> null);
        // The subsequent prepared-denial scenario proves this session remains available.
    }

    private void staleBaseline() throws Exception {
        String key = UUID.randomUUID().toString();
        var proposal = prepare(key, baseline);
        String approval = send("approve_mutation", grant(key, proposal));
        expectRead();
        var changed = baseline.toBuilder().setInitiative(baseline.getInitiative().toBuilder().setRound(2)).build();
        putZone(changed);
        checkOutcome(result(approval), proposal, "UNSENT", "STALE");
        check(outgoing.isEmpty(), "stale approval sends no command");
        baseline = changed;
    }

    private void verifiedAndReplay() throws Exception {
        String key = UUID.randomUUID().toString();
        var proposal = prepare(key, baseline);
        String approval = send("approve_mutation", grant(key, proposal));
        expectRead();
        failRequest(send("approve_mutation", grant(key, proposal)), "state_unavailable");
        putZone(baseline);
        var advanced = baseline.getInitiative().toBuilder().setCurrent(1).build();
        var expected = Message.newBuilder().setUpdateInitiativeMsg(UpdateInitiativeMsg.newBuilder().setList(advanced)).build();
        check(take().equals(expected), "exact approved full initiative list sent once");
        expectRead();
        String cancel = send("cancel_mutation", key(key));
        baseline = baseline.toBuilder().setInitiative(advanced).build();
        putZone(baseline);
        var verified = result(approval);
        checkOutcome(verified, proposal, "VERIFIED", "VERIFIED");
        check(verified.equals(result(cancel)), "post-dispatch cancellation retains verified outcome");
        failRequest(send("approve_mutation", grant(key, proposal)), "state_unavailable");
        check(outgoing.isEmpty(), "grant replay does not repeat native mutation");
    }

    private void scopeLoss() throws Exception {
        String key = UUID.randomUUID().toString();
        var proposal = prepare(key, baseline);
        fog(true);
        fog(false);
        onEdt(() -> null);
        failRequest(send("approve_mutation", grant(key, proposal)), "state_unavailable");
        var cancelled = result(send("cancel_mutation", key(key)));
        checkOutcome(cancelled, proposal, "UNSENT", "CLOSED");
        failRequest(send("prepare_mutation", preparation(UUID.randomUUID().toString())), "state_unavailable");
        check(responses.toString().contains("mutation_session_invalidated"),
                "observed transient scope loss permanently revokes writes");
        check(outgoing.isEmpty(), "scope loss sends no mutation");
    }

    private void fog(boolean value) {
        deliver(Message.newBuilder().setSetZoneHasFowMsg(SetZoneHasFowMsg.newBuilder()
                .setZoneGuid(baseline.getId()).setHasFow(value)).build());
    }

    private JsonObject prepare(String key, ZoneDto expected) throws Exception {
        String request = send("prepare_mutation", preparation(key));
        expectRead();
        putZone(expected);
        var proposal = result(request);
        var scope = proposal.getAsJsonObject("scope");
        check(scope.get("campaignId").getAsString().equals(campaign.getId())
                && scope.get("mapId").getAsString().equals(baseline.getId())
                && scope.get("playerName").getAsString().equals(PLAYER), "scope binds campaign, map and GM");
        check(proposal.get("operation").getAsString().equals("advance_initiative")
                && proposal.get("target").getAsString().equals(baseline.getId())
                && proposal.get("activityCursorReset").getAsBoolean(), "typed proposal and cursor reset");
        var before = InitiativeListDto.parseFrom(Base64.getDecoder().decode(proposal.get("expected").getAsString()));
        check(before.equals(expected.getInitiative()), "exact authoritative baseline serialized");
        check(outgoing.isEmpty(), "preparation sends only its map read");
        return proposal;
    }

    private static JsonObject key(String value) {
        var json = new JsonObject();
        json.addProperty("requestKey", value);
        return json;
    }

    private JsonObject preparation(String value) {
        var json = key(value);
        json.addProperty("operation", "advance_initiative");
        json.addProperty("mapId", baseline.getId());
        return json;
    }

    private static JsonObject grant(String key, JsonObject proposal) {
        var json = key(key);
        json.add("id", proposal.get("id"));
        json.add("sessionId", proposal.get("sessionId"));
        return json;
    }

    private String send(String operation, JsonObject parameters) throws Exception {
        String id = Integer.toString(++requestNumber);
        var request = new JsonObject();
        request.addProperty("id", id);
        request.addProperty("operation", operation);
        request.add("parameters", parameters);
        onEdt(() -> {
            NativeAdapter.respond(client, request.toString());
            return null;
        });
        return id;
    }

    private JsonObject response(String id) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            for (String line : responses.toString().split("\\R")) {
                if (line.isBlank()) continue;
                var json = JsonParser.parseString(line).getAsJsonObject();
                if (json.has("id") && json.get("id").getAsString().equals(id)) return json;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("Expected IPC response");
    }

    private JsonObject result(String id) throws Exception {
        var response = response(id);
        check(response.get("success").getAsBoolean(), "expected successful control response");
        return response.getAsJsonObject("result");
    }

    private void failRequest(String id, String error) throws Exception {
        var response = response(id);
        check(!response.get("success").getAsBoolean()
                && response.getAsJsonObject("error").get("code").getAsString().equals(error),
                "expected control rejection");
    }

    private static void checkOutcome(JsonObject result, JsonObject proposal, String outcome, String reason) {
        check(result.get("id").equals(proposal.get("id")) && result.get("sessionId").equals(proposal.get("sessionId"))
                && result.get("outcome").getAsString().equals(outcome)
                && result.get("reason").getAsString().equals(reason)
                && result.get("activityCursorReset").getAsBoolean(), "exact correlated mutation outcome");
    }

    private void expectRead() throws InterruptedException {
        check(take().equals(Message.newBuilder().setGetZoneMsg(GetZoneMsg.newBuilder().setZoneGuid(baseline.getId())).build()),
                "exact native authoritative map read");
    }

    private Message take() throws InterruptedException {
        var message = outgoing.poll(3, TimeUnit.SECONDS);
        check(message != null, "expected native message");
        return message;
    }

    private void putZone(ZoneDto zone) {
        deliver(Message.newBuilder().setPutZoneMsg(PutZoneMsg.newBuilder().setZone(zone)).build());
    }

    private void deliver(Message message) { NativeEvents.enqueue(client, message); }

    private Connection connection() {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getId" -> PLAYER;
                    case "isAlive" -> true;
                    case "sendMessage" -> {
                        outgoing.add(Message.parseFrom((byte[]) args[args.length - 1]));
                        yield null;
                    }
                    case "getError", "addMessageHandler", "removeMessageHandler", "addDisconnectHandler",
                            "removeDisconnectHandler", "addActivityListener", "removeActivityListener", "close" -> null;
                    default -> throw new AssertionError("Unexpected transport operation " + method.getName());
                });
    }

    private final class Fixture extends MapToolClient {
        private final ServerCommand commands;
        Fixture() throws Exception {
            super(new LocalPlayer(PLAYER, "fixture"), NativeMutationIpcTests.this.connection());
            commands = (ServerCommand) Proxy.newProxyInstance(ServerCommand.class.getClassLoader(),
                    new Class<?>[]{ServerCommand.class}, (proxy, method, args) -> {
                        if (!method.getName().equals("getZone")) throw new AssertionError("Unexpected server command");
                        outgoing.add(Message.newBuilder().setGetZoneMsg(GetZoneMsg.newBuilder()
                                .setZoneGuid(args[0].toString())).build());
                        return null;
                    });
        }
        @Override public ServerCommand getServerCommand() { return commands; }
        @Override public State getState() { return State.Connected; }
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

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
