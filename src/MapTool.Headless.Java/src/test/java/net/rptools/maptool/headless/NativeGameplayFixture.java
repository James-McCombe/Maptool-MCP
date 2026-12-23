// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.InitiativeList;
import net.rptools.maptool.model.MacroButtonProperties;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.TextMessage;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.ServerCommand;
import net.rptools.maptool.server.proto.InitiativeListDto;
import net.rptools.maptool.server.proto.TokenPropertyValueDto;

/** Closed, in-process native gameplay callback fixture. One fresh JVM per scenario. */
final class NativeGameplayFixture implements AutoCloseable {
    static final String MAP = "Fixture gameplay map";
    static final String DECOY = "Fixture decoy map";
    static final String PLAYER = "native-gameplay-fixture";

    enum Script {
        REQUEST_ALLOW("onInitiativeChangeRequest", ""),
        REQUEST_VETO("onInitiativeChangeRequest", "[h:init.denyChange=1]"),
        REQUEST_ERROR("onInitiativeChangeRequest", "[h:fixtureUnknownFunction()]"),
        REQUEST_ASSERT("onInitiativeChangeRequest", "[h:assert(0,'fixture expected assertion failure',0)]"),
        REQUEST_ABORT("onInitiativeChangeRequest", "[h:abort(0)]"),
        REQUEST_VETO_ABORT("onInitiativeChangeRequest", "[h:init.denyChange=1][h:abort(0)]"),
        COMMIT("onInitiativeChange", ""),
        COMMIT_ERROR("onInitiativeChange", "[h:fixtureUnknownFunction()]"),
        COMMIT_ABORT("onInitiativeChange", "[h:abort(0)]"),
        MOVE_ALLOW("onTokenMove", ""),
        MOVE_VETO("onTokenMove", "[h:tokens.denyMove=1]"),
        MOVE_VETO_EFFECT("onTokenMove", "[h:crossesTrap=0]"
                + "[h,foreach(point,macro.args),code:{[h,if(json.get(point,'x') == -43 && json.get(point,'y') == 91):crossesTrap=1]}]"
                + "[h:lastPoint=json.get(macro.args,json.length(macro.args)-1)]"
                + "[h:lastIsTrap=if(json.get(lastPoint,'x') == -43 && json.get(lastPoint,'y') == 91,1,0)]"
                + "[h,if(crossesTrap == 1 && lastIsTrap == 0),code:{"
                + "[h:setProperty('FixtureEffect','veto-retained')][h:tokens.denyMove=1]};{}]");

        final String event;
        final String body;

        Script(String event, String body) {
            this.event = event;
            this.body = body;
        }

        String macro(int library) {
            if (event.equals("onTokenMove")) {
                return "[h:assert(tokens.denyMove == 0, 'fixture initial movement veto variable', 0)]"
                        + body + "[h:broadcast('fixture-hook|move|' + currentToken() + '|'"
                        + " + getCurrentMapName() + '|' + tokens.moveCount + '|' + macro.args)]";
            }
            return (event.equals("onInitiativeChangeRequest")
                    ? "[h:assert(init.denyChange == 0, 'fixture initial initiative veto variable', 0)]" : "")
                    + marker(library, "entry") + body + marker(library, "exit");
        }

        private String marker(int library, String stage) {
            String vote = event.equals("onInitiativeChangeRequest") ? " + init.denyChange + '|'" : " + '|'";
            return "[h:broadcast('fixture-hook|" + library + "|" + name() + "|" + stage
                    + "|' + getCurrentMapName() + '|' + currentToken() + '|'" + vote + " + macro.args)]";
        }
    }

    record Command(String kind, String target, String detail, InitiativeListDto state) {}
    record Capture(List<NativePresentation.Observation> presentations, List<Command> commands) {
        Capture {
            presentations = List.copyOf(presentations);
            commands = List.copyOf(commands);
        }
    }

    private final Zone zone = createZone(MAP);
    private final Zone decoy = createZone(DECOY);
    private final Map<Integer, Token> libraries = new HashMap<>();
    private final Map<Integer, List<Script>> scripts = new HashMap<>();
    private final List<String> rejected = new CopyOnWriteArrayList<>();
    private final SocketFreeClient client;
    private List<Command> commands;
    private Consumer<Command> observer;
    private Token approvedEffectTarget;
    private boolean effectApplied;

