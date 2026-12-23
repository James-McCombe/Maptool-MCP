// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.IntSupplier;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.ServerCommandClientImpl;
import net.rptools.maptool.client.functions.TokenMoveFunctions;
import net.rptools.maptool.client.script.javascript.JSMacro;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.addon.AddOnLibrary;
import net.rptools.maptool.server.proto.*;
import net.rptools.maptool.util.EventMacroUtil;

import static net.rptools.maptool.headless.FrameworkPursuitFixture.*;
import static net.rptools.maptool.headless.VanillaFixture.*;

/** Capture the native command sequence from either fixed synthetic pursuit profile. */
final class FrameworkPursuitCallbacks extends ServerCommandClientImpl {
    private static final GUID MAP = GUID.valueOf(MAP_ID);
    private static final String NAMESPACE = "fixture-pursuit";
    private static final String MOVE = "onTokenMove";
    private static final String REQUEST = "onInitiativeChangeRequest";
    private static final String COMMIT = "onInitiativeChange";
    private static final List<String> EVENTS = List.of(MOVE, REQUEST, COMMIT);

    private static String marker(String event, String stage) {
        return CombinedFixture.marker(event, stage, false);
    }

    // Script source is fixed. The native event passes the incoming ID and old round
    // as data to the anonymous JS context. No campaign value is evaluated as code.
    private static final Map<String, String> HANDLERS = Map.of(
            MOVE, marker(MOVE, "entry") + CombinedFixture.CLOSED_FRAME + marker(MOVE, "exit"),
            REQUEST, marker(REQUEST, "entry") + marker(REQUEST, "exit"),
            COMMIT, marker(COMMIT, "entry") + CombinedFixture.OLD_LIST
                    + "[h:done=js.eval('var t=MapTool.tokens.getTokenByID(args[0]);"
                    + " if (args[1] == 2) t.setProperty(\"FixtureCounter\",\"ready\");"
                    + " else t.setState(\"FixtureAlert\",true); return 1;',json.get(incoming,'token'),getInitiativeRound())]"
                    + "[h:assert(done == 1,'incomplete pursuit effect',0)]" + marker(COMMIT, "exit"));

    private final MapToolClient client;
    private final IntSupplier writes;
    private final boolean linked;
    private final boolean restricted;
    private RestrictedFixture.Timeline restrictedTimeline;
    private CampaignDto linkedBaseline;
    private Campaign campaign;
    private long generation;
    private Zone library;
    private ZoneDto libraryState;
    private volatile CombinedInitialization initialization;
    private AddOnLibrary combined;
    private volatile int calls;
    private volatile Capture active;
    private volatile boolean failed;

    FrameworkPursuitCallbacks(MapToolClient client, IntSupplier writes) {
        this(client, writes, false);
    }

    FrameworkPursuitCallbacks(MapToolClient client, IntSupplier writes, boolean linked) {
        this(client, writes, linked, false);
    }

    FrameworkPursuitCallbacks(MapToolClient client, IntSupplier writes, boolean linked, boolean restricted) {
        super(client);
        this.client = client;
        this.writes = writes;
        this.linked = linked;
        this.restricted = restricted;
    }

    boolean installed() { return library != null || combined != null; }

    void combinedData(CombinedInitialization init) {
        require(init != null && initialization == null && !installed() && !failed && active == null,
                "Unexpected combined initialization");
        initialization = init;
    }

    @Override public void updateData(String type, String namespace, GameDataValueDto value) {
        var init = initialization;
        try {
            require(init != null && !failed && active == null, "Data command outside combined initialization");
            init.sendData(type, namespace, value, () -> super.updateData(type, namespace, value));
        } catch (RuntimeException | Error failure) {
            failed = true;
            throw failure;
        }
    }

