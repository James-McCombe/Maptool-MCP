// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.functions.TokenMoveFunctions;
import net.rptools.maptool.client.walker.astar.PathPreview;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.server.ServerCommand;
import net.rptools.maptool.server.proto.*;
import net.rptools.maptool.util.EventMacroUtil;

/** Closed native callback runner for the disposable offline and isolated gameplay trial. */
final class IsolatedGameplayCallbacks {
    private static final GUID MAP_ID = GUID.valueOf(VanillaFixture.MAP_ID);
    private static final GUID ACTOR_ID = GUID.valueOf(VanillaFixture.FIRST_ID);
    private static final GUID LIBRARY_ID = GUID.valueOf("A000000000000000000000000000000D");
    private static final String NAMESPACE = "fixture-gameplay-callbacks";
    private static final String MAP_NAME = "Synthetic vanilla map";
    private static final String PROPERTY = "FixtureEffect";
    private static final String VALUE = "veto-retained";
    private static final String PREFIX = "fixture-gameplay|";
    private static final List<String> PHASES = List.of("move", "reset", "prefix", "next");
    private static final List<PathPreview.Cell> ROUTE = List.of(new PathPreview.Cell(0, 0), new PathPreview.Cell(1, 0),
            new PathPreview.Cell(2, 0), new PathPreview.Cell(3, 0), new PathPreview.Cell(4, 0));
    private static final String MOVE = "onTokenMove";
    private static final String REQUEST = "onInitiativeChangeRequest";
    private static final String COMMIT = "onInitiativeChange";
    private static final String PIT = "[{\"x\":105,\"y\":5},{\"x\":145,\"y\":5},"
            + "{\"x\":145,\"y\":45},{\"x\":105,\"y\":45}]";

    private static final Map<String, String> SCRIPTS = Map.of(
            MOVE, "[h:assert(tokens.denyMove == 0 && tokens.moveCount == 1,'fixture movement context',0)]"
                    + moveMarker("entry") + "[h:crossesTrap=0]"
                    + "[h,foreach(point,macro.args),code:{[h,if(json.get(point,'x') == 100 && json.get(point,'y') == 0):crossesTrap=1]}]"
                    + "[h:lastPoint=json.get(macro.args,json.length(macro.args)-1)]"
                    + "[h:lastIsTrap=if(json.get(lastPoint,'x') == 100 && json.get(lastPoint,'y') == 0,1,0)]"
                    + "[h,if(crossesTrap == 1 && lastIsTrap == 0),code:{"
                    + "[h:setProperty('FixtureEffect','veto-retained')][h:tokens.denyMove=1]};{}]" + moveMarker("exit"),
            REQUEST, "[h:assert(init.denyChange == 0,'fixture initial initiative veto',0)]"
                    + initiativeMarker(REQUEST, "entry") + initiativeMarker(REQUEST, "exit"),
            COMMIT, initiativeMarker(COMMIT, "entry") + initiativeMarker(COMMIT, "exit"));

    record Plan(String phase, String handler, List<String> effects, boolean expectedVeto, ZoneDto after) {
        Plan { effects = List.copyOf(effects); }
    }

    private Campaign campaign;
    private MapToolClient owner;
    private long campaignGeneration;
    private Zone libraryZone;
    private TokenDto libraryState;
    private ZoneDto lastAfter;
    private PathDto originalRoute;
    private List<PathPreview.Cell> originalPrefix;
    private int completed;
    private volatile Capture active;
    private volatile boolean failed;

    private static String moveMarker(String stage) {
        return "[h:broadcast('" + PREFIX + MOVE + "|" + stage + "|' + getCurrentMapName() + '|' + currentToken()"
                + " + '|' + tokens.moveCount + '|' + tokens.denyMove + '|' + macro.args)]";
    }

    private static String initiativeMarker(String event, String stage) {
        String vote = event.equals(REQUEST) ? " + init.denyChange + '|'" : " + '|'";
        return "[h:broadcast('" + PREFIX + event + "|" + stage + "|' + getCurrentMapName() + '|' + currentToken() + '|'"
                + vote + " + macro.args)]";
    }

