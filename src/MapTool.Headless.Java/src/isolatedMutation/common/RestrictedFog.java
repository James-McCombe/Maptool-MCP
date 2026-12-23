// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.StringValue;
import java.awt.EventQueue;
import java.awt.Rectangle;
import java.awt.geom.Area;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.rptools.lib.GeometryUtil;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.ui.zone.PlayerView;
import net.rptools.maptool.client.ui.zone.ZoneView;
import net.rptools.maptool.events.MapToolEventBus;
import net.rptools.maptool.model.CellPoint;
import net.rptools.maptool.model.ExposedAreaMetaData;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Grid;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.ZonePoint;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.Mapper;
import net.rptools.maptool.server.ServerCommand;
import net.rptools.maptool.server.ServerPolicy;
import net.rptools.maptool.server.proto.*;

/** Fixed synthetic chase fog using pinned FogUtil last-path and final-position operations. */
public final class RestrictedFog {
    private static final String SIGHT = "Synthetic restricted sight";
    private static final String ACTOR = LinkedFixture.INCOMING_ID;
    private static final int MAX_FRAME_BYTES = 64 * 1024;

    private RestrictedFog() {}

    private static SightTypeDto sight() {
        return SightTypeDto.newBuilder().setName(SIGHT).setMultiplier(1)
                .setDistance(10).setShape(ShapeTypeDto.SQUARE).build();
    }

    public static CampaignDto configure(CampaignDto campaign) {
        var map = LinkedFixture.zone(campaign, VanillaFixture.MAP_ID);
        var actor = VanillaFixture.token(map, ACTOR);
        require(actor.getTokenType().equals("PC"), "Restricted fog requires synthetic PC");
        // Square sight keeps wire geometry integer-valued. The movement masks remain
        // distinct from sight blockers; preserve an independently exposed island.
        var encounter = map.toBuilder().setHasFog(true).setVisionType(ZoneDto.VisionTypeDto.DAY)
                .setExposedArea(Mapper.map(new Area(new Rectangle(-100, -100, 50, 50))))
                .setTokens(map.getTokensList().indexOf(actor), actor.toBuilder()
                        .setHasSight(true).setSightType(StringValue.of(SIGHT))
                        .clearOwnerList().addOwnerList(RestrictedChat.WRITER).setOwnerType(0));
        var properties = campaign.getProperties().toBuilder().clearSightTypes()
                .setDefaultSightType(StringValue.of(SIGHT)).addSightTypes(sight());
        return campaign.toBuilder().setProperties(properties)
                .setZones(campaign.getZonesList().indexOf(map), encounter).build();
    }

    public static void configurePolicy(ServerPolicy policy) {
        policy.setAutoRevealOnMovement(true);
        policy.setUseIndividualFOW(false);
        policy.setGmRevealsVisionForUnownedTokens(false);
    }

    public static boolean validPolicy(ServerPolicy policy) {
        return policy != null && policy.isAutoRevealOnMovement() && !policy.isUseIndividualFOW()
                && !policy.getGmRevealsVisionForUnownedTokens();
    }

