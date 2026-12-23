// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.model.CellPoint;
import net.rptools.maptool.model.ExposedAreaMetaData;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.InitiativeList;
import net.rptools.maptool.model.Light;
import net.rptools.maptool.model.LightSource;
import net.rptools.maptool.model.Path;
import net.rptools.maptool.model.ShapeType;
import net.rptools.maptool.model.SightType;
import net.rptools.maptool.model.Sights;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.ServerPolicy;
import net.rptools.maptool.server.Mapper;
import net.rptools.maptool.server.proto.InitiativeListDto;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.TokenInitiativeDto;

/** Independent synthetic checks for the offline multiplayer GM exposure contract. */
public final class Pf2eFogTests {
    private static final String SIGHT = "Fixture sight";

    private Pf2eFogTests() {}

    public static void main(String[] args) {
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(45_000); } catch (InterruptedException stopped) { return; }
            Runtime.getRuntime().halt(2);
        });
        int exit = 1;
        try {
            IsolatedNetworkGuard.requireMode("offline");
            check(args.length == 0 && IsolatedPreferencesFactory.isActive()
                    && GraphicsEnvironment.isHeadless() && Boolean.getBoolean("maptool.stageOne"),
                    "Fixed isolated headless environment required");
            System.setProperty("isolated.fixture.profile", "pf2e-pursuit");
            var client = new NativeFixtureClient.Pursuit(new Pf2eEffects());
            MapTool.initializeStageOne(client);
            EventQueue.invokeAndWait(() -> run(client));
            check(client.attempts().isEmpty(), "Fog projection and application issued a command");
            rejectPeerDispatch(client);
            System.out.println("PASS offline native pursuit fog exposure");
            exit = 0;
        } catch (Throwable failure) {
            failure.printStackTrace();
        } finally {
            System.exit(exit);
        }
    }

    private static void rejectPeerDispatch(NativeFixtureClient.Pursuit client) throws Exception {
        var sends = new AtomicInteger();
        EventQueue.invokeAndWait(() -> {
            check(NativeExecution.activeCallbackInitialization() == null, "No initialization callback active");
            for (boolean deferred : new boolean[]{false, true}) {
                rejected(() -> NativeDispatch.dispatch("execFunction", "syntheticProbe",
                        List.of(), deferred, List.of(client.getPlayer().getName()),
                        sends::incrementAndGet));
            }
            check(sends.get() == 0, "Immediate peer sender was never invoked");
        });
        // Drain work queued by either request before inspecting the sender and rejection records.
        EventQueue.invokeAndWait(() -> {
            check(sends.get() == 0, "Deferred peer sender was never invoked");
            check(client.attempts().equals(List.of(
                            new NativeFixtureClient.Attempt("dispatch", List.of()),
                            new NativeFixtureClient.Attempt("dispatch", List.of()))),
                    "Both peer requests recorded exactly one rejection");
            check(NativeExecution.activeCallbackInitialization() == null, "No initialization callback state retained");
        });
    }

    private static void run(NativeFixtureClient client) {
        maskBounds();
        var campaign = client.getCampaign();
        var types = new Sights();
        types.add(new SightType(SIGHT, 10, 1, ShapeType.SQUARE, 0, 0, 0, false, null));
        campaign.setSightTypes(types);
        var player = client.getPlayer();
        player.setRole(Player.Role.GM);
        var policy = new ServerPolicy();
        policy.setUseStrictTokenManagement(true);
        policy.setAutoRevealOnMovement(true);
        policy.setGmRevealsVisionForUnownedTokens(false);
        policy.setUseIndividualFOW(false);
        client.setServerPolicy(policy);

        var zone = new Zone();
        zone.setName("Synthetic pursuit fog");
        zone.setGrid(new SquareGrid());
        zone.getGrid().setSize(50);
        zone.setUnitsPerCell(5);
        zone.setHasFog(true);
        zone.setVisionType(Zone.VisionType.DAY);
        zone.setBackgroundPaint(new DrawableColorPaint(0));
        campaign.putZone(zone);

        var blind = movedToken(zone, "Blind foreign-owned", "other", false, 0);
        var unowned = movedToken(zone, "Unowned", null, true, 5);
        var sight = movedToken(zone, "GM-owned sight", player.getName(), true, 10);
        var shared = movedToken(zone, "Shared exposure identity", null, true, 15);
        shared.setExposedAreaGUID(sight.getExposedAreaGUID());
        var originalUnrelated = new Area(new Rectangle(-1000, -1000, 50, 50));
        zone.getExposedArea().add(originalUnrelated);

        var noExposure = Pf2eFog.project(zone, unowned, policy, player);
        check(!noExposure.eligibility().expose() && noExposure.frames().isEmpty(), "Unowned-token policy gate");
        var baseline = zone.toDto();
        Pf2eFog.apply(zone, unowned, policy, player, noExposure);
        check(zone.toDto().equals(baseline), "No-exposure move retains fog state");
        rejected(() -> Pf2eFog.apply(zone, unowned, policy, player, noExposure));

        policy.setGmRevealsVisionForUnownedTokens(true);
        check(Pf2eFog.eligibility(zone, unowned, policy, player).expose(), "GM unowned reveal policy");
        policy.setGmRevealsVisionForUnownedTokens(false);
        policy.setAutoRevealOnMovement(false);
        check(!Pf2eFog.eligibility(zone, sight, policy, player).expose(), "Auto-reveal disabled");
        policy.setAutoRevealOnMovement(true);
        client.setServerPolicy(policy);

        var blindPlan = Pf2eFog.project(zone, blind, policy, player);
        check(blindPlan.eligibility().expose() && blindPlan.frames().size() == 2
                        && blindPlan.frames().getFirst().hasExposeFowMsg()
                        && blindPlan.frames().getLast().hasUpdateExposedAreaMetaMsg(),
                "Eligible blind path still emits area then history");
        check(zone.toDto().equals(baseline), "Planning does not create blind history");
        Pf2eFog.apply(zone, blind, policy, player, blindPlan);
        check(zone.getExposedAreaMetaData().containsKey(blind.getExposedAreaGUID())
                        && zone.getExposedAreaMetaData().get(blind.getExposedAreaGUID()).getExposedAreaHistory().isEmpty()
                        && equal(zone.getExposedArea(), originalUnrelated), "Native empty-path history creation");

        var historyBefore = new Area(new Rectangle(901, 902, 11, 12));
        zone.setExposedAreaMetaData(sight.getExposedAreaGUID(), new ExposedAreaMetaData(historyBefore));
        zone.setWaypointExposureToggle(false);
        var histories = zone.getExposedAreaMetaData();
        var primary = histories.get(sight.getExposedAreaGUID());
        histories.put(sight.getId(), primary);
        check(Pf2eFog.tokenHistoryAlias(zone, sight), "Packed history shares token and exposure entries");
        histories.put(unowned.getId(), primary);
        rejected(() -> Pf2eFog.project(zone, sight, policy, player));
        histories.remove(unowned.getId());
        var aliasPlan = Pf2eFog.project(zone, sight, policy, player);
        histories.put(sight.getId(), new ExposedAreaMetaData(historyBefore));
        check(!Pf2eFog.tokenHistoryAlias(zone, sight), "Equal independent entries are not aliases");
        rejected(() -> Pf2eFog.apply(zone, sight, policy, player, aliasPlan));
        histories.put(sight.getId(), primary);
        var fullPath = Pf2eFog.project(zone, sight, policy, player);
        for (int i = 0; i < 3; i++)
            Pf2eFogReceiver.checkTarget(fullPath.frames().get(i), i, zone.getId(), sight.getId(), sight.getExposedAreaGUID());
        var areaFrame = fullPath.frames().getFirst();
        var historyFrame = fullPath.frames().get(1);
        rejected(() -> Pf2eFogReceiver.checkTarget(areaFrame, 1, zone.getId(), sight.getId(), sight.getExposedAreaGUID()));
        rejected(() -> Pf2eFogReceiver.checkTarget(historyFrame, 1, zone.getId(), sight.getExposedAreaGUID(), sight.getId()));
        rejected(() -> Pf2eFogReceiver.checkTarget(areaFrame, 0, new GUID(), sight.getId(), sight.getExposedAreaGUID()));
        var extra = areaFrame.toBuilder().setExposeFowMsg(areaFrame.getExposeFowMsg().toBuilder()
                .addTokenGuid(blind.getId().toString())).build();
        rejected(() -> Pf2eFogReceiver.checkTarget(extra, 2, zone.getId(), sight.getId(), sight.getExposedAreaGUID()));
        check(fullPath.frames().stream().map(Message::getMessageTypeCase).toList().equals(List.of(
                Message.MessageTypeCase.EXPOSE_FOW_MSG, Message.MessageTypeCase.UPDATE_EXPOSED_AREA_META_MSG,
                Message.MessageTypeCase.EXPOSE_FOW_MSG)), "Path, history and final exposure order");
        var pathArea = new Area(net.rptools.maptool.server.Mapper.map(fullPath.frames().getFirst().getExposeFowMsg().getArea()));
        check(pathArea.contains(25, 10 * 50 + 25) && pathArea.contains(125, 10 * 50 + 25),
                "Native day visibility includes first and last cell centers");
        var expected = new Area(zone.getExposedArea());
        expected.add(pathArea);
        var stale = Pf2eFog.project(zone, sight, policy, player);
        zone.getExposedArea().add(new Area(new Rectangle(-1200, -1200, 10, 10)));
        rejected(() -> Pf2eFog.apply(zone, sight, policy, player, stale));
        zone.getExposedArea().subtract(new Area(new Rectangle(-1200, -1200, 10, 10)));
        Pf2eFog.apply(zone, sight, policy, player, fullPath);
        check(zone.getExposedArea().contains(25, 525) && zone.getExposedArea().contains(125, 525),
                "Path actually expands shared native fog");
        var history = zone.getExposedAreaMetaData().get(shared.getExposedAreaGUID()).getExposedAreaHistory();
        check(history.contains(905, 905) && history.contains(125, 525), "Preserved and extended shared history");
        check(histories.get(sight.getId()) == primary && primary.getExposedAreaHistory() == history,
                "Native history addition preserves the packed alias without a second frame");
        check(equal(zone.getExposedArea(), expected), "Projected wire path geometry matches synthetic model");

        zone.setWaypointExposureToggle(true);
        var waypoints = Pf2eFog.project(zone, sight, policy, player);
        check(waypoints.frames().size() == 2 && waypoints.frames().stream().allMatch(Message::hasExposeFowMsg),
                "Single-leg endpoint waypoints emit exposure without history frame");
        Pf2eFog.apply(zone, sight, policy, player, waypoints);
        var blindWaypoints = Pf2eFog.project(zone, blind, policy, player);
        check(blindWaypoints.frames().isEmpty(), "Blind waypoint exposure sends no frames");
        Pf2eFog.apply(zone, blind, policy, player, blindWaypoints);

        zone.setWaypointExposureToggle(false);
        zone.setVisionType(Zone.VisionType.NIGHT);
        zone.setLightingStyle(Zone.LightingStyle.ENVIRONMENTAL);
        var darkBefore = zone.toDto();
        rejected(() -> Pf2eFog.project(zone, sight, policy, player));
        check(zone.toDto().equals(darkBefore), "Indeterminate dark sight does not change the model");
        var personal = LightSource.createPersonal(false, false, List.of(
                new Light(ShapeType.SQUARE, 0, 5, 0, 0, null, 80, false, false)));
        types.add(new SightType("Fixture lit sight", 10, 1, ShapeType.SQUARE, 0, 0, 0, false, personal));
        campaign.setSightTypes(types);
        sight.setSightType("Fixture lit sight");
        var night = Pf2eFog.project(zone, sight, policy, player);
        var nightArea = net.rptools.maptool.server.Mapper.map(night.frames().getFirst().getExposeFowMsg().getArea());
        check(nightArea.contains(25, 525) && dayOnly(pathArea, nightArea),
                "Native night exposure uses light as well as sight");
        Pf2eFog.apply(zone, sight, policy, player, night);

        replayDetached(client, campaign, zone, sight, night.frames());

        zone.setHasFog(false);
        check(!Pf2eFog.project(zone, sight, policy, player).eligibility().expose(), "Fog disabled gate");
    }

    private static void replayDetached(NativeFixtureClient client, Campaign campaign, Zone zone, Token actor,
                                       List<Message> template) {
        actor.setType(Token.Type.PC);
        movedToken(zone, "Fifth participant", null, false, 20);
        var initiative = InitiativeListDto.newBuilder().setZoneId(zone.getId().toString()).setRound(2).setCurrent(1);
        var tokens = new ArrayList<>(zone.getAllTokens());
        tokens.remove(actor);
        tokens.add(1, actor);
        for (var token : tokens)
            initiative.addTokens(TokenInitiativeDto.newBuilder().setTokenId(token.getId().toString()));
        var list = InitiativeList.fromDto(initiative.build());
        list.setZone(zone);
        zone.setInitiativeList(list);

        // The real pursuit keeps its original packed model and installs a DTO copy
        // as the sender. A disjoint fractional rectangle ensures a baseline wire
        // conversion independently of the exposure operands used below.
        zone.getExposedArea().add(new Area(new Rectangle2D.Double(-1800.00001, -1800, 30, 40)));
        var senderCampaign = Campaign.fromDto(campaign.toDto());
        var sender = senderCampaign.getZone(zone.getId());
        var senderActor = sender.getToken(actor.getId());
        var histories = zone.getExposedAreaMetaData();
        var oldHistory = histories.get(actor.getExposedAreaGUID());
        check(histories.get(actor.getId()) == oldHistory, "Packed history starts with the saved alias");
        var baselineHistory = new Area(oldHistory.getExposedAreaHistory());
        var expectedGlobal = new Area(zone.getExposedArea());
        client.setCampaign(senderCampaign);
        try {
            check(!Pf2eFog.equalAreas(zone.getExposedArea(), sender.getExposedArea()), "DTO rounds fractional baseline");
            var receiver = new Pf2eFogReceiver(campaign, sender);
            var previous = oldHistory;
            for (int pass = 0; pass < 2; pass++) {
                var path = new Area(new Rectangle2D.Double(2000.00001 + pass * 200, 2000, 30, 40));
                var end = new Area(new Rectangle(2050 + pass * 200, 2000, 20, 30));
                var history = sender.getExposedAreaMetaData().get(actor.getExposedAreaGUID()).getExposedAreaHistory();
                history.add(path);
                sender.exposeArea(path, java.util.Set.of(actor.getId()));
                sender.exposeArea(end, java.util.Set.of(actor.getId()));
                var senderBefore = senderCampaign.toDto();
                var frames = List.of(
                        template.get(0).toBuilder().setExposeFowMsg(template.get(0).getExposeFowMsg().toBuilder()
                                .setArea(Mapper.map(path))).build(),
                        template.get(1).toBuilder().setUpdateExposedAreaMetaMsg(template.get(1).getUpdateExposedAreaMetaMsg().toBuilder()
                                .setArea(Mapper.map(history))).build(),
                        template.get(2).toBuilder().setExposeFowMsg(template.get(2).getExposeFowMsg().toBuilder()
                                .setArea(Mapper.map(end))).build());
                var recipientBefore = campaign.toDto();
                rejected(() -> receiver.replay(sender, senderActor, frames, end, path));
                var incorrectHistory = new ArrayList<>(frames);
                incorrectHistory.set(1, frames.get(1).toBuilder().setUpdateExposedAreaMetaMsg(
                        frames.get(1).getUpdateExposedAreaMetaMsg().toBuilder().setArea(Mapper.map(end))).build());
                rejected(() -> receiver.replay(sender, senderActor, incorrectHistory, path, end));
                check(campaign.toDto().equals(recipientBefore) && receiver.count() == pass * 3,
                        "Incorrect exposure operands or full history fail before replay");
                receiver.replay(sender, senderActor, frames, path, end);
                expectedGlobal.add(Mapper.map(Mapper.map(path)));
                expectedGlobal.add(Mapper.map(Mapper.map(end)));
                var updated = histories.get(actor.getExposedAreaGUID());
                check(receiver.count() == (pass + 1) * 3 && Pf2eFog.equalAreas(zone.getExposedArea(), expectedGlobal)
                        && updated != previous && Pf2eFog.equalAreas(updated.getExposedAreaHistory(), Mapper.map(Mapper.map(history)))
                        && histories.get(actor.getId()) == oldHistory && Pf2eFog.equalAreas(oldHistory.getExposedAreaHistory(), baselineHistory)
                        && senderCampaign.toDto().equals(senderBefore), "Detached receiver preserves token-key history and acting campaign");
                previous = updated;
            }
            receiver.verify();
            check(receiver.globalMatches() == 0 && receiver.historyMatches() == 0
                    && receiver.globalBaselineOnlyMatches() == 0 && receiver.globalDecodeOnlyMatches() == 0
                    && receiver.globalProjectionMatches() == 2 && receiver.historyWireMatches() == 2,
                    "Baseline and wire conversions independently explain the exact geometry differences");
        } finally {
            client.setCampaign(campaign);
        }
    }

    private static void maskBounds() {
        var outer = new Area(new Rectangle(-20, -20, 40, 40));
        outer.subtract(new Area(new Rectangle(-10, -10, 20, 20)));
        var original = new Area(outer);
        check(Pf2eFog.equalAreas(original, outer), "Identical path copies");
        var altered = new Area(outer);
        altered.add(new Area(new java.awt.geom.Rectangle2D.Double(0, 0, 0.00000001, 0.00000001)));
        check(!Pf2eFog.equalAreas(original, altered), "A tiny island is still an observable change");
        var island = new Area(new Rectangle(-3, -3, 6, 6));
        var budget = new Pf2eMaskBudget();
        budget.checkLayer(List.of(outer, island), Zone.TopologyType.WALL_VBL);
        check(outer.equals(original) && !outer.contains(0, 0) && outer.contains(15, 15)
                && island.contains(0, 0) && budget.overlaps() == 0 && budget.comparisons() == 32
                && budget.maxInput() == 15 && budget.maxOutput() == 15,
                "Layer bounds preserve native hole and island contours");
        var touching = new Pf2eMaskBudget();
        touching.checkLayer(List.of(island, new Area(new Rectangle(3, 3, 2, 2))), Zone.TopologyType.MBL);
        check(touching.overlaps() == 4, "Inclusive touching edges including closure");

        var horizontal = new Area();
        var vertical = new Area();
        for (int i = 0; i < 100; i++) {
            horizontal.add(new Area(new Rectangle(0, 2 * i, 200, 1)));
            vertical.add(new Area(new Rectangle(2 * i, 0, 1, 200)));
        }
        var excessive = new Pf2eMaskBudget();
        rejected(() -> excessive.checkLayer(List.of(horizontal, vertical), Zone.TopologyType.WALL_VBL));
        check(excessive.overlaps() == NativeTopology.MAX_UNION_PAIRS + 1 && excessive.maxOutput() == 0,
                "Crossing stripe union rejected before native work");
        var path = new Path2D.Double();
        path.moveTo(0, 0);
        path.lineTo(1, 1);
        rejected(() -> Pf2eMaskBudget.scan(path.getPathIterator(null), new ArrayList<>(), 10));
        path.lineTo(Double.NaN, 2);
        path.closePath();
        rejected(() -> Pf2eMaskBudget.scan(path.getPathIterator(null), new ArrayList<>(), 10));
        path.reset();
        path.moveTo(0, 0);
        path.quadTo(3, 2, 1, 5);
        path.closePath();
        rejected(() -> Pf2eMaskBudget.scan(path.getPathIterator(null), new ArrayList<>(), 10));
        rejected(() -> Pf2eMaskBudget.scan(island.getPathIterator(null), new ArrayList<>(), 4));
    }

    private static Token movedToken(Zone zone, String name, String owner, boolean sight, int row) {
        var token = new Token();
        token.setName(name);
        token.setOwnedByAll(false);
        if (owner != null) token.addOwner(owner);
        token.setLayer(Zone.Layer.TOKEN);
        token.setSnapToGrid(true);
        token.setSnapToScale(true);
        token.setSightType(SIGHT);
        token.setHasSight(sight);
        token.setExposedAreaGUID(new GUID());
        token.setX(0);
        token.setY(row * 50);
        token.setX(100);
        token.setY(row * 50);
        var path = new Path<CellPoint>();
        path.appendWaypoint(new CellPoint(0, row));
        path.appendPartialPath(List.of(new CellPoint(1, row), new CellPoint(2, row)));
        token.setLastPath(path);
        zone.putToken(token);
        return token;
    }

    private static void rejected(Runnable action) {
        try { action.run(); } catch (IllegalStateException expected) { return; }
        throw new AssertionError("Expected rejected fog plan");
    }

    private static boolean equal(Area left, Area right) {
        var delta = new Area(left);
        delta.exclusiveOr(right);
        return delta.isEmpty();
    }

    private static boolean dayOnly(Area daylight, Area night) {
        var difference = new Area(daylight);
        difference.subtract(night);
        return !difference.isEmpty();
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }
}