    /** Adds only a local, hidden synthetic library. The hosted campaign stays vanilla. */
    void install(MapToolClient client) {
        String mode = System.getProperty("isolated.mode");
        require("client".equals(mode) || "offline".equals(mode), "synthetic callback runner requires isolated client or offline mode");
        IsolatedNetworkGuard.requireMode(mode);
        require(EventQueue.isDispatchThread() && IsolatedPreferencesFactory.isActive() && owner == null
                && GraphicsEnvironment.isHeadless() && Boolean.getBoolean("maptool.stageOne")
                && MapTool.getClient() == client && client.getPlayer().isGM(), "synthetic callback installation unavailable");
        campaign = client.getCampaign();
        var target = campaign.getZone(MAP_ID);
        require(target != null && NativeContext.currentZone() == target, "synthetic target context unavailable");
        var baseline = target.toDto();
        VanillaFixture.assertCampaign(campaign.toDto(), VanillaFixture.baselineFor(baseline));
        owner = client;
        campaignGeneration = StageOne.campaignGeneration();
        lastAfter = baseline;
        var library = new Token();
        library.setId(LIBRARY_ID);
        library.setName("Lib:" + NAMESPACE);
        library.setOwnedByAll(false);
        library.addOwner(client.getPlayer().getName());
        int index = 0;
        for (String event : List.of(MOVE, REQUEST, COMMIT)) {
            var button = new MacroButtonProperties(++index);
            button.setLabel(event);
            button.setCommand(SCRIPTS.get(event));
            button.setAllowPlayerEdits(false);
            button.setTokenId(library);
            library.saveMacro(button);
        }
        libraryZone = new Zone();
        libraryZone.setName("Synthetic local callback library");
        libraryZone.setGrid(new SquareGrid());
        libraryZone.setBackgroundPaint(new DrawableColorPaint(0));
        libraryZone.setVisible(false);
        libraryZone.setHasFog(false);
        libraryZone.putToken(library);
        libraryState = library.toDto();
        campaign.putZone(libraryZone);
        LibraryManager.reconcilePassiveTokens();
        context(client);
    }

    void uninstall(MapToolClient client) {
        require(EventQueue.isDispatchThread() && active == null && owner == client, "synthetic callback cleanup unavailable");
        if (client.getCampaign() == campaign && campaign.getZone(libraryZone.getId()) == libraryZone) {
            campaign.removeZone(libraryZone.getId());
            LibraryManager.reconcilePassiveTokens();
            NativeAdapter.selection.reconcile(client);
        }
        owner = null;
    }

    boolean localLibrary(MapToolClient client, Zone candidate) {
        if (owner != client || candidate == null || candidate != libraryZone) return false;
        // An identity match alone is insufficient. The same strict native context and
        // immutable library-token proof used before execution must still hold.
        context(client);
        return true;
    }

    /** No macro send or execution command is delegated to the real sender. */
    ServerCommand commands(ServerCommand delegate) {
        return (ServerCommand) Proxy.newProxyInstance(ServerCommand.class.getClassLoader(), new Class<?>[]{ServerCommand.class},
                (proxy, method, args) -> {
                    var capture = active;
                    if (capture != null) return capture.command(method.getName(), args);
                    if (method.getName().equals("getZone") && args != null && args.length == 1 && MAP_ID.equals(args[0])) {
                        delegate.getZone(MAP_ID);
                        return null;
                    }
                    failed = true;
                    throw new IllegalStateException("Unapproved synthetic command: " + method.getName());
                });
    }

    Plan plan(MapToolClient client, ZoneDto baseline, String phase) {
        var zone = context(client);
        require(completed < PHASES.size() && PHASES.get(completed).equals(phase), "synthetic callback phase unavailable");
        VanillaFixture.assertZone(lastAfter, baseline);
        VanillaFixture.assertZone(baseline, zone.toDto());
        var actor = VanillaFixture.token(baseline, VanillaFixture.FIRST_ID);
        return switch (phase) {
            case "move" -> new Plan(phase, MOVE, List.of("putToken", "putToken:FixtureEffect=veto-retained"), true,
                    replace(baseline, NativeMoveToken.moved(actor, zone.getGrid(), ROUTE).toBuilder().putProperties(PROPERTY, VALUE).build()));
            case "reset" -> new Plan(phase, "none", List.of("putToken"), false,
                    replace(baseline, actor.toBuilder().setX(0).setY(0).setLastX(0).setLastY(0).clearLastPath().build()));
            case "prefix" -> new Plan(phase, MOVE, List.of("putToken"), false,
                    replace(baseline, NativeMoveToken.moved(actor, zone.getGrid(), originalPrefix)));
            case "next" -> new Plan(phase, REQUEST + "," + COMMIT, List.of("updateInitiative"), false,
                    baseline.toBuilder().setInitiative(baseline.getInitiative().toBuilder().setCurrent(1)).build());
            default -> throw new IllegalStateException("Unknown synthetic phase");
        };
    }