    private NativeGameplayFixture() throws Exception {
        client = new SocketFreeClient();
    }

    static NativeGameplayFixture start() throws Exception {
        require(!EventQueue.isDispatchThread(), "start fixture outside EDT");
        IsolatedNetworkGuard.requireMode("offline");
        require(IsolatedPreferencesFactory.isActive(), "isolated preferences required");
        require(GraphicsEnvironment.isHeadless() && Boolean.getBoolean("maptool.stageOne")
                && System.getProperty("MAPTOOL_DATADIR") != null, "isolated headless launcher required");
        var fixture = new NativeGameplayFixture();
        MapTool.initializeStageOne(fixture.client);
        EventQueue.invokeAndWait(() -> {
            fixture.client.getPlayer().setRole(Player.Role.GM);
            var campaign = new Campaign();
            campaign.putZone(fixture.zone);
            campaign.putZone(fixture.decoy);
            fixture.client.setCampaign(campaign);
            StageOne.campaignReceived();
            NativeAdapter.selection.reconcile(fixture.client);
            NativeContext.switchMap(fixture.zone);
            LibraryManager.reconcilePassiveTokens();
            fixture.verifyIsolation();
        });
        return fixture;
    }

    private static Zone createZone(String name) {
        var zone = new Zone();
        zone.setName(name);
        zone.setGrid(new SquareGrid());
        zone.setHasFog(false);
        zone.setBackgroundPaint(new DrawableColorPaint(0));
        return zone;
    }

    Zone zone() { return zone; }
    Zone decoy() { return decoy; }

    JsonObject read(String operation, JsonObject args) {
        require(EventQueue.isDispatchThread() && commands == null, "observer read must be outside capture on the EDT");
        require(operation.equals("get_encounter") || operation.equals("get_token_details"), "fixed fixture observer read only");
        verifyIsolation();
        var result = new GsonBuilder().serializeNulls().create().toJsonTree(NativeAdapter.execute(client, operation, args));
        verifyIsolation();
        return result.getAsJsonObject();
    }

    static String namespace(int library) { return "fixture-gameplay-" + library; }

    void addHandler(int library, Script script) {
        require(EventQueue.isDispatchThread() && commands == null, "install fixed scripts before native operation");
        require(library >= 1 && library <= 3, "fixture library number out of bounds");
        var token = libraries.computeIfAbsent(library, id -> {
            var value = new Token();
            value.setName("Lib:" + namespace(id));
            value.setOwnedByAll(false);
            value.addOwner(PLAYER);
            decoy.putToken(value);
            return value;
        });
        var installed = scripts.computeIfAbsent(library, ignored -> new ArrayList<>());
        require(installed.stream().noneMatch(existing -> existing.event.equals(script.event)),
                "duplicate synthetic library event");
        installed.add(script);
        var button = new MacroButtonProperties(installed.size());
        button.setLabel(script.event);
        button.setCommand(script.macro(library));
        button.setAllowPlayerEdits(false);
        button.setTokenId(token);
        token.saveMacro(button);
        LibraryManager.reconcilePassiveTokens();
    }

    Capture capture(Runnable operation) {
        return capture(null, ignored -> {}, operation);
    }

    Capture capture(Token approvedEffectTarget, Runnable operation) {
        return capture(approvedEffectTarget, ignored -> {}, operation);
    }

    Capture capture(Token approvedEffectTarget, Consumer<Command> observer, Runnable operation) {
        require(EventQueue.isDispatchThread() && commands == null, "one EDT operation at a time");
        verifyIsolation();
        if (approvedEffectTarget != null) require(zone.getToken(approvedEffectTarget.getId()) == approvedEffectTarget,
                "approved effect target belongs to synthetic operation map");
        this.approvedEffectTarget = approvedEffectTarget;
        this.effectApplied = false;
        this.observer = observer;
        commands = new ArrayList<>();
        var presentations = new ArrayList<NativePresentation.Observation>();
        try (var scope = new NativePresentation.Scope(null, presentations, "synthetic gameplay")) {
            // NativePresentation captures chat/error observations. No library/HTML capability
            // is supplied. The fixed scripts have no deferred or peer dispatch functions.
            operation.run();
            verifyIsolation();
            require(presentations.size() <= 32 && presentations.stream().allMatch(p -> p.kind().equals("chat")),
                    "unexpected synthetic presentation");
            return new Capture(presentations, commands);
        } finally {
            this.approvedEffectTarget = null;
            this.observer = null;
            commands = null;
            verifyIsolation();
        }
    }