    void bindCombined(AddOnLibrary exact) {
        require(EventQueue.isDispatchThread() && initialization != null && exact != null
                && initialization.registered() == exact && !installed()
                && active == null && !failed && writes.getAsInt() == 0, "Unexpected combined library binding");
        campaign = client.getCampaign();
        generation = StageOne.campaignGeneration();
        combined = exact;
        if (linked) {
            linkedBaseline = restricted ? RestrictedFixture.baselineFor(campaign.toDto()) : LinkedFixture.baselineFor(campaign.toDto());
            if (restricted) restrictedTimeline = RestrictedFixture.timeline(linkedBaseline);
            LinkedFixture.assertCampaign(linkedBaseline, campaign.toDto());
        }
        checkCombined(0);
    }

    int combinedCalls() { return calls; }

    void checkCombined(int completedSteps) {
        try {
            require(combined != null && active == null && calls == callbacksAfter(completedSteps),
                    "Unexpected registered pursuit call count");
            context();
        } catch (RuntimeException | Error failure) {
            failed = true;
            throw failure;
        }
    }

    void install() {
        IsolatedNetworkGuard.requireMode(client instanceof IsolatedFrameworkPursuitIpc ? "client" : "offline");
        require(initialization == null && !installed() && EventQueue.isDispatchThread() && MapTool.getClient() == client
                && client.getPlayer().isGM() && NativeAddOns.isUnchangedEmptyHandshake(), "Invalid library scope");
        campaign = client.getCampaign();
        generation = StageOne.campaignGeneration();
        var lib = new Token();
        lib.setId(GUID.valueOf("A000000000000000000000000000000D"));
        lib.setName("Lib:" + NAMESPACE);
        lib.setOwnedByAll(false);
        lib.addOwner(client.getPlayer().getName());
        for (String event : EVENTS) {
            var button = new MacroButtonProperties(EVENTS.indexOf(event) + 1);
            button.setLabel(event);
            button.setCommand(HANDLERS.get(event));
            button.setAllowPlayerEdits(false);
            button.setTokenId(lib);
            lib.saveMacro(button);
        }
        library = new Zone();
        library.setName("Synthetic local pursuit handlers");
        library.setGrid(new SquareGrid());
        library.setBackgroundPaint(new DrawableColorPaint(0));
        library.setVisible(false);
        library.setHasFog(false);
        library.putToken(lib);
        libraryState = library.toDto();
        campaign.putZone(library);
        LibraryManager.reconcilePassiveTokens();
        context();
    }

    void uninstall() {
        require(EventQueue.isDispatchThread() && active == null, "Callback still active");
        if (combined != null) {
            // Retire only this sender's grant. The native registration belongs to the JVM.
            failed = true;
            combined = null;
        }
        if (library != null && client.getCampaign() == campaign && campaign.getZone(library.getId()) == library) {
            campaign.removeZone(library.getId());
            LibraryManager.reconcilePassiveTokens();
            NativeAdapter.selection.reconcile(client);
        }
        library = null;
    }

    boolean localLibrary(Zone zone) {
        if (zone == null || zone != library) return false;
        context();
        return true;
    }

