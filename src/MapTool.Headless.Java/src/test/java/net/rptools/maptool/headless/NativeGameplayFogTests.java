// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.awt.Rectangle;
import java.awt.geom.Area;
import java.util.Set;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.model.ExposedAreaMetaData;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.ServerPolicy;
import net.rptools.maptool.server.proto.ZoneDto;

import static net.rptools.maptool.headless.NativeGameplayFixture.require;

/** Socket-free native model effects for explicit synthetic fog areas. */
final class NativeGameplayFogTests {
    public static void main(String[] args) {
        int exit = 1;
        try {
            require(args.length == 0, "no fixture parameters allowed");
            try (var fixture = NativeGameplayFixture.start()) {
                EventQueue.invokeAndWait(() -> verifyFogEffects(fixture));
            }
            System.out.println("PASS offline native gameplay fog model effects");
            exit = 0;
        } catch (Throwable failure) {
            failure.printStackTrace();
        } finally {
            System.exit(exit);
        }
    }

    private static void verifyFogEffects(NativeGameplayFixture fixture) {
        var zone = fixture.zone();
        var decoy = fixture.decoy();
        zone.setHasFog(true);
        zone.setVisionType(Zone.VisionType.DAY);
        decoy.setHasFog(true);
        decoy.getExposedArea().add(area(-100, -100));

        var own = token(zone, "owned", NativeGameplayFixture.PLAYER, true);
        var foreign = token(zone, "foreign", "synthetic-other", true);
        var unowned = token(zone, "unowned", null, true);
        var blind = token(zone, "blind", NativeGameplayFixture.PLAYER, false);
        var unselected = token(zone, "unselected", NativeGameplayFixture.PLAYER, true);
        var everyone = token(zone, "everyone", null, true);
        everyone.setOwnedByAll(true);
        require(own.isOwner(NativeGameplayFixture.PLAYER) && own.hasOwners()
                        && foreign.hasOwners() && !foreign.isOwner(NativeGameplayFixture.PLAYER)
                        && !unowned.hasOwners() && !unowned.isOwner(NativeGameplayFixture.PLAYER)
                        && everyone.hasOwners() && everyone.isOwner(NativeGameplayFixture.PLAYER),
                "native explicit, absent and all-player ownership distinctions");
        var selected = Set.of(own.getId(), foreign.getId(), unowned.getId(), blind.getId(), everyone.getId(), new GUID());

        var global = area(-60, 5);
        var ownPrior = area(-40, 5);
        var unselectedPrior = area(-20, 5);
        zone.getExposedArea().add(global);
        zone.setExposedAreaMetaData(own.getExposedAreaGUID(), new ExposedAreaMetaData(ownPrior));
        zone.setExposedAreaMetaData(unselected.getExposedAreaGUID(), new ExposedAreaMetaData(unselectedPrior));
        var unrelatedBefore = withoutFogAreas(zone.toDto());
        var decoyBefore = decoy.toDto();

        var client = MapTool.getClient();
        var originalPolicy = client.getServerPolicy();
        var policy = new ServerPolicy();
        policy.setUseStrictTokenManagement(true);
        policy.setUseIndividualFOW(true);
        policy.setAutoRevealOnMovement(false);
        policy.setGmRevealsVisionForUnownedTokens(false);
        try {
            applyPolicy(policy);
            client.getPlayer().setRole(Player.Role.PLAYER);
            // This is an explicit native model operation. The renderer-based movement
            // selector and visibility calculation have deliberately not been invoked.
            var playerReveal = area(10, 5);
            zone.exposeArea(playerReveal, selected);
            equalArea(zone.getExposedArea(), global, "individual player exposure preserves global area");
            equalHistory(zone, own, union(ownPrior, playerReveal));
            equalHistory(zone, everyone, playerReveal);
            absentHistory(zone, foreign, unowned, blind);
            equalHistory(zone, unselected, unselectedPrior);

            client.getPlayer().setRole(Player.Role.GM);
            require(!client.getServerPolicy().isAutoRevealOnMovement()
                            && !client.getServerPolicy().getGmRevealsVisionForUnownedTokens(),
                    "automatic movement exposure flags remain disabled");
            var gmReveal = area(30, 5);
            zone.exposeArea(gmReveal, selected);
            equalArea(zone.getExposedArea(), global, "individual GM exposure preserves global area");
            equalHistory(zone, own, union(ownPrior, playerReveal, gmReveal));
            equalHistory(zone, everyone, union(playerReveal, gmReveal));
            // Strict token management does not constrain an explicit GM model call.
            // PointerTool applies its separate ownership and reveal policy before this call.
            equalHistory(zone, foreign, gmReveal);
            equalHistory(zone, unowned, gmReveal);
            absentHistory(zone, blind);
            equalHistory(zone, unselected, unselectedPrior);

            policy.setAutoRevealOnMovement(true);
            policy.setGmRevealsVisionForUnownedTokens(true);
            policy.setUseIndividualFOW(false);
            applyPolicy(policy);
            var sharedReveal = area(50, 5);
            zone.exposeArea(sharedReveal, selected);
            var sharedGlobal = union(global, sharedReveal);
            equalArea(zone.getExposedArea(), sharedGlobal, "shared exposure expands global area");
            equalHistory(zone, own, union(ownPrior, playerReveal, gmReveal));
            equalHistory(zone, foreign, gmReveal);
            equalHistory(zone, unowned, gmReveal);

            policy.setUseIndividualFOW(true);
            applyPolicy(policy);
            zone.setVisionType(Zone.VisionType.OFF);
            var noVisionReveal = area(70, 5);
            zone.exposeArea(noVisionReveal, Set.of(own.getId()));
            // Native VisionType.OFF updates global fog even when individual fog is enabled.
            var finalGlobal = union(sharedGlobal, noVisionReveal);
            equalArea(zone.getExposedArea(), finalGlobal, "vision-off individual exposure also expands global fog");
            equalHistory(zone, own, union(ownPrior, playerReveal, gmReveal, noVisionReveal));

            zone.setVisionType(Zone.VisionType.DAY);
            var replacement = area(90, 5);
            zone.setFogArea(replacement, Set.of(own.getId(), blind.getId()));
            equalHistory(zone, own, replacement);
            absentHistory(zone, blind);
            equalHistory(zone, foreign, gmReveal);
            equalHistory(zone, unowned, gmReveal);
            equalHistory(zone, everyone, union(playerReveal, gmReveal));
            equalHistory(zone, unselected, unselectedPrior);
            equalArea(zone.getExposedArea(), finalGlobal, "token history replacement leaves global fog untouched");

            var beforeNoOps = zone.toDto();
            zone.exposeArea(null, selected);
            zone.exposeArea(new Area(), selected);
            require(zone.toDto().equals(beforeNoOps), "empty exposure areas preserve the entire native zone");
            require(withoutFogAreas(zone.toDto()).equals(unrelatedBefore) && decoy.toDto().equals(decoyBefore),
                    "all unrelated map state, token DTOs, and decoy zone preserved");

            // Verify actual persisted native fog representation, not derived geometry.
            var restored = Zone.fromDto(zone.toDto());
            require(restored.hasFog(), "native zone round trip retains enabled fog");
            equalArea(restored.getExposedArea(), finalGlobal, "round-trip global exposed area");
            equalHistory(restored, own, replacement);
            equalHistory(restored, foreign, gmReveal);
            equalHistory(restored, unowned, gmReveal);
            equalHistory(restored, everyone, union(playerReveal, gmReveal));
            equalHistory(restored, unselected, unselectedPrior);
            absentHistory(restored, blind);
        } finally {
            client.getPlayer().setRole(Player.Role.GM);
            client.setServerPolicy(originalPolicy);
        }
    }