    /** Independently project from a detached copy of the moved fixture map. */
    public static List<Message> envelopes(CampaignDto current, String actor) {
        if (!ACTOR.equals(actor)) {
            require(ChaseFixture.ACTOR_IDS.contains(actor), "Unknown restricted actor");
            return List.of();
        }
        var dto = LinkedFixture.zone(current, VanillaFixture.MAP_ID);
        validateGeometry(dto);
        require(current.getProperties().getSightTypesList().equals(List.of(sight())),
                "Unexpected oracle sight definition");
        var token = VanillaFixture.token(dto, actor);
        var fixtureActor = VanillaFixture.token(ChaseFixture.initialZone(), ACTOR);
        require(token.getSnapToGrid() && token.getHasSight() && token.getTokenType().equals("PC")
                && token.hasSightType() && token.getSightType().getValue().equals(SIGHT)
                && token.getOwnerListList().equals(List.of(RestrictedChat.WRITER))
                && token.getSizeMapMap().equals(fixtureActor.getSizeMapMap())
                && VanillaFixture.canonicalGuid(token.getExposedAreaGuid())
                && !actor.equals(token.getExposedAreaGuid()), "Unexpected oracle sight token");
        var route = token.getLastPath();
        var cells = route.getCellsList();
        require(token.hasLastPath() && route.getPointType() == PathDto.PointType.CELL_POINT
                && cells.size() >= 2 && cells.size() <= 12 && route.getWaypointsCount() == 2,
                "Unexpected oracle fog path");
        var grid = Grid.fromDto(dto.getGrid());
        var first = grid.convert(new CellPoint(cells.getFirst().getX(), cells.getFirst().getY()));
        var last = grid.convert(new CellPoint(cells.getLast().getX(), cells.getLast().getY()));
        require(first.x == token.getLastX() && first.y == token.getLastY()
                && last.x == token.getX() && last.y == token.getY(), "Oracle fog path differs from movement");
        // For this DAY fixture without VBL or lights, ZoneView's daylight
        // contribution and illumination intersection preserve unobstructed sight.
        // The native Token constructor requires an installed MapTool client. Use
        // Grid.getBounds for the verified Medium one-cell footprint, the center
        // formula from FogUtil.calculateVisionCenter, and the SQUARE formula
        // from Grid.getShapedArea. The acting client independently uses ZoneView.
        int radius = (int) (sight().getDistance() * grid.getSize() / dto.getUnitsPerCell());
        var visible = new ArrayList<Area>();
        for (var point : cells) {
            require(point.getX() >= 0 && point.getX() <= 32 && point.getY() >= 0 && point.getY() <= 32,
                    "Oracle fog cell outside fixture");
            var bounds = grid.getBounds(new CellPoint(point.getX(), point.getY()));
            int centerX = bounds.x + bounds.width / 2;
            int centerY = bounds.y + bounds.height / 2;
            visible.add(new Area(new Rectangle(centerX - radius, centerY - radius, 2 * radius, 2 * radius)));
        }
        var end = new Area(visible.getLast());
        var path = GeometryUtil.destructiveUnion(visible);
        var prior = dto.getExposedAreaMetaMap().get(token.getExposedAreaGuid());
        var history = prior == null ? new Area() : Mapper.map(prior);
        history.add(path);
        return frames(dto.getId(), actor, token.getExposedAreaGuid(), path, end, history);
    }

    public static Plan plan(Zone zone, Token token) {
        requireIsolatedEdt();
        require(zone != null && token != null && VanillaFixture.MAP_ID.equals(zone.getId().toString())
                && ACTOR.equals(token.getId().toString()) && zone.getToken(token.getId()) == token
                && zone.hasFog() && zone.getVisionType() == Zone.VisionType.DAY
                && !zone.getWaypointExposureToggle() && token.getType() == Token.Type.PC
                && token.isOwner(RestrictedChat.WRITER) && token.getHasSight()
                && SIGHT.equals(token.getSightType()) && token.isSnapToGrid()
                && zone.getGrid() instanceof SquareGrid && zone.getGrid().getSize() == 50
                && zone.getUnitsPerCell() == 5 && zone.getTokenCount() == ChaseFixture.ACTOR_IDS.size()
                && token.getExposedAreaGUID() != null && !token.getId().equals(token.getExposedAreaGUID())
                && validPolicy(MapTool.getServerPolicy()) && MapTool.getPlayer().isGM(),
                "Invalid restricted fog target or policy");
        var before = zone.toDto();
        var cells = route(zone, token);
        validateGeometry(before);
        var nativeSight = MapTool.getCampaign().getSightType(SIGHT);
        require(nativeSight != null && nativeSight.toDto().equals(sight()), "Unexpected native sight definition");

        var view = new ZoneView(zone);
        var gm = new PlayerView(Player.Role.GM);
        var visible = new ArrayList<Area>();
        Area end;
        try {
            var copy = new Token(token);
            for (var point : cells) {
                var pos = cell(zone, point);
                copy.setX(pos.x);
                copy.setY(pos.y);
                visible.add(visible(view, copy, gm));
                view.flush(copy);
            }
            view.flush(token);
            end = visible(view, token, gm);
        } finally {
            new MapToolEventBus().getMainEventBus().unregister(view);
        }
        var walked = GeometryUtil.destructiveUnion(visible);
        require(!walked.isEmpty() && zone.toDto().equals(before), "Fog projection changed model or was empty");
        return new Plan(zone, token, before, walked, end, cumulativeHistory(zone, token, walked));
    }

    private static Area cumulativeHistory(Zone zone, Token token, Area walked) {
        var prior = zone.getExposedAreaMetaData().get(token.getExposedAreaGUID());
        var history = prior == null ? new Area() : new Area(prior.getExposedAreaHistory());
        history.add(walked);
        return history;
    }