    private Zone context() {
        require(!failed && EventQueue.isDispatchThread() && MapTool.getClient() == client
                && client.getCampaign() == campaign && StageOne.campaignGeneration() == generation
                && client.getPlayer().isGM() && MapTool.getServer() == null && MapTool.getFrame() == null
                && Window.getWindows().length == 0 && NativeExecution.activeCallbackInitialization() == null,
                "Lost pursuit writer context");
        var zone = campaign.getZone(MAP);
        require(zone != null && zone == NativeContext.currentZone() && zone.hasFog() == restricted
                && NativeContext.selection(zone).getSelectedTokenIds().isEmpty(), "Changed pursuit selection");
        if (combined == null) {
            require(NativeAddOns.isUnchangedEmptyHandshake() && library != null
                    && campaign.getZones().size() == 2 && campaign.getZone(library.getId()) == library
                    && libraryState.equals(library.toDto()), "Changed pursuit library");
        } else {
            var reference = IsolatedOrdinaryWriter.reference(restricted ? RestrictedFixture.advertisement() : linked ? LinkedFixture.advertisement() : CombinedFixture.advertisement());
            require(library == null && campaign.getZones().size() == (linked ? LinkedFixture.MAP_IDS.size() : 1)
                    && (!linked || LinkedFixture.MAP_IDS.stream().allMatch(id -> campaign.getZone(GUID.valueOf(id)) != null))
                    && NativeAddOns.isOnlyReference(reference)
                    && reference.assetKey().equals(combined.getAssetKey().toString())
                    && reference.version().equals(combined.getVersion().join())
                    && new LibraryManager().getLibrary(reference.namespace()).orElse(null) == combined
                    && combined.getLegacyEvents().size() == EVENTS.size()
                    && JSScriptEngine.hasAddOnContext("addon:" + reference.namespace())
                    && JSMacro.isFunctionDefined("js." + (restricted ? RestrictedFixture.FUNCTION : linked ? LinkedFixture.FUNCTION : CombinedFixture.FUNCTION)),
                    "Changed combined registration");
        }
        for (String event : EVENTS) {
            var handlers = new LibraryManager().getLegacyEventTargets(event).join();
            require(handlers.size() == 1 && namespace().equals(handlers.getFirst().getNamespace().join()),
                    "Changed pursuit event registry");
            if (combined != null) {
                require(handlers.getFirst() == combined && event.equals(combined.getLegacyEventHandlerName(event).join()
                        .orElse(null)), "Changed combined handler");
                var info = combined.getMTScriptMacroInfo(event).join().orElseThrow();
                require(info.trusted() && (restricted ? RestrictedFixture.handler(event) : linked ? LinkedFixture.handler(event) : CombinedFixture.handler(event))
                        .equals(info.macro()), "Changed handler body");
            }
        }
        return zone;
    }

    private String namespace() { return combined == null ? NAMESPACE : CombinedFixture.NAMESPACE; }

    Map<String, Object> evidence(int step) {
        if (restricted) return RestrictedFixture.evidence(restrictedTimeline, step);
        if (step % 2 == 0) return Map.of("phase", "move", "handler", MOVE,
                "expectedVeto", false, "effects", List.of("putToken"));
        if (linked) {
            var effects = new ArrayList<String>();
            for (int frame = 2; frame <= 5; frame++) {
                var delta = LinkedFixture.envelope(linkedBaseline, frame).getUpdateTokenPropertyMsg();
                var value = delta.getValues(1);
                effects.add(delta.getProperty().name() + ":" + delta.getZoneGuid() + ":" + delta.getTokenGuid()
                        + ":" + delta.getValues(0).getStringValue() + "="
                        + (value.hasBoolValue() ? Boolean.toString(value.getBoolValue()) : value.getStringValue()));
            }
            effects.add("updateInitiative");
            return Map.of("phase", "next", "handler", REQUEST + "," + COMMIT, "expectedVeto", false, "effects", effects);
        }
        int turn = step / 2;
        String incoming = ChaseFixture.ACTOR_IDS.get((turn + 1) % ChaseFixture.ACTOR_IDS.size());
        String effect = turn < ChaseFixture.ACTOR_IDS.size()
                ? "setProperty:" + incoming + ":" + PROPERTY + "=" + VALUE
                : "setState:" + incoming + ":" + STATE + "=true";
        return Map.of("phase", "next", "handler", REQUEST + "," + COMMIT,
                "expectedVeto", false, "effects", List.of(effect, "updateInitiative"));
    }

    void execute(ZoneDto baseline, int step, ZoneDto before, ZoneDto after) {
        require(active == null && writes.getAsInt() == frameAfter(step), "Unexpected pursuit callback phase");
        if (combined != null) require(calls == callbacksAfter(step), "Unexpected combined callback sequence");
        var zone = context();
        assertZone(before, zone.toDto());
        var capture = new Capture(zone, baseline, step, before, after);
        capture.assertFrame(capture.start);
        active = capture;
        try (var scope = new NativePresentation.Scope(null, capture.presentations, "isolated synthetic pursuit")) {
            if (capture.move) {
                capture.move();
            } else if (linked) {
                NativeTokenDeltas.run(client, capture.linkedEffects(), zone.getInitiativeList()::nextInitiative);
            } else {
                var delta = capture.first.getUpdateTokenPropertyMsg();
                var incoming = zone.getToken(GUID.valueOf(delta.getTokenGuid()));
                boolean property = delta.getProperty() == TokenUpdateDto.setProperty;
                NativeTokenDeltas.run(client, zone, incoming, property ? Token.Update.setProperty : Token.Update.setState,
                        property ? PROPERTY : STATE, property ? VALUE : Boolean.TRUE, zone.getInitiativeList()::nextInitiative);
            }
            capture.checkMarkers(capture.markers.size());
            require(zone == context() && writes.getAsInt() == frameAfter(step + 1), "Incomplete pursuit operation");
            if (combined != null) require(calls == callbacksAfter(step + 1), "Incomplete combined callbacks");
            capture.assertFrame(capture.end);
        } catch (RuntimeException | Error failure) {
            failed = true;
            throw failure;
        } finally {
            active = null;
        }
    }