    private static void applyPolicy(ServerPolicy policy) {
        var nativePolicy = ServerPolicy.fromDto(policy.toDto());
        MapTool.getClient().setServerPolicy(nativePolicy);
        require(MapTool.getServerPolicy().toDto().equals(policy.toDto()), "native policy copy and wire round trip");
    }

    private static Token token(Zone zone, String name, String owner, boolean sight) {
        var token = new Token();
        token.setName(name);
        token.setOwnedByAll(false);
        if (owner != null) token.addOwner(owner);
        token.setHasSight(sight);
        token.setExposedAreaGUID(new GUID());
        zone.putToken(token);
        return token;
    }

    private static ZoneDto withoutFogAreas(ZoneDto zone) {
        return zone.toBuilder().clearExposedArea().clearExposedAreaMeta().build();
    }

    private static void equalHistory(Zone zone, Token token, Area expected) {
        var entry = zone.getExposedAreaMetaData().get(token.getExposedAreaGUID());
        require(entry != null, "expected native fog history for " + token.getName());
        equalArea(entry.getExposedAreaHistory(), expected, "native fog history for " + token.getName());
    }

    private static void absentHistory(Zone zone, Token... tokens) {
        for (var token : tokens) require(!zone.getExposedAreaMetaData().containsKey(token.getExposedAreaGUID()),
                "unexpected native fog history for " + token.getName());
    }

    private static void equalArea(Area actual, Area expected, String detail) {
        var difference = new Area(actual);
        difference.exclusiveOr(expected);
        require(difference.isEmpty(), detail);
    }

    private static Area union(Area... areas) {
        var union = new Area();
        for (var area : areas) union.add(area);
        return union;
    }

    private static Area area(int x, int y) {
        return new Area(new Rectangle(x, y, 10, 10));
    }
}
