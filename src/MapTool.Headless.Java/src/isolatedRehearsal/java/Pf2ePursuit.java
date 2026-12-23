// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import static net.rptools.maptool.headless.Pf2eTurns.require;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.ServerCommandClientImpl;
import net.rptools.maptool.client.functions.TokenMoveFunctions;
import net.rptools.maptool.client.script.javascript.JSContext;
import net.rptools.maptool.client.script.javascript.JSMacro;
import net.rptools.maptool.client.script.javascript.JSScriptEngine;
import net.rptools.maptool.client.ui.htmlframe.HTMLFrameFactory;
import net.rptools.maptool.client.walker.WalkerMetric;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.CellPoint;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.InitiativeList;
import net.rptools.maptool.model.Path;
import net.rptools.maptool.model.TextMessage;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.InitiativeListDto;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.ServerPolicyDto;
import net.rptools.maptool.server.proto.TokenPropertyValueDto;
import net.rptools.maptool.util.EventMacroUtil;

/** One offline two-round run. The fixture proxy admits only reviewed commands into this sink. */
final class Pf2ePursuit extends ServerCommandClientImpl {
    private static final String MOVE = "onTokenMove";
    private static final String INITIATIVE = "onInitiativeChange";
    private static final String NS = "ca.pz2e";
    private static final Map<String, String> MACROS = Map.of(
            MOVE, "94ea3530f1835d8469a9045deb65b54c06437bf950c89a40b1217e7c31450c35",
            INITIATIVE, "e42de8ab5eacf3f63e033c90826d38ee95d4771b285fd2ed0917505d06c13db0",
            "isLibraryLoaded", "9929250c546646723ab18e63a1e398476d8ee2892dc1c183331660a8dd394402");

    private final NativeFixtureClient.Pursuit client;
    private final NativeExecution.Authorization authorization;
    private final Campaign campaign;
    private final boolean campaignDtoRoundTrip;
    private final Pf2eFogReceiver receiver;
    private final Zone zone;
    private final JSContext registered;
    private final ServerPolicyDto policy;
    private final List<NativePresentation.Observation> observations = new ArrayList<>();
    private CampaignDto expected;
    private InitiativeListDto next;
    private List<NativeTokenDeltas.Effect> effects;
    private int sent;
    private int recipients;
    private boolean advanced;
    private volatile int moves;
    private volatile int advances;
    private volatile int tokenDeltas;
    private volatile int chats;
    private volatile int fogFrames;
    private volatile Pf2eGameplayEncoder encoder;
    private volatile Pf2eGameplayReceiver gameplayReceiver;
    private final List<Message> stateFrames = new ArrayList<>(16);
    private record MovementEvidence(int cost, int steps, String stop, int dx, int dy) {}
    private MovementEvidence pendingMove;
    private volatile List<MovementEvidence> verifiedMoves = List.of();
    private volatile Pf2eMaskBudget masks;
    private volatile int round;
    private volatile String phase = "registration";
    private volatile NativeTokenDeltas.Evidence evidence;

    Pf2ePursuit(NativeFixtureClient.Pursuit client, NativeExecution.Authorization authorization,
                Campaign packedReceiver) {
        super(client);
        this.client = client;
        this.authorization = authorization;
        campaignDtoRoundTrip = packedReceiver != null;
        campaign = client.getCampaign();
        zone = NativeContext.currentZone();
        receiver = campaignDtoRoundTrip ? new Pf2eFogReceiver(packedReceiver, zone) : null;
        // PF2E's onInit explicitly calls js.createNS and loads scripts through
        // js.evalURI. This named context is separate from the add-on lifecycle context.
        registered = JSScriptEngine.getContexts().stream().filter(context -> NS.equals(context.name()))
                .findFirst().orElseThrow();
        // Match the independently observed sandbox policy on the unstarted local fixture.
        // Campaign saves do not carry these multiplayer settings.
        var settings = client.getServerPolicy();
        settings.setMovementMetric(WalkerMetric.ONE_TWO_ONE);
        settings.setUsingAstarPathfinding(true);
        settings.setVblBlocksMove(false);
        settings.setIsMovementLocked(false);
        settings.setAutoRevealOnMovement(true);
        settings.setPlayersCanRevealVision(true);
        settings.setGmRevealsVisionForUnownedTokens(false);
        settings.setUseIndividualViews(false);
        settings.setUseIndividualFOW(false);
        client.setServerPolicy(settings);
        policy = client.getServerPolicy().toDto();
    }

