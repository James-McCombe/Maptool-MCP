// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.StringValue;
import java.awt.EventQueue;
import java.awt.geom.Area;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;
import net.rptools.lib.GeometryUtil;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.ui.zone.PlayerView;
import net.rptools.maptool.client.ui.zone.ZoneView;
import net.rptools.maptool.events.MapToolEventBus;
import net.rptools.maptool.model.AbstractPoint;
import net.rptools.maptool.model.CellPoint;
import net.rptools.maptool.model.ExposedAreaMetaData;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.ZonePoint;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.Mapper;
import net.rptools.maptool.server.ServerPolicy;
import net.rptools.maptool.server.proto.ExposeFowMsg;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.ServerPolicyDto;
import net.rptools.maptool.server.proto.UpdateExposedAreaMetaMsg;
import net.rptools.maptool.server.proto.ZoneDto;

/** Socket-free projection of the pinned multiplayer GM drag-finish exposure sequence. */
final class Pf2eFog {
    private static final int MAX_ROUTE_CELLS = 256;
    private static final int MAX_MAP_TOKENS = 128;
    private static final int MAX_WALLS = 4_096;
    private static final int MAX_VISION_EXTENT = 1_000_000;

    private Pf2eFog() {}

    record Eligibility(boolean expose, String reason) {}

    private record Exposure(Area area, boolean historyBeforeSend) {
        Exposure { area = new Area(area); }
    }

    static final class Plan {
        private final ZoneDto before;
        private final ServerPolicyDto policy;
        private final String player;
        private final GUID tokenId;
        private final GUID exposureId;
        private final boolean tokenHistoryAlias;
        private final Eligibility eligibility;
        private final List<Exposure> exposures;
        private final List<Message> frames;
        private final Area expectedGlobal;
        private final Map<GUID, Area> expectedHistories;
        private boolean used;

        private Plan(Zone zone, Token token, ServerPolicy policy, Player player,
                     Eligibility eligibility, List<Exposure> exposures) {
            before = zone.toDto();
            this.policy = policy.toDto();
            this.player = player.getName();
            tokenId = token.getId();
            exposureId = token.getExposedAreaGUID();
            this.eligibility = eligibility;
            this.exposures = List.copyOf(exposures);
            expectedGlobal = new Area(zone.getExposedArea());
            expectedHistories = histories(zone);
            tokenHistoryAlias = eligibility.expose() && tokenHistoryAlias(zone, token);
            if (tokenHistoryAlias) expectedHistories.put(tokenId, expectedHistories.get(exposureId));
            List<Message> expectedFrames = new ArrayList<>();
            for (var exposure : exposures) {
                var area = exposure.area();
                if (exposure.historyBeforeSend())
                    expectedHistories.computeIfAbsent(exposureId, id -> new Area()).add(area);
                if (!area.isEmpty()) {
                    // Zone.exposeArea applies global fog with vision off or shared fog,
                    // and individual fog history for eligible sight tokens.
                    if (zone.getVisionType() == Zone.VisionType.OFF || !policy.isUseIndividualFOW())
                        expectedGlobal.add(area);
                    if (policy.isUseIndividualFOW() && token.getHasSight())
                        expectedHistories.computeIfAbsent(exposureId, id -> new Area()).add(area);
                }
                expectedFrames.add(exposeFrame(zone, token, area));
                if (exposure.historyBeforeSend())
                    expectedFrames.add(historyFrame(zone, exposureId, expectedHistories.get(exposureId)));
            }
            frames = List.copyOf(expectedFrames);
        }

        Eligibility eligibility() { return eligibility; }
        List<Message> frames() { return frames; }
        Area exposureArea(int index) { return new Area(exposures.get(index).area()); }
    }

    /** The multiplayer branch of PointerTool.exposeFoW; no personal-server preferences are inferred. */
    static Eligibility eligibility(Zone zone, Token token, ServerPolicy policy, Player player) {
        require(zone != null && token != null && policy != null && player != null && player.isGM()
                && zone.getToken(token.getId()) == token, "Fog requires an attached token and explicit GM policy");
        if (!zone.hasFog()) return new Eligibility(false, "fog-disabled");
        if (policy.isAutoRevealOnMovement() && token.isOwner(player.getName()))
            return new Eligibility(true, "owner-auto-reveal");
        if (policy.isAutoRevealOnMovement() && token.hasOwners())
            return new Eligibility(true, "gm-owned-token-auto-reveal");
        if (policy.getGmRevealsVisionForUnownedTokens() && !token.hasOwners())
            return new Eligibility(true, "gm-unowned-token-reveal");
        return new Eligibility(false, "ownership-policy-excludes-token");
    }

    /** Call after the native movement callback, with its validated single-leg path still attached. */
    static Plan project(Zone zone, Token token, ServerPolicy policy, Player player) {
        return project(zone, token, policy, player, new Pf2eMaskBudget());
    }