    private static List<?> route(Zone zone, Token token) {
        var path = token.getLastPath();
        require(path != null && path.getCellPath().size() >= 2 && path.getCellPath().size() <= 12
                && path.getWayPointList().size() == 2, "Unexpected restricted fog route");
        var cells = path.getCellPath();
        var first = cell(zone, cells.getFirst());
        var last = cell(zone, cells.getLast());
        require(first.x == token.getLastX() && first.y == token.getLastY()
                && last.x == token.getX() && last.y == token.getY(), "Fog route does not match moved token");
        return cells;
    }

    private static void validateGeometry(ZoneDto before) {
        var empty = Mapper.map(new Area());
        require(before.getHasFog() && before.getVisionType() == ZoneDto.VisionTypeDto.DAY
                && before.getGrid().hasSquareGrid() && before.getGrid().getSize() == 50
                && before.getUnitsPerCell() == 5 && before.getTokensCount() == ChaseFixture.ACTOR_IDS.size()
                && before.getTopology().equals(empty) && before.getHillVbl().equals(empty)
                && before.getPitVbl().equals(empty) && before.getCoverVbl().equals(empty)
                && before.getTokensList().stream().noneMatch(t -> t.hasVbl() || t.hasHillVbl()
                        || t.hasPitVbl() || t.hasCoverVbl() || t.getLightSourcesCount() != 0)
                && before.getWalls().equals(WallTopologyDto.getDefaultInstance()), "Unexpected restricted sight topology");
    }

    private static ZonePoint cell(Zone zone, Object point) {
        require(point instanceof CellPoint, "Restricted fog path is not snapped");
        var cell = (CellPoint) point;
        require(cell.x >= 0 && cell.x <= 32 && cell.y >= 0 && cell.y <= 32, "Restricted fog cell outside map");
        return zone.getGrid().convert(cell);
    }

    private static Area visible(ZoneView view, Token token, PlayerView player) {
        var area = view.getVisibleArea(token, player);
        require(area != null && !area.isEmpty() && area.getBounds2D().getWidth() <= 500
                && area.getBounds2D().getHeight() <= 500, "Restricted native sight is empty or oversized");
        return new Area(area);
    }

    public static final class Plan {
        private final Zone zone;
        private final Token token;
        private final ZoneDto before;
        private final Area walked, end, history;
        private final List<Message> frames;
        private boolean used;

        private Plan(Zone zone, Token token, ZoneDto before, Area walked, Area end, Area history) {
            this.zone = zone;
            this.token = token;
            this.before = before;
            this.walked = walked;
            this.end = end;
            this.history = history;
            frames = RestrictedFog.frames(zone.getId().toString(), token.getId().toString(),
                    token.getExposedAreaGUID().toString(), walked, end, history);
        }

        public List<Message> frames() { return frames; }

        /** Stock encoders on the guarded acting connection, once after putToken. */
        public void send(ServerCommand commands) {
            IsolatedNetworkGuard.requireMode("client");
            require(EventQueue.isDispatchThread() && !used && commands != null
                    && MapTool.getCampaign().getZone(zone.getId()) == zone
                    && zone.getToken(token.getId()) == token && zone.toDto().equals(before)
                    && validPolicy(MapTool.getServerPolicy()) && MapTool.getPlayer().isGM()
                    && RestrictedChat.WRITER.equals(MapTool.getPlayer().getName()), "Restricted fog plan is stale");
            used = true;
            // FogUtil updates addressed history before publishing the first expose frame.
            var meta = zone.getExposedAreaMetaData().computeIfAbsent(token.getExposedAreaGUID(),
                    ignored -> new ExposedAreaMetaData());
            meta.addToExposedAreaHistory(new Area(walked));
            require(Mapper.map(meta.getExposedAreaHistory()).equals(Mapper.map(history)), "Sender history differs");
            zone.putToken(token);
            commands.exposeFoW(zone.getId(), new Area(walked), Set.of(token.getId()));
            commands.updateExposedAreaMeta(zone.getId(), token.getExposedAreaGUID(), meta);
            commands.exposeFoW(zone.getId(), new Area(end), Set.of(token.getId()));
            var expected = before;
            for (var frame : frames) expected = receive(expected, frame);
            VanillaFixture.assertZone(expected, zone.toDto());
        }
    }

    private static List<Message> frames(String map, String token, String exposure, Area walked, Area end, Area history) {
        var frames = List.of(expose(map, token, walked), Message.newBuilder()
                .setUpdateExposedAreaMetaMsg(UpdateExposedAreaMetaMsg.newBuilder()
                        .setZoneGuid(map).setTokenGuid(StringValue.of(exposure)).setArea(Mapper.map(history))).build(),
                expose(map, token, end));
        frames.forEach(frame -> require(frame.getSerializedSize() <= MAX_FRAME_BYTES, "Oversized fog frame"));
        return frames;
    }