    private void record(Command command) {
        require(commands != null && EventQueue.isDispatchThread() && commands.size() < 32,
                "unexpected or excessive synthetic command");
        commands.add(command);
        observer.accept(command);
    }

    private void verifyIsolation() {
        require(MapTool.getServer() == null && MapTool.getFrame() == null && Window.getWindows().length == 0,
                "fixture must not host a server or create a UI");
        require(client.getState() == MapToolClient.State.New && !client.getConnection().isAlive(),
                "fixture transport must remain unopened");
        require(NativeExecution.activeCallbackInitialization() == null, "fixture must not arm initialization");
        require(rejected.isEmpty(), "unexpected attempted command or transport: " + rejected);
    }

    private Object acceptCommand(String method, Object[] args) {
        if (commands != null && EventQueue.isDispatchThread()) {
            if (method.equals("message") && args.length == 1 && args[0] instanceof TextMessage message) {
                String detail = message.getMessage();
                if (message.getChannel() == TextMessage.Channel.SAY && PLAYER.equals(message.getSource())
                        && message.getTarget() == null && detail.length() < 4096
                        && allowedMarker(detail)) {
                    record(new Command(method, String.valueOf(message.getSource()), detail, zone.getInitiativeList().toDto()));
                    return null;
                }
            } else if (method.equals("updateInitiative") && args.length == 2
                    && args[0] == zone.getInitiativeList() && args[1] == null) {
                var state = ((InitiativeList) args[0]).toDto();
                record(new Command(method, state.getZoneId(), "full list", state));
                return null;
            } else if (method.equals("updateTokenProperty") && args.length == 4 && approvedEffectTarget != null
                    && args[0] == approvedEffectTarget && !effectApplied && args[1] == Token.Update.setProperty
                    && "FixtureEffect".equals(args[2]) && "veto-retained".equals(args[3])) {
                effectApplied = true;
                // Mirror only the documented local-model part of ServerCommandClientImpl's
                // native setter, with the already approved explicit synthetic zone. The desktop
                // delegate requires a renderer before applying the local update and then sends.
                approvedEffectTarget.updateProperty(zone, Token.Update.setProperty, List.of(
                        TokenPropertyValueDto.newBuilder().setStringValue("FixtureEffect").build(),
                        TokenPropertyValueDto.newBuilder().setStringValue("veto-retained").build()));
                record(new Command(method, approvedEffectTarget.getId().toString(),
                        "FixtureEffect=veto-retained", zone.getInitiativeList().toDto()));
                return null;
            }
        }
        return reject(method);
    }

    private boolean allowedMarker(String detail) {
        for (var entry : scripts.entrySet()) {
            for (var script : entry.getValue()) {
                if (script.event.equals("onTokenMove") && detail.startsWith("fixture-hook|move|")) return true;
                String prefix = "fixture-hook|" + entry.getKey() + "|" + script.name() + "|";
                if (detail.startsWith(prefix + "entry|") || detail.startsWith(prefix + "exit|")) return true;
            }
        }
        return false;
    }

    private Object reject(String operation) {
        rejected.add(operation);
        throw new IllegalStateException("Synthetic gameplay fixture rejected: " + operation);
    }

    @Override public void close() throws Exception {
        require(!EventQueue.isDispatchThread(), "close fixture outside EDT");
        EventQueue.invokeAndWait(this::verifyIsolation);
        client.close();
    }

    static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }

    private final class SocketFreeClient extends MapToolClient {
        private final ServerCommand sink;

        SocketFreeClient() throws java.security.GeneralSecurityException {
            super(new LocalPlayer(PLAYER, "fixture"), (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getId" -> PLAYER;
                        case "isAlive" -> false;
                        case "getError", "close", "addMessageHandler", "removeMessageHandler",
                                "addDisconnectHandler", "removeDisconnectHandler", "addActivityListener",
                                "removeActivityListener" -> null;
                        default -> reject(method.getName());
                    }));
            sink = (ServerCommand) Proxy.newProxyInstance(ServerCommand.class.getClassLoader(),
                    new Class<?>[]{ServerCommand.class}, (proxy, method, args) -> acceptCommand(method.getName(), args));
        }

        @Override public ServerCommand getServerCommand() { return sink; }
    }
}