    void execute(MapToolClient client, ZoneDto baseline, Plan plan, Consumer<Message> send) {
        var zone = context(client);
        require(active == null && plan(client, baseline, plan.phase()).equals(plan), "synthetic callback proposal differs");
        var capture = new Capture(client, zone, baseline, plan, send);
        active = capture;
        try (var scope = new NativePresentation.Scope(null, capture.presentations, "isolated synthetic gameplay")) {
            switch (plan.phase()) {
                case "move", "prefix" -> {
                    var actor = zone.getToken(ACTOR_ID);
                    var route = plan.phase().equals("move") ? ROUTE : originalPrefix;
                    commitMove(zone, actor, route);
                    capture.emit(NativeMoveToken.envelope(VanillaFixture.MAP_ID, actor.toDto()));
                    if (plan.phase().equals("move")) {
                        originalRoute = actor.toDto().getLastPath();
                        originalPrefix = firstPitPrefix(zone, actor, Path.fromDto(originalRoute));
                    }
                    var eventArgs = pathPixels(zone, actor.getLastPath());
                    var targets = new LibraryManager().getLegacyEventTargets(MOVE).join();
                    require(targets.size() == 1 && targets.getFirst().getNamespace().join().equals(NAMESPACE), "unexpected movement handler");
                    // The pinned TokenMoveFunctions outer caller requires a renderer to encode
                    // the path. Use its actual veto interpreter with native explicit-grid args.
                    boolean veto = EventMacroUtil.pollEventHandlerForVeto(MOVE, NAMESPACE, eventArgs, actor,
                            TokenMoveFunctions.ON_TOKEN_MOVE_DENY_VARIABLE,
                            Map.of(TokenMoveFunctions.ON_TOKEN_MOVE_COUNT_VARIABLE, 1));
                    require(veto == plan.expectedVeto(), "actual movement callback vote differs");
                }
                case "reset" -> {
                    var actor = zone.getToken(ACTOR_ID);
                    require(actor.toDto().getLastPath().equals(originalRoute), "original recorded route unavailable for reset");
                    var start = zone.getGrid().convert((CellPoint) actor.getLastPath().getCellPath().getFirst());
                    // Token.setX/Y retain the previous coordinates. A second assignment
                    // puts both the current and previous positions back at the start.
                    actor.setX(start.x); actor.setY(start.y);
                    actor.setX(start.x); actor.setY(start.y);
                    actor.setLastPath(null);
                    zone.putToken(actor);
                    capture.emit(NativeMoveToken.envelope(VanillaFixture.MAP_ID, actor.toDto()));
                }
                case "next" -> zone.getInitiativeList().nextInitiative();
                default -> throw new IllegalStateException("Unknown synthetic phase");
            }
            capture.complete();
            context(client);
            VanillaFixture.assertZone(plan.after(), zone.toDto());
            lastAfter = plan.after();
            completed++;
        } catch (RuntimeException | Error failure) {
            failed = true;
            throw failure;
        } finally {
            active = null;
        }
    }

    private Zone context(MapToolClient client) {
        require(EventQueue.isDispatchThread() && !failed && owner == client && MapTool.getClient() == client
                && client.getCampaign() == campaign && StageOne.campaignGeneration() == campaignGeneration
                && NativeAddOns.isUnchangedEmptyHandshake() && client.getPlayer().isGM() && MapTool.getServer() == null
                && MapTool.getFrame() == null && Window.getWindows().length == 0 && NativeExecution.activeCallbackInitialization() == null,
                "closed synthetic callback context unavailable");
        var zone = campaign.getZone(MAP_ID);
        require(zone != null && NativeContext.currentZone() == zone && !zone.hasFog() && MAP_NAME.equals(zone.getName())
                && campaign.getId().toString().equals(VanillaFixture.CAMPAIGN_ID) && campaign.getZones().size() == 2
                && campaign.getZone(libraryZone.getId()) == libraryZone && libraryZone.getAllTokens().size() == 1
                && libraryZone.getToken(LIBRARY_ID).toDto().equals(libraryState), "synthetic library or map drift");
        for (String event : List.of(MOVE, REQUEST, COMMIT)) {
            var handlers = new LibraryManager().getLegacyEventTargets(event).join();
            require(handlers.size() == 1 && handlers.getFirst().getNamespace().join().equals(NAMESPACE), "synthetic event registry drift");
        }
        return zone;
    }

    private final class Capture {
        final MapToolClient client;
        final Zone zone;
        final Plan plan;
        final Consumer<Message> send;
        final List<Message> frames;
        final List<String> markers;
        final List<NativePresentation.Observation> presentations = new ArrayList<>();
        int frameIndex, markerIndex;