    static Plan project(Zone zone, Token token, ServerPolicy policy, Player player, Pf2eMaskBudget masks) {
        requireOffline(zone, token, policy, player);
        var eligible = eligibility(zone, token, policy, player);
        if (!eligible.expose()) return new Plan(zone, token, policy, player, eligible, List.of());

        var before = zone.toDto();
        var path = token.getLastPath();
        require(token.isSnapToGrid() && zone.getGrid() instanceof SquareGrid
                        && token.getExposedAreaGUID() != null && path != null
                        && zone.getTokenCount() <= MAX_MAP_TOKENS,
                "Unsupported fog movement target or path");
        var cells = path.getCellPath();
        var waypoints = path.getWayPointList();
        require(cells.size() >= 2 && cells.size() <= MAX_ROUTE_CELLS
                        && !waypoints.isEmpty() && waypoints.size() <= 2,
                "Fog requires a bounded single-leg path");
        var first = gridPoint(zone, cells.getFirst());
        var last = gridPoint(zone, cells.getLast());
        require(first.x == token.getLastX() && first.y == token.getLastY()
                        && last.x == token.getX() && last.y == token.getY(),
                "Fog movement history does not match the approved transition");

        var exposures = new ArrayList<Exposure>();
        // exposeLastPath still creates and publishes the addressed history for a blind
        // token. The waypoint/current-visible branch explicitly skips it.
        if (!zone.getWaypointExposureToggle() || token.getHasSight()) {
            validateVisibilityInputs(zone, token);
            masks.check(zone);
            var view = new ZoneView(zone);
            var gmView = new PlayerView(player.getRole());
            try {
                if (!zone.getWaypointExposureToggle()) {
                    // FogUtil's last-path branch uses a newly identified native copy,
                    // unions visibility at each snapped path cell, then exposes the current token.
                    var copy = new Token(token);
                    var visible = new ArrayList<Area>();
                    for (var cell : cells) {
                        var point = gridPoint(zone, cell);
                        copy.setX(point.x);
                        copy.setY(point.y);
                        visible.add(visible(view, copy, gmView));
                        view.flush(copy);
                    }
                    exposures.add(new Exposure(GeometryUtil.destructiveUnion(visible), true));
                    if (token.getHasSight()) {
                        view.flush(token);
                        exposures.add(new Exposure(visible(view, token, gmView), false));
                    }
                } else {
                    // The native final-call waypoint branch copies the token but retains its ID.
                    var copy = token.clone();
                    require(copy != null, "Unable to copy exposure token");
                    for (var waypoint : waypoints) {
                        var point = gridPoint(zone, waypoint);
                        copy.setX(point.x);
                        copy.setY(point.y);
                        view.flush(copy);
                        exposures.add(new Exposure(visible(view, copy, gmView), false));
                    }
                    view.flush(token);
                }
            } finally {
                new MapToolEventBus().getMainEventBus().unregister(view);
            }
        }
        require(zone.toDto().equals(before), "Fog projection changed the native map");
        return new Plan(zone, token, policy, player, eligible, exposures);
    }

    /** Applies only the local native model effects in the socket-free rehearsal. */
    static void apply(Zone zone, Token token, ServerPolicy policy, Player player, Plan plan) {
        requireOffline(zone, token, policy, player);
        require(plan != null && !plan.used && plan.tokenId.equals(token.getId())
                        && plan.player.equals(player.getName()) && plan.policy.equals(policy.toDto())
                        && plan.before.equals(zone.toDto()) && plan.eligibility.equals(eligibility(zone, token, policy, player)),
                "Fog plan is stale");
        require(!plan.eligibility.expose() || plan.tokenHistoryAlias == tokenHistoryAlias(zone, token),
                "Fog history alias changed");
        plan.used = true;
        for (var exposure : plan.exposures) {
            if (exposure.historyBeforeSend()) {
                // FogUtil adds path history before exposing the area or serializing metadata.
                var history = zone.getExposedAreaMetaData().computeIfAbsent(plan.exposureId,
                        id -> new ExposedAreaMetaData());
                history.addToExposedAreaHistory(exposure.area());
                zone.putToken(token);
            }
            zone.exposeArea(exposure.area(), Set.of(token.getId()));
        }
        require(withoutFog(zone.toDto()).equals(withoutFog(plan.before)), "Fog changed unrelated map state");
        require(equalAreas(zone.getExposedArea(), plan.expectedGlobal), "Global exposure differs from projection");
        var after = histories(zone);
        require(after.keySet().equals(plan.expectedHistories.keySet()), "Unexpected exposure history identity");
        for (var entry : plan.expectedHistories.entrySet())
            require(equalAreas(after.get(entry.getKey()), entry.getValue()), "Exposure history differs from projection");
    }

    private static Message exposeFrame(Zone zone, Token token, Area area) {
        return Message.newBuilder().setExposeFowMsg(ExposeFowMsg.newBuilder()
                .setZoneGuid(zone.getId().toString()).setArea(Mapper.map(area))
                .addTokenGuid(token.getId().toString())).build();
    }