    void begin() {
        IsolatedNetworkGuard.requireMode("offline");
        client.bind(this);
        context();
        phase = "roster-and-links";
        require(zone.hasFog() && zone.getVisionType() == Zone.VisionType.NIGHT && !zone.getWaypointExposureToggle());
        Pf2eTurns.roster(zone, 0);
        var linked = Pf2eTurns.effects(campaign, zone, 1);
        require(linked.size() == 15);
        checkHistory();
        round = zone.getInitiativeList().getRound();
        expected = campaign.toDto();
        phase = "gameplay-encoder";
        encoder = new Pf2eGameplayEncoder(client, zone);
        phase = "state-receiver";
        gameplayReceiver = new Pf2eGameplayReceiver(zone, linked);
    }

    private void checkHistory() {
        var actor = zone.getInitiativeList().getToken(1);
        var history = zone.getExposedAreaMetaData();
        require(!actor.getId().equals(actor.getExposedAreaGUID()) && history.containsKey(actor.getId())
                && history.containsKey(actor.getExposedAreaGUID())
                && Pf2eFog.tokenHistoryAlias(zone, actor) == !campaignDtoRoundTrip);
    }

    private void context() {
        NativeExecution.requirePrerequisites(authorization);
        require(NativeExecution.state(authorization) == NativeExecution.State.READY
                && NativeExecution.activeCallbackInitialization() == null && !NativeExecution.executionReady(authorization)
                && client.deltaSender() == this && MapTool.getServer() == null && MapTool.getFrame() == null
                && Window.getWindows().length == 0 && client.getServerPolicy().toDto().equals(policy)
                && client.getCampaign() == campaign && zone != null && campaign.getZone(zone.getId()) == zone
                && NativeContext.currentZone() == zone && NativeContext.selection(zone).getSelectedTokenIds().isEmpty());
        var library = authorization.library();
        var registry = new LibraryManager();
        require(NativeAddOns.isOnlyReference(NativeConnectedFixtureClient.PF2E_REFERENCE)
                && registry.getLibrary(NS).orElse(null) == library && registry.getLibrary("DateTime").isEmpty()
                && library.getLegacyEvents().equals(Set.of(MOVE, INITIATIVE, "onMouseOver"))
                && registry.getLegacyEventTargets("onInitiativeChangeRequest").join().isEmpty()
                && JSScriptEngine.hasAddOnContext("addon:" + NS) && registered.trusted()
                && JSScriptEngine.getContexts().stream().anyMatch(context -> context == registered));
        for (String name : List.of("on_turn_begin", "on_round_begin", "chat_display", "calculate_bonus", "view_inventory"))
            require(JSMacro.isFunctionDefined("js." + NS + "." + name));
        for (String event : List.of(MOVE, INITIATIVE)) {
            var handlers = registry.getLegacyEventTargets(event).join();
            require(handlers.size() == 1 && handlers.getFirst() == library
                    && library.getLegacyEventHandlerName(event).join().orElseThrow().equals(event));
        }
        for (var entry : MACROS.entrySet()) {
            var script = library.getMTScriptMacroInfo(entry.getKey()).join().orElseThrow();
            require(script.trusted() && entry.getValue().equals(Pf2eTurns.digest(script.macro().replace("\r\n", "\n"))));
        }
    }