        Capture(MapToolClient client, Zone zone, ZoneDto baseline, Plan plan, Consumer<Message> send) {
            this.client = client;
            this.zone = zone;
            this.plan = plan;
            this.send = send;
            var afterActor = VanillaFixture.token(plan.after(), VanillaFixture.FIRST_ID);
            switch (plan.phase()) {
                case "move" -> {
                    var moved = NativeMoveToken.moved(VanillaFixture.token(baseline, VanillaFixture.FIRST_ID), zone.getGrid(), ROUTE);
                    frames = List.of(NativeMoveToken.envelope(VanillaFixture.MAP_ID, moved), NativeMoveToken.envelope(VanillaFixture.MAP_ID, afterActor));
                    markers = movementMarkers(zone, ROUTE, 1);
                }
                case "prefix" -> {
                    frames = List.of(NativeMoveToken.envelope(VanillaFixture.MAP_ID, afterActor));
                    markers = movementMarkers(zone, originalPrefix, 0);
                }
                case "reset" -> {
                    frames = List.of(NativeMoveToken.envelope(VanillaFixture.MAP_ID, afterActor));
                    markers = List.of();
                }
                case "next" -> {
                    frames = List.of(Message.newBuilder().setUpdateInitiativeMsg(UpdateInitiativeMsg.newBuilder()
                            .setList(plan.after().getInitiative())).build());
                    markers = initiativeMarkers(baseline.getInitiative(), plan.after().getInitiative());
                }
                default -> throw new IllegalStateException("Unknown capture phase");
            }
        }

        Object command(String method, Object[] args) {
            try {
                require(EventQueue.isDispatchThread() && active == this && !failed, "unexpected callback command thread");
                if (method.equals("message") && args.length == 1 && args[0] instanceof TextMessage message) {
                    require(message.getChannel() == TextMessage.Channel.SAY && message.getTarget() == null
                            && client.getPlayer().getName().equals(message.getSource()) && markerIndex < markers.size()
                            && markers.get(markerIndex).equals(message.getMessage()), "unexpected native callback marker");
                    if (plan.phase().equals("move")) require(frameIndex == (markerIndex == 0 ? 1 : 2), "move callback/effect order differs");
                    if (plan.phase().equals("prefix")) require(frameIndex == 1, "prefix callback precedes publication");
                    if (plan.phase().equals("next")) require(frameIndex == 0, "initiative callback follows publication");
                    markerIndex++;
                    return null;
                }
                if (method.equals("updateTokenProperty") && args.length == 4 && plan.phase().equals("move")
                        && markerIndex == 1 && frameIndex == 1 && args[0] == zone.getToken(ACTOR_ID)
                        && args[1] == Token.Update.setProperty && PROPERTY.equals(args[2]) && VALUE.equals(args[3])) {
                    var actor = (Token) args[0];
                    require(actor.getProperty(PROPERTY) == null, "property effect already present");
                    // As in the pinned native setter, apply the local native update first.
                    // The synthetic trial publishes its entire validated token as a distinct
                    // exact frame since the desktop setter requires a renderer to resolve the zone.
                    actor.updateProperty(zone, Token.Update.setProperty, List.of(
                            TokenPropertyValueDto.newBuilder().setStringValue(PROPERTY).build(),
                            TokenPropertyValueDto.newBuilder().setStringValue(VALUE).build()));
                    emit(NativeMoveToken.envelope(VanillaFixture.MAP_ID, actor.toDto()));
                    return null;
                }
                if (method.equals("updateInitiative") && args.length == 2 && plan.phase().equals("next")
                        && markerIndex == markers.size() && args[0] == zone.getInitiativeList() && args[1] == null) {
                    emit(Message.newBuilder().setUpdateInitiativeMsg(UpdateInitiativeMsg.newBuilder()
                            .setList(((InitiativeList) args[0]).toDto())).build());
                    return null;
                }
                throw new IllegalStateException("Unapproved synthetic callback command: " + method);
            } catch (RuntimeException | Error failure) {
                failed = true;
                throw failure;
            }
        }

        void emit(Message actual) {
            require(!failed && frameIndex < frames.size() && frames.get(frameIndex).equals(actual), "synthetic callback frame differs");
            frameIndex++;
            send.accept(actual);
        }