    private static Message historyFrame(Zone zone, GUID exposureId, Area area) {
        return Message.newBuilder().setUpdateExposedAreaMetaMsg(UpdateExposedAreaMetaMsg.newBuilder()
                .setZoneGuid(zone.getId().toString()).setTokenGuid(StringValue.of(exposureId.toString()))
                .setArea(Mapper.map(area))).build();
    }

    private static void requireOffline(Zone zone, Token token, ServerPolicy policy, Player player) {
        IsolatedNetworkGuard.requireMode("offline");
        require(EventQueue.isDispatchThread() && NativeContext.headless() && MapTool.getServer() == null
                        && MapTool.getFrame() == null && MapTool.getClient() != null
                        && !MapTool.getClient().getConnection().isAlive() && !MapTool.isPersonalServer()
                        && player == MapTool.getPlayer() && policy != null && MapTool.getServerPolicy() != null
                        && policy.toDto().equals(MapTool.getServerPolicy().toDto())
                        && zone != null && token != null && MapTool.getCampaign().getZone(zone.getId()) == zone
                        && zone.getToken(token.getId()) == token,
                "Fog plan requires the isolated authoritative model and policy on the EDT");
    }

    private static void validateVisibilityInputs(Zone zone, Token token) {
        var grid = zone.getGrid();
        require(Double.isFinite(zone.getUnitsPerCell()) && zone.getUnitsPerCell() > 0
                        && NativeSpatial.validGridGeometry(grid), "Unresolved native sight geometry");
        if (token.getHasSight()) {
            var sight = MapTool.getCampaign().getSightType(token.getSightType());
            require(sight != null, "Unresolved native sight type");
            var sightRange = sight.getDistance() == 0 ? zone.getTokenVisionDistance() : sight.getDistance();
            var pixels = sightRange * grid.getSize() / zone.getUnitsPerCell();
            require(Double.isFinite(pixels) && pixels >= 0 && pixels <= MAX_VISION_EXTENT,
                    "Native sight range exceeds rehearsal limit");
        }
        require(zone.getWalls().getWalls().limit(MAX_WALLS + 1L).count() <= MAX_WALLS,
                "Native fog wall count exceeds rehearsal limit");
    }

    private static Area visible(ZoneView zoneView, Token token, PlayerView playerView) {
        var area = zoneView.getVisibleArea(token, playerView);
        // Native visibility catches geometry failures and can return an empty area.
        // For a sight token the rehearsal cannot certify an empty result independently.
        require(area != null && (!token.getHasSight() || !area.isEmpty()),
                "Native sight exposure is empty or indeterminate");
        require(area.getBounds2D().getWidth() <= 2d * MAX_VISION_EXTENT
                        && area.getBounds2D().getHeight() <= 2d * MAX_VISION_EXTENT,
                "Native visibility exceeds rehearsal limit");
        return new Area(area);
    }

    private static ZonePoint gridPoint(Zone zone, AbstractPoint point) {
        require(point instanceof CellPoint, "Fog path is not a snapped cell path");
        var cell = (CellPoint) point;
        require(Math.abs((long) cell.x) <= 2048 && Math.abs((long) cell.y) <= 2048,
                "Fog movement cell exceeds rehearsal limit");
        return zone.getGrid().convert(cell);
    }

    private static Map<GUID, Area> histories(Zone zone) {
        var result = new HashMap<GUID, Area>();
        zone.getExposedAreaMetaData().forEach((id, history) -> result.put(id, new Area(history.getExposedAreaHistory())));
        return result;
    }

    // The approved XStream save has two keys for the same PC history. Zone.fromDto
    // allocates independent metadata per key. No second update is sent in either case.
    static boolean tokenHistoryAlias(Zone zone, Token actor) {
        var id = actor.getExposedAreaGUID();
        var target = zone.getExposedAreaMetaData().get(id);
        if (target == null) return false;
        boolean alias = false;
        for (var map : MapTool.getCampaign().getZones()) {
            for (var entry : map.getExposedAreaMetaData().entrySet()) {
                if (map == zone && id.equals(entry.getKey())) continue;
                if (entry.getValue().getExposedAreaHistory() != target.getExposedAreaHistory()) continue;
                require(!alias && map == zone && entry.getValue() == target && actor.getId().equals(entry.getKey()),
                        "Unexpected shared fog history");
                alias = true;
            }
        }
        return alias;
    }

    private static ZoneDto withoutFog(ZoneDto dto) {
        return dto.toBuilder().clearExposedArea().clearExposedAreaMeta().build();
    }

    static boolean equalAreas(Area a, Area b) {
        // Both paths are independently built by the same native operations. Compare
        // every segment, winding rule and double exactly. A new Boolean XOR operation
        // can introduce rounding artifacts even on two copies of a complex contour.
        return Mapper.map(a).equals(Mapper.map(b));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