    void perform(int step) {
        phase = "operation-preflight";
        context();
        require(step == moves + advances && step >= 0 && step < 20 && expected.equals(campaign.toDto()));
        require(stateFrames.isEmpty() && encoder.count() == Pf2eGameplayEncoder.expectedCount(step));
        Pf2eTurns.roster(zone, advances);
        observations.clear();
        try (var scope = new NativePresentation.Scope(authorization.library(), observations, "offline pursuit")) {
            if (step % 2 == 0) move();
            else advance();
        }
        phase = "operation-settlement";
        require(expected.equals(campaign.toDto()));
        // Apply only after the archive and the sender's scoped delta authorization
        // have returned. Relay-only chat and separate fog evidence stay outside.
        phase = "state-receive";
        gameplayReceiver.replay(step, stateFrames, effects, next);
        stateFrames.clear();
        next = null;
        effects = null;
        require(expected.equals(campaign.toDto()));
    }

    void verify(int step) {
        phase = "operation-verification";
        context();
        require(expected.equals(campaign.toDto()) && step == moves + advances);
        require(encoder.count() == Pf2eGameplayEncoder.expectedCount(step + 1));
        gameplayReceiver.verify(step + 1);
        checkHistory();
        if (step % 2 == 0) {
            require(pendingMove != null && verifiedMoves.size() == moves);
            var verified = new ArrayList<>(verifiedMoves);
            verified.add(pendingMove);
            verifiedMoves = List.copyOf(verified);
            pendingMove = null;
            moves++;
        }
        else advances++;
        Pf2eTurns.roster(zone, advances);
        round = zone.getInitiativeList().getRound();
        if (step == 19) {
            require(moves == 10 && advances == 10 && tokenDeltas == 102 && chats == 20 && round == 4 && fogFrames == 6);
            if (receiver != null) receiver.verify();
            phase = "complete";
        }
    }

    private void move() {
        phase = "native-path";
        var actor = zone.getInitiativeList().getCurrentToken();
        boolean pc = moves % 5 == 1;
        require(actor.getHasSight() && actor.hasOwners() == pc && !actor.isOwner(client.getPlayer().getName())
                && Pf2eFog.eligibility(zone, actor, client.getServerPolicy(), client.getPlayer()).expose() == pc);
        var decision = Pf2eMovement.plan(client, zone, actor, moves);
        var moved = decision.moved();
        require(expected.equals(campaign.toDto()) && moved.getId().equals(actor.getId().toString()));
        var projection = expected.toBuilder();
        var map = Pf2eTurns.zone(projection, zone.getId().toString());
        Pf2eTurns.token(map, moved.getId()).clear().mergeFrom(moved);
        expected = projection.build();
        phase = "movement-history";
        var grid = zone.getGrid();
        var route = Path.fromDto(moved.getLastPath()).derive(grid, actor, actor);
        var pixels = new JsonArray();
        for (var cell : moved.getLastPath().getCellsList()) {
            var point = grid.convert(new CellPoint(cell.getX(), cell.getY()));
            var entry = new JsonObject();
            entry.addProperty("x", point.x);
            entry.addProperty("y", point.y);
            pixels.add(entry);
        }
        var destination = grid.convert((CellPoint) route.getWayPointList().getLast());
        destination.x += (int) grid.getCenterOffset().x;
        destination.y += (int) grid.getCenterOffset().y;
        actor.setLastPath(route);
        actor.moveDragAnchorTo(zone, destination);
        zone.putToken(actor);
        require(expected.equals(campaign.toDto()));
        phase = "encode-movement";
        stateFrames.add(encoder.put(actor, moved));
        require(expected.equals(campaign.toDto()));
        phase = "onTokenMove";
        require(!HTMLFrameFactory.isVisible(true, actor.getName() + "'s Inventory"));
        boolean veto = EventMacroUtil.pollEventHandlerForVeto(MOVE, NS, pixels.toString(), actor,
                TokenMoveFunctions.ON_TOKEN_MOVE_DENY_VARIABLE, Map.of(TokenMoveFunctions.ON_TOKEN_MOVE_COUNT_VARIABLE, 1));
        require(!veto && observations.isEmpty() && client.attempts().isEmpty() && expected.equals(campaign.toDto()));

        phase = "fog-project";
        if (pc) masks = new Pf2eMaskBudget();
        var fog = Pf2eFog.project(zone, actor, client.getServerPolicy(), client.getPlayer(),
                pc ? masks : new Pf2eMaskBudget());
        require(fog.frames().size() == (pc ? 3 : 0) && expected.equals(campaign.toDto()));
        phase = "fog-apply";
        Pf2eFog.apply(zone, actor, client.getServerPolicy(), client.getPlayer(), fog);
        // The fog helper checks the exact global and per-token areas geometrically.
        // Preserve every other field, including every other map and its fog.
        var changed = zone.toDto();
        map.setExposedArea(changed.getExposedArea()).clearExposedAreaMeta()
                .putAllExposedAreaMeta(changed.getExposedAreaMetaMap());
        expected = projection.build();
        require(observations.isEmpty() && expected.equals(campaign.toDto()));
        if (pc) {
            phase = "encode-fog";
            encoder.fog(actor, fog);
            require(observations.isEmpty() && expected.equals(campaign.toDto()));
        }
        if (receiver != null && pc) {
            phase = "fog-receive";
            receiver.replay(zone, actor, fog.frames(), fog.exposureArea(0), fog.exposureArea(1));
            require(observations.isEmpty() && expected.equals(campaign.toDto()));
        }
        fogFrames += fog.frames().size();
        pendingMove = new MovementEvidence(decision.cost(), decision.steps(), decision.stopReason(),
                decision.dx(), decision.dy());
    }