        void complete() {
            require(!failed && frameIndex == frames.size() && markerIndex == markers.size()
                    && presentations.size() == markers.size(), "synthetic callback completion missing or unexpected");
            for (int i = 0; i < markers.size(); i++) {
                var observation = presentations.get(i);
                require(observation.kind().equals("chat") && !observation.blocksReadiness()
                        && markers.get(i).equals(observation.details().get("message")), "native presentation/error differs");
            }
        }
    }

    private static List<String> movementMarkers(Zone zone, List<PathPreview.Cell> route, int exitVote) {
        String suffix = MAP_NAME + "|" + VanillaFixture.FIRST_ID + "|1|";
        String args = pathPixels(zone, path(route));
        return List.of(PREFIX + MOVE + "|entry|" + suffix + "0|" + args,
                PREFIX + MOVE + "|exit|" + suffix + exitVote + "|" + args);
    }

    private static List<String> initiativeMarkers(InitiativeListDto before, InitiativeListDto after) {
        var args = new JsonObject();
        args.add("old", slot(before, before.getCurrent()));
        args.add("new", slot(after, after.getCurrent()));
        args.addProperty("direction", "NEXT");
        String suffix = MAP_NAME + "||";
        return List.of(PREFIX + REQUEST + "|entry|" + suffix + "0|" + args,
                PREFIX + REQUEST + "|exit|" + suffix + "0|" + args,
                PREFIX + COMMIT + "|entry|" + suffix + "|" + args,
                PREFIX + COMMIT + "|exit|" + suffix + "|" + args);
    }

    private static JsonObject slot(InitiativeListDto list, int offset) {
        var entry = list.getTokens(offset);
        var value = new JsonObject();
        value.addProperty("round", list.getRound());
        value.addProperty("offset", offset);
        value.addProperty("initiative", entry.hasState() ? entry.getState().getValue() : "");
        value.addProperty("holding", entry.getHolding() ? 1 : 0);
        value.addProperty("token", entry.getTokenId());
        return value;
    }

    private static ZoneDto replace(ZoneDto baseline, TokenDto actor) {
        var builder = baseline.toBuilder();
        for (int i = 0; i < builder.getTokensCount(); i++) if (builder.getTokens(i).getId().equals(actor.getId()))
            return builder.setTokens(i, actor).build();
        throw new IllegalStateException("Synthetic actor unavailable");
    }

    private static void commitMove(Zone zone, Token actor, List<PathPreview.Cell> route) {
        var nativePath = path(route).derive(zone.getGrid(), actor, actor);
        actor.setLastPath(nativePath);
        var destination = zone.getGrid().convert((CellPoint) nativePath.getWayPointList().getLast());
        var center = zone.getGrid().getCenterOffset();
        destination.x += (int) center.x;
        destination.y += (int) center.y;
        actor.moveDragAnchorTo(zone, destination);
        zone.putToken(actor);
    }

    private static Path<CellPoint> path(List<PathPreview.Cell> cells) {
        var result = new Path<CellPoint>();
        var points = cells.stream().map(cell -> new CellPoint(cell.x(), cell.y())).toList();
        result.appendWaypoint(points.getFirst());
        result.appendPartialPath(points.subList(1, points.size()));
        return result;
    }

    private static String pathPixels(Zone zone, Path<?> route) {
        var result = new JsonArray();
        for (var cell : route.getCellPath()) {
            var point = zone.getGrid().convert((CellPoint) cell);
            var value = new JsonObject();
            value.addProperty("x", point.x);
            value.addProperty("y", point.y);
            result.add(value);
        }
        return result.toString();
    }

    private static List<PathPreview.Cell> firstPitPrefix(Zone zone, Token actor, Path<?> recorded) {
        try {
            // Reuse the same pinned native geometry boundary as the offline movement proof.
            var method = TokenMoveFunctions.class.getDeclaredMethod("crossedPoints", Zone.class, Token.class, String.class, String.class);
            method.setAccessible(true);
            var hits = (List<?>) method.invoke(TokenMoveFunctions.getInstance(), zone, actor, PIT, pathPixels(zone, recorded));
            require(hits.equals(List.of(Map.of("x", 100, "y", 0))), "expected single native pit intersection");
            var result = new ArrayList<PathPreview.Cell>();
            for (var point : recorded.getCellPath()) {
                var cell = (CellPoint) point;
                result.add(new PathPreview.Cell(cell.x, cell.y));
                var anchor = zone.getGrid().convert(cell);
                if (hits.contains(Map.of("x", anchor.x, "y", anchor.y))) return List.copyOf(result);
            }
            throw new IllegalStateException("Native pit entry missing from recorded route");
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Pinned native pit geometry unavailable", failure);
        }
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