    private int frameAfter(int step) {
        return restricted ? RestrictedFixture.framesAfterStep(step) : linked ? LinkedFixture.framesAfterStep(step) : framesAfterStep(step);
    }

    private int callbacksAfter(int step) {
        return restricted ? RestrictedFixture.callbacksAfterStep(step) : framesAfterStep(step);
    }

    private CampaignDto linkedCampaignAt(int frame) {
        return restricted ? restrictedTimeline.campaign(frame) : LinkedFixture.expectedCampaign(linkedBaseline, frame);
    }

    private Capture current() {
        var capture = active;
        if (capture == null || !EventQueue.isDispatchThread() || failed) {
            failed = true;
            throw new IllegalStateException("Command outside pursuit callback");
        }
        return capture;
    }

    // Local markers verify callback lifecycle. Restricted recipient messages have their own exact wire grant.
    @Override public void message(TextMessage message) {
        var c = current();
        try {
            if (restricted && message.getChannel() != TextMessage.Channel.SAY) {
                c.chat(message);
                return;
            }
            require(message.getChannel() == TextMessage.Channel.SAY && message.getTarget() == null
                    && client.getPlayer().getName().equals(message.getSource()) && c.seen < c.markers.size()
                    && c.markers.get(c.seen).equals(message.getMessage()), "Unexpected pursuit marker");
            int frame = c.move ? c.start + 1 : c.seen == 3 ? c.end - 1 : c.start;
            require(writes.getAsInt() == frame, "Pursuit marker in wrong order");
            c.assertFrame(frame);
            c.seen++;
            // Even markers are verified exits containing the JS function's actual
            // return value, including its private monotonic counter and arguments.
            if (combined != null && c.seen % 2 == 0) calls++;
        } catch (RuntimeException | Error failure) {
            failed = true;
            throw failure;
        }
    }

    @Override public void updateTokenProperty(GUID map, GUID id, Token.Update update, List<TokenPropertyValueDto> values) {
        var c = current();
        try {
            c.checkMarkers(3);
            int sent = writes.getAsInt();
            require(!c.move && sent >= c.start && sent < c.end - 1, "Unexpected pursuit delta position");
            var delta = c.envelope(sent + 1).getUpdateTokenPropertyMsg();
            require(JSScriptEngine.inTrustedContext()
                    && (combined == null || JSScriptEngine.getCurrentContext().name().equals("addon:" + namespace()))
                    && delta.getZoneGuid().equals(map.toString()) && delta.getTokenGuid().equals(id.toString())
                    && delta.getProperty().name().equals(update.name()) && delta.getValuesList().equals(values),
                    "Unexpected pursuit delta");
            c.assertFrame(sent + 1);
            super.updateTokenProperty(map, id, update, values);
        } catch (RuntimeException | Error failure) {
            failed = true;
            throw failure;
        }
    }

    @Override public void updateInitiative(InitiativeList list, Boolean permission) {
        var c = current();
        c.checkMarkers(4);
        require(!c.move && writes.getAsInt() == c.end - 1 && list == c.zone.getInitiativeList()
                && permission == null && list.toDto().equals(c.after.getInitiative()), "Unexpected pursuit initiative");
        c.assertFrame(c.end);
        // The native event runner can absorb a script error. A local change or
        // even a captured first frame cannot release the second on its own.
        NativeTokenDeltas.requireCompleted();
        super.updateInitiative(list, null);
    }