    private void advance() {
        phase = "initiative-plan";
        next = Pf2eTurns.advance(zone.getInitiativeList().toDto());
        effects = Pf2eTurns.effects(campaign, zone, next.getCurrent());
        var projection = expected.toBuilder();
        for (var effect : effects) Pf2eTurns.project(projection, effect);
        Pf2eTurns.zone(projection, zone.getId().toString()).setInitiative(next);
        expected = projection.build();
        sent = recipients = 0;
        advanced = false;
        evidence = new NativeTokenDeltas.Evidence();
        phase = "onInitiativeChange";
        NativeTokenDeltas.run(client, effects, evidence, zone.getInitiativeList()::nextInitiative);
        require(advanced && recipients == 2 && sent == effects.size() && observations.size() == 1);
    }

    private void requireCallback() {
        require(EventQueue.isDispatchThread() && next != null && !advanced && client.deltaSender() == this
                && JSScriptEngine.inTrustedContext() && registered == JSScriptEngine.getCurrentContext());
    }

    @Override public void message(TextMessage message) {
        if (!client.attempts().isEmpty()) throw new IllegalStateException("Previous offline rejection");
        phase = "initiative-chat";
        if (message.getChannel() == TextMessage.Channel.SAY) {
            phase = "unexpected-broadcast";
            if (message.getMessage() != null && message.getMessage().startsWith("Error in chat_display "))
                phase = "chat-display-error";
            throw new IllegalStateException("Unexpected offline broadcast");
        }
        requireCallback();
        phase = "chat-recipient";
        require(Pf2eTurns.matchesRecipient(recipients, client.getPlayer().getName(), message));
        phase = "chat-body";
        require(sent == 0 && Pf2eTurns.matchesChat(next.getCurrent(), recipients, client.getPlayer().getName(), message));
        phase = "chat-presentation";
        // The local GM filters out NOTGM before presentation. Validate both native
        // outbound channels separately and retain no chat bodies in the report.
        require(observations.size() == recipients);
        if (recipients == 1) {
            var local = observations.getFirst();
            require(local.kind().equals("chat") && !local.blocksReadiness()
                    && Integer.valueOf(TextMessage.Channel.GM).equals(local.details().get("channel"))
                    && message.getMessage().equals(local.details().get("message"))
                    && message.getSource().equals(local.details().get("source"))
                    && "".equals(local.details().get("target")));
        }
        phase = "encode-chat";
        encoder.chat(message);
        recipients++;
        chats++;
    }