    private static Message expose(String map, String token, Area area) {
        return Message.newBuilder().setExposeFowMsg(ExposeFowMsg.newBuilder()
                .setZoneGuid(map).setArea(Mapper.map(area)).addTokenGuid(token)).build();
    }

    /** Independent receiver projection of exactly one decoded native operation. */
    public static ZoneDto receive(ZoneDto zone, Message frame) {
        require(zone.getId().equals(VanillaFixture.MAP_ID) && zone.getHasFog()
                && zone.getVisionType() == ZoneDto.VisionTypeDto.DAY && frame.getSerializedSize() <= MAX_FRAME_BYTES,
                "Invalid restricted receiver map or frame");
        var actor = VanillaFixture.token(zone, ACTOR);
        require(actor.getHasSight() && actor.getTokenType().equals("PC"), "Missing restricted receiver PC");
        var expected = zone.toBuilder();
        if (frame.hasExposeFowMsg()) {
            var expose = frame.getExposeFowMsg();
            require(expose.getZoneGuid().equals(zone.getId()) && expose.hasArea()
                    && expose.getTokenGuidList().equals(List.of(ACTOR)), "Wrong fog exposure target");
            var accumulated = Mapper.map(zone.getExposedArea());
            var operand = Mapper.map(expose.getArea());
            require(!operand.isEmpty(), "Empty exposure frame");
            accumulated.add(operand);
            expected.setExposedArea(Mapper.map(accumulated));
        } else {
            require(frame.hasUpdateExposedAreaMetaMsg(), "Unexpected fog receiver command");
            var update = frame.getUpdateExposedAreaMetaMsg();
            require(update.getZoneGuid().equals(zone.getId()) && update.hasArea() && update.hasTokenGuid()
                    && update.getTokenGuid().getValue().equals(actor.getExposedAreaGuid()), "Wrong fog history target");
            var decoded = Mapper.map(update.getArea());
            require(!decoded.isEmpty(), "Empty exposure history frame");
            expected.putExposedAreaMeta(actor.getExposedAreaGuid(), Mapper.map(decoded));
        }
        return expected.build();
    }

    public static CampaignDto apply(CampaignDto current, Message frame) {
        var encounter = LinkedFixture.zone(current, VanillaFixture.MAP_ID);
        return current.toBuilder().setZones(current.getZonesList().indexOf(encounter), receive(encounter, frame)).build();
    }

    public static boolean isFog(Message frame) {
        return frame.hasExposeFowMsg() || frame.hasUpdateExposedAreaMetaMsg();
    }

    public static Map<String, Object> evidence(Message frame, int ordinal, String tokenId) {
        require(ACTOR.equals(tokenId) && ordinal >= 0 && ordinal <= 2, "Unexpected fog evidence target");
        if (ordinal == 1) {
            var update = frame.getUpdateExposedAreaMetaMsg();
            require(frame.hasUpdateExposedAreaMetaMsg() && update.hasArea() && update.hasTokenGuid()
                    && VanillaFixture.canonicalGuid(update.getTokenGuid().getValue())
                    && !tokenId.equals(update.getTokenGuid().getValue())
                    && VanillaFixture.MAP_ID.equals(update.getZoneGuid()), "Unexpected fog history evidence");
            return Map.of("type", "replaceExposureMetadata", "mapId", update.getZoneGuid(), "tokenId", tokenId,
                    "exposureId", update.getTokenGuid().getValue(),
                    "geometrySha256", RestrictedChat.digest(update.getArea().toByteArray()));
        }
        var exposure = frame.getExposeFowMsg();
        require(frame.hasExposeFowMsg() && exposure.hasArea() && exposure.getTokenGuidList().equals(List.of(ACTOR))
                && VanillaFixture.MAP_ID.equals(exposure.getZoneGuid()), "Unexpected fog exposure evidence");
        return Map.of("type", ordinal == 0 ? "exposeLastPath" : "exposeFinal",
                "mapId", exposure.getZoneGuid(), "tokenId", tokenId,
                "geometrySha256", RestrictedChat.digest(exposure.getArea().toByteArray()));
    }

    private static void requireIsolatedEdt() {
        IsolatedNetworkGuard.requireMode(System.getProperty("isolated.mode", "invalid"));
        require(EventQueue.isDispatchThread() && MapTool.getClient() != null && MapTool.getCampaign() != null,
                "Restricted fog requires initialized isolated EDT");
    }

    private static void require(boolean valid, String reason) { VanillaFixture.require(valid, reason); }
}