    private final class Capture {
        final Zone zone;
        final ZoneDto before, intermediate, after;
        final boolean move;
        final int start, end, receiptStart;
        final ZoneDto baseline;
        final Message first;
        final String path;
        final List<String> markers;
        final List<NativePresentation.Observation> presentations = new ArrayList<>();
        int seen, chats;

        Capture(Zone zone, ZoneDto baseline, int step, ZoneDto before, ZoneDto after) {
            this.zone = zone;
            this.baseline = baseline;
            this.before = before;
            this.after = after;
            start = frameAfter(step);
            end = frameAfter(step + 1);
            receiptStart = callbacksAfter(step);
            intermediate = linked ? LinkedFixture.zone(linkedCampaignAt(start + 1), MAP_ID)
                    : expectedZone(baseline, start + 1);
            first = envelope(start + 1);
            move = first.hasPutTokenMsg();
            if (move) {
                var actor = first.getPutTokenMsg().getToken();
                var pixels = new JsonArray();
                for (var cell : actor.getLastPath().getCellsList()) {
                    var point = zone.getGrid().convert(new CellPoint(cell.getX(), cell.getY()));
                    var entry = new JsonObject();
                    entry.addProperty("x", point.x);
                    entry.addProperty("y", point.y);
                    pixels.add(entry);
                }
                path = pixels.toString();
                String suffix = "|" + before.getName() + "|" + actor.getId() + "|1|0|" + path;
                markers = List.of(MOVE + "|entry" + suffix, MOVE + "|exit" + suffix
                        + receipt(1, "move", actor.getId()));
            } else {
                path = null;
                var args = new JsonObject();
                args.add("old", slot(before.getInitiative()));
                args.add("new", slot(after.getInitiative()));
                args.addProperty("direction", "NEXT");
                String suffix = "|" + before.getName() + "||";
                String incoming = after.getInitiative().getTokens(after.getInitiative().getCurrent()).getTokenId();
                markers = List.of(REQUEST + "|entry" + suffix + "0|" + args,
                        REQUEST + "|exit" + suffix + "0|" + args + receipt(1, "request", incoming),
                        COMMIT + "|entry" + suffix + args,
                        COMMIT + "|exit" + suffix + args + receipt(2, "commit", incoming));
            }
        }

        private String receipt(int offset, String phase, String actor) {
            return combined == null ? "" : "|" + (receiptStart + offset) + "|" + phase + "|" + actor
                    + "|" + before.getInitiative().getRound();
        }

        Message envelope(int frame) {
            return restricted ? restrictedTimeline.envelope(frame) : linked ? LinkedFixture.envelope(linkedBaseline, frame) : FrameworkPursuitFixture.envelope(baseline, frame);
        }

        void assertFrame(int frame) {
            if (linked) LinkedFixture.assertCampaign(linkedCampaignAt(frame), campaign.toDto());
            else assertZone(frame == start ? before : frame == end ? after : intermediate, zone.toDto());
        }

        List<NativeTokenDeltas.Effect> linkedEffects() {
            require(linked && !move && (restricted || start == 1 && end == LinkedFixture.FRAME_COUNT), "Unexpected linked effect scope");
            var effects = new ArrayList<NativeTokenDeltas.Effect>();
            for (int frame = start + 1; frame < end - (restricted ? 2 : 0); frame++) {
                var delta = envelope(frame).getUpdateTokenPropertyMsg();
                var targetZone = campaign.getZone(GUID.valueOf(delta.getZoneGuid()));
                var target = targetZone.getToken(GUID.valueOf(delta.getTokenGuid()));
                var update = Token.Update.valueOf(delta.getProperty().name());
                String name = delta.getValues(0).getStringValue();
                var value = delta.getValues(1);
                Object prior = update == Token.Update.setProperty ? target.getProperty(name) : target.getState(name);
                Object expected = value.hasBoolValue() ? value.getBoolValue() : value.getStringValue();
                effects.add(new NativeTokenDeltas.Effect(targetZone, target, update, name, prior, expected));
            }
            return List.copyOf(effects);
        }

