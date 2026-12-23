// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.walker.WalkerMetric;
import net.rptools.maptool.client.walker.astar.PathPreview;
import net.rptools.maptool.model.InitiativeList;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.ServerPolicy;
import net.rptools.maptool.server.proto.InitiativeListDto;
import net.rptools.maptool.server.proto.TokenInitiativeDto;

/** Synthetic decisions using native-preview cell sequences. */
final class Pf2eMovementTests {
    public static void main(String[] args) {
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(45_000); } catch (InterruptedException stopped) { return; }
            Runtime.getRuntime().halt(2);
        });
        int exit = 1;
        try {
            prefixes();
            IsolatedNetworkGuard.requireMode("offline");
            check(args.length == 0 && IsolatedPreferencesFactory.isActive()
                    && GraphicsEnvironment.isHeadless() && Boolean.getBoolean("maptool.stageOne"),
                    "Fixed isolated headless environment required");
            var client = new NativeFixtureClient();
            MapTool.initializeStageOne(client);
            EventQueue.invokeAndWait(() -> spendRemainder(client));
            check(client.attempts().isEmpty(), "Movement planning issued a command");
            System.out.println("PASS isolated pursuit movement prefixes");
            exit = 0;
        } catch (Throwable failure) {
            failure.printStackTrace();
        } finally {
            System.exit(exit);
        }
    }

    private static void prefixes() {
        var start = cell(0, 0);
        var route = route(start, cell(1, 1), cell(2, 1), cell(3, 2), cell(4, 3), cell(5, 3));
        check(Arrays.equals(route.costs(), new int[]{0, 5, 10, 20, 25, 30}),
                "diagonals alternate even across an axial step");
        var target = cell(6, 3);
        var budget = Pf2eMovement.affordablePrefix(route, 25, target, Set.of(target));
        check(budget.cost() == 25 && budget.cells().getLast().equals(cell(4, 3))
                && budget.stop().equals("budget"), "maximal budget prefix");
        var occupied = Pf2eMovement.affordablePrefix(route, 25, target, Set.of(cell(3, 2), target));
        check(occupied.cost() == 10 && occupied.cells().getLast().equals(cell(2, 1))
                && occupied.stop().equals("occupied"), "stop before occupied cell");
        check(Pf2eMovement.affordablePrefix(route, 25, target, Set.of(cell(1, 1))) == null,
                "blocked first step");
        var adjacent = Pf2eMovement.affordablePrefix(route, 40, target, Set.of(target));
        check(adjacent.cost() == 30 && adjacent.stop().equals("adjacent"), "stop on adjacency");
        var adjacentEarlier = Pf2eMovement.affordablePrefix(route, 40, cell(2, 2), Set.of(cell(2, 2)));
        check(adjacentEarlier.cost() == 5 && adjacentEarlier.stop().equals("adjacent"),
                "stop on first adjacency even if the route continues");
        check(Pf2eMovement.prefer(budget, 35, occupied, 30), "clear longer prefix preferred");
        check(!Pf2eMovement.prefer(occupied, 30, budget, 35), "shorter blocked prefix rejected");
        check(Pf2eMovement.prefer(adjacentEarlier, 15, budget, 35), "adjacency precedes budget");
        check(!Pf2eMovement.prefer(budget, 35, budget, 35), "stable ties");
    }

    private static void spendRemainder(NativeFixtureClient client) {
        client.getPlayer().setRole(Player.Role.GM);
        var policy = new ServerPolicy();
        policy.setMovementMetric(WalkerMetric.ONE_TWO_ONE);
        policy.setUsingAstarPathfinding(true);
        policy.setVblBlocksMove(false);
        client.setServerPolicy(policy);
        var zone = new Zone();
        zone.setName("Synthetic remainder");
        zone.setGrid(new SquareGrid());
        zone.getGrid().setSize(50);
        zone.getGrid().setOffset(0, 0);
        zone.setUnitsPerCell(5);
        zone.setAStarRounding(Zone.AStarRoundingOptions.NONE);
        zone.setBackgroundPaint(new DrawableColorPaint(0));
        client.getCampaign().putZone(zone);
        var actor = token(zone, 0, 0);
        var target = token(zone, 5, 5);
        var participants = List.of(token(zone, -10, -10), target, actor,
                token(zone, -10, -11), token(zone, -11, -10));
        var initiative = InitiativeListDto.newBuilder().setZoneId(zone.getId().toString()).setRound(2).setCurrent(2);
        for (var participant : participants)
            initiative.addTokens(TokenInitiativeDto.newBuilder().setTokenId(participant.getId().toString()));
        var list = InitiativeList.fromDto(initiative.build());
        list.setZone(zone);
        zone.setInitiativeList(list);

        var nativeRoute = NativePathSnapshot.capture(client, zone, actor, 4, 4).compute(5_000);
        check(nativeRoute.status() == PathPreview.Status.SUCCESS && nativeRoute.distance().orElseThrow() == 30
                        && nativeRoute.cells().equals(List.of(cell(0, 0), cell(1, 1), cell(2, 2), cell(3, 3), cell(4, 4))),
                "Nearest adjacent destination has an unaffordable second-pair diagonal");
        var prefix = Pf2eMovement.affordablePrefix(new Pf2eMovement.Route(nativeRoute.cells(),
                Pf2eMovement.prefixCosts(nativeRoute.cells()), null), 25, cell(5, 5), Set.of(cell(5, 5)));
        check(prefix.cost() == 20 && prefix.cells().getLast().equals(cell(3, 3)), "Unspent five-unit remainder");
        var baseline = client.getCampaign().toDto();
        var decision = Pf2eMovement.plan(client, zone, actor, 2);
        check(decision.cost() == 25 && decision.steps() == 4 && decision.dx() == 4 && decision.dy() == 3
                        && decision.stopReason().equals("budget") && decision.moved().getX() == 200
                        && decision.moved().getY() == 150 && baseline.equals(client.getCampaign().toDto()),
                "Native axial alternative consumes remaining movement without changing campaign state");
    }

    private static Token token(Zone zone, int x, int y) {
        var token = new Token();
        token.setName("Synthetic participant " + x + ", " + y);
        token.setLayer(Zone.Layer.TOKEN);
        token.setSnapToGrid(true);
        token.setSnapToScale(true);
        token.setX(x * 50);
        token.setY(y * 50);
        token.setFootprint(zone.getGrid(), zone.getGrid().getFootprints().stream()
                .filter(size -> size.getName().equals("Medium")).findFirst().orElseThrow());
        zone.putToken(token);
        return token;
    }

    private static PathPreview.Cell cell(int x, int y) {
        return new PathPreview.Cell(x, y);
    }

    private static Pf2eMovement.Route route(PathPreview.Cell... cells) {
        var path = List.of(cells);
        return new Pf2eMovement.Route(path, Pf2eMovement.prefixCosts(path), null);
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