    @Override public void updateTokenProperty(GUID map, GUID id, Token.Update update,
                                               List<TokenPropertyValueDto> values) {
        phase = "initiative-token-delta";
        requireCallback();
        require(recipients == 2 && observations.size() == 1 && sent < effects.size()
                && Pf2eTurns.matches(effects.get(sent), map, id, update, values));
        phase = "encode-delta";
        stateFrames.add(encoder.delta(map, id, update, values));
        sent++;
        tokenDeltas++;
    }

    @Override public void updateInitiative(InitiativeList list, Boolean permission) {
        require(EventQueue.isDispatchThread() && next != null && !advanced && client.deltaSender() == this
                && recipients == 2 && observations.size() == 1 && sent == effects.size());
        phase = "initiative-commit";
        NativeTokenDeltas.requireCompleted();
        require(permission == null && zone.getInitiativeList() == list && next.equals(list.toDto())
                && expected.equals(campaign.toDto()));
        phase = "encode-initiative";
        stateFrames.add(encoder.initiative(list, next));
        advanced = true;
    }

    JsonObject progress() {
        var result = new JsonObject();
        result.addProperty("phase", phase);
        result.addProperty("campaignDtoRoundTrip", campaignDtoRoundTrip);
        result.addProperty("receiverFrames", receiver == null ? 0 : receiver.count());
        result.addProperty("receiverGlobalMatches", receiver == null ? 0 : receiver.globalMatches());
        result.addProperty("receiverHistoryMatches", receiver == null ? 0 : receiver.historyMatches());
        result.addProperty("receiverGlobalProjectionMatches", receiver == null ? 0 : receiver.globalProjectionMatches());
        result.addProperty("receiverGlobalBaselineOnlyMatches", receiver == null ? 0 : receiver.globalBaselineOnlyMatches());
        result.addProperty("receiverGlobalDecodeOnlyMatches", receiver == null ? 0 : receiver.globalDecodeOnlyMatches());
        result.addProperty("receiverHistoryWireMatches", receiver == null ? 0 : receiver.historyWireMatches());
        result.addProperty("moves", moves);
        result.addProperty("advances", advances);
        result.addProperty("round", round);
        result.addProperty("tokenDeltas", tokenDeltas);
        result.addProperty("chats", chats);
        result.addProperty("fogFrames", fogFrames);
        result.addProperty("encodedGameplayFrames", encoder == null ? 0 : encoder.count());
        result.addProperty("verifiedStateFrames", gameplayReceiver == null ? 0 : gameplayReceiver.verifiedStateFrames());
        var costs = new JsonArray();
        var steps = new JsonArray();
        var stops = new JsonArray();
        var dx = new JsonArray();
        var dy = new JsonArray();
        for (var move : verifiedMoves) {
            costs.add(move.cost());
            steps.add(move.steps());
            stops.add(move.stop());
            dx.add(move.dx());
            dy.add(move.dy());
        }
        result.add("moveCosts", costs);
        result.add("moveSteps", steps);
        result.add("moveStopReasons", stops);
        result.add("moveDx", dx);
        result.add("moveDy", dy);
        var budget = masks;
        if (budget != null) {
            result.addProperty("maskInput", budget.maxInput());
            result.addProperty("maskOutput", budget.maxOutput());
            result.addProperty("maskComparisons", budget.comparisons());
            result.addProperty("maskOverlaps", budget.overlaps());
        }
        var current = evidence;
        if (current != null) {
            var status = current.progress();
            result.addProperty("lastExpected", status.expected());
            result.addProperty("lastStarted", status.started());
            result.addProperty("lastApplied", status.localApplied());
            result.addProperty("lastCompleted", status.completed());
            result.addProperty("lastFailed", status.failed());
        }
        return result;
    }
}