        void move() {
            var approved = first.getPutTokenMsg().getToken();
            var actor = zone.getToken(GUID.valueOf(approved.getId()));
            var grid = zone.getGrid();
            var route = Path.fromDto(approved.getLastPath()).derive(grid, actor, actor);
            actor.setLastPath(route);
            var destination = grid.convert((CellPoint) route.getWayPointList().getLast());
            destination.x += (int) grid.getCenterOffset().x;
            destination.y += (int) grid.getCenterOffset().y;
            actor.moveDragAnchorTo(zone, destination);
            zone.putToken(actor);
            assertFrame(start + 1);
            var actual = NativeMoveToken.envelope(MAP_ID, actor.toDto());
            require(first.equals(actual), "Unexpected pursuit move");
            client.getConnection().sendMessage(actual);
            boolean veto = EventMacroUtil.pollEventHandlerForVeto(MOVE, namespace(), path, actor,
                    TokenMoveFunctions.ON_TOKEN_MOVE_DENY_VARIABLE,
                    Map.of(TokenMoveFunctions.ON_TOKEN_MOVE_COUNT_VARIABLE, 1));
            require(!veto, "Unexpected pursuit movement veto after publication");
            checkMarkers(2);
            if (restricted && RestrictedFixture.PC.equals(actor.getId().toString())) {
                var plan = RestrictedFog.plan(zone, actor);
                require(plan.frames().size() == 3, "Unexpected restricted fog count");
                for (int i = 0; i < 3; i++)
                    require(envelope(start + 2 + i).equals(plan.frames().get(i)), "Unexpected restricted fog frame");
                plan.send(new ServerCommandClientImpl(client));
                assertFrame(end);
            }
        }

        void chat(TextMessage message) {
            require(!move && seen == 3 && chats < 2 && writes.getAsInt() == end - 3 + chats,
                    "Unexpected restricted chat position");
            String incoming = after.getInitiative().getTokens(after.getInitiative().getCurrent()).getTokenId();
            RestrictedChat.verify(message, incoming, chats);
            require(presentations.size() == 3 + chats, "Incorrect local restricted chat filtering");
            if (chats == 1) {
                var local = presentations.get(3);
                require(local.kind().equals("chat") && !local.blocksReadiness()
                        && Integer.valueOf(TextMessage.Channel.GM).equals(local.details().get("channel"))
                        && message.getMessage().equals(local.details().get("message"))
                        && message.getSource().equals(local.details().get("source"))
                        && "".equals(local.details().get("target")), "Incorrect local GM chat");
            }
            assertFrame(end - 3 + chats);
            FrameworkPursuitCallbacks.super.message(message);
            chats++;
        }
        void checkMarkers(int count) {
            var markerPresentations = presentations.stream().filter(p -> Integer.valueOf(TextMessage.Channel.SAY).equals(p.details().get("channel"))).toList();
            int extra = restricted && !move && count == 4 ? 1 : 0;
            require(!failed && seen == count && markerPresentations.size() == count && presentations.size() == count + extra
                    && (extra == 0 || chats == 2), "Missing or extra pursuit presentation");
            for (int i = 0; i < count; i++) {
                var entry = markerPresentations.get(i);
                require(entry.kind().equals("chat") && !entry.blocksReadiness()
                        && markers.get(i).equals(entry.details().get("message"))
                        && client.getPlayer().getName().equals(entry.details().get("source"))
                        && "".equals(entry.details().get("target"))
                        && Integer.valueOf(TextMessage.Channel.SAY).equals(entry.details().get("channel")),
                        "Pursuit presentation differs");
            }
        }
    }

    private static JsonObject slot(InitiativeListDto list) {
        var entry = list.getTokens(list.getCurrent());
        var value = new JsonObject();
        value.addProperty("round", list.getRound());
        value.addProperty("offset", list.getCurrent());
        value.addProperty("initiative", entry.getState().getValue());
        value.addProperty("holding", entry.getHolding() ? 1 : 0);
        value.addProperty("token", entry.getTokenId());
        return value;
    }
}
