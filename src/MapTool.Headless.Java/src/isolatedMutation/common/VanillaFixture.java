// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.CodedOutputStream;
import com.google.protobuf.Int32Value;
import com.google.protobuf.StringValue;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import net.rptools.maptool.model.Asset;
import net.rptools.maptool.model.AssetManager;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.server.proto.*;
import net.rptools.maptool.server.proto.drawing.*;

/** Independent oracle and in-memory campaign for the disposable vanilla mutation trial. */
public final class VanillaFixture {
    public static final String CAMPAIGN_ID = "A0000000000000000000000000000001";
    public static final String MAP_ID = "A0000000000000000000000000000002";
    public static final String FIRST_ID = "A0000000000000000000000000000003";
    public static final String SECOND_ID = "A0000000000000000000000000000004";
    public static final int DEST_X = 4;
    public static final int DEST_Y = 2;
    public static final String IMAGE_ID = "b149d58beed6c42d2646d7cc08817293";
    private static final String FIRST_EXPOSURE = "A0000000000000000000000000000005";
    private static final String SECOND_EXPOSURE = "A0000000000000000000000000000006";
    // Default Medium footprint from pinned squareGridFootprints.xml, scale 1, one occupied cell.
    private static final String MEDIUM = "7F000101CF65152A050000002A000101";
    private static final String SQUARE_GRID = "net.rptools.maptool.model.SquareGrid";
    // Synthetic solid RGB PNG, one pixel, generated from literal scanline bytes 50 90 C0.
    private static final String IMAGE =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGMImHAAAALUAaGysefKAAAAAElFTkSuQmCC";

    private VanillaFixture() {}

    /** Called only by the isolated host, whose asset cache is disposable. */
    public static void installImage() {
        var asset = Asset.createImageAsset("Synthetic square", Base64.getDecoder().decode(IMAGE));
        require(IMAGE_ID.equals(asset.getMD5Key().toString()), "Synthetic image digest mismatch");
        AssetManager.putAsset(asset);
    }

    /** Requires the host's initialized native client. No campaign files or macros are involved. */
    public static Campaign createCampaign() {
        return createCampaign(initialCampaign());
    }

    static Campaign createCampaign(CampaignDto fixture) {
        var campaign = Campaign.fromDto(fixture);
        // Native InitiativeList.fromDto keeps the map ID but defers looking up its model
        // through MapTool.getCampaign(). Bind the known local map before stock host copying.
        var zone = campaign.getZone(new GUID(MAP_ID));
        zone.getInitiativeList().setZone(zone);
        assertCampaign(campaign.toDto(), fixture.getZones(0));
        return campaign;
    }

    public static CampaignDto initialCampaign() {
        return CampaignDto.newBuilder().setId(CAMPAIGN_ID).setName("Synthetic vanilla campaign")
                .setLandingMapId(MAP_ID)
                .setProperties(CampaignPropertiesDto.newBuilder()
                        .setDefaultTokenPropertyType(StringValue.of("Basic"))
                        .setInitiativePanelButtonsDisabled(false).setInitiativeMovementLock(false))
                .addZones(initialZone()).build();
    }

    public static ZoneDto initialZone() {
        var empty = AreaDto.newBuilder().setPath(PathShapeDto.newBuilder()
                .setWinding(PathShapeDto.WindingRule.NON_ZERO)).build();
        var builder = ZoneDto.newBuilder().setId(MAP_ID).setCreationTime(1_000)
                .setName("Synthetic vanilla map").setIsVisible(true)
                .setGrid(GridDto.newBuilder().setSize(50).setSquareGrid(SquareGridDto.getDefaultInstance()))
                .setGridColor(0xff000000).setImageScaleX(1).setImageScaleY(1)
                .setTokenVisionDistance(250).setUnitsPerCell(5)
                .setAStarRounding(ZoneDto.AStarRoundingOptionsDto.NONE)
                .setVisionType(ZoneDto.VisionTypeDto.OFF).setLightingStyle(ZoneDto.LightingStyleDto.OVERTOP)
                .setTokenSelection(ZoneDto.TokenSelectionDto.ALL)
                .setFogPaint(paint(0xff000000)).setBackgroundPaint(paint(0xffe5e5e5))
                .setExposedArea(empty).setTopology(empty).setHillVbl(empty).setPitVbl(empty)
                .setCoverVbl(empty).setTopologyTerrain(empty)
                .setWalls(WallTopologyDto.getDefaultInstance())
                .setBoardPosition(point(0, 0)).setDrawBoard(true).setHasFog(false)
                .addTokens(actor(FIRST_ID, FIRST_EXPOSURE, "Synthetic first", 0, 0, 1))
                .addTokens(actor(SECOND_ID, SECOND_EXPOSURE, "Synthetic second", 100, 100, 2))
                .setInitiative(InitiativeListDto.newBuilder().setZoneId(MAP_ID).setCurrent(0).setRound(1)
                        .addTokens(TokenInitiativeDto.newBuilder().setTokenId(FIRST_ID)
                                .setState(StringValue.of("17")))
                        .addTokens(TokenInitiativeDto.newBuilder().setTokenId(SECOND_ID)
                                .setState(StringValue.of("11"))));
        for (String layer : List.of("TOKEN", "GM", "OBJECT", "BACKGROUND")) {
            builder.putDrawables(layer, DrawnElementListDto.getDefaultInstance());
        }
        return builder.build();
    }

    static TokenDto actor(String id, String exposureId, String name, int x, int y, int z) {
        return TokenDto.newBuilder().setId(id).setExposedAreaGuid(exposureId).setName(name)
                .setX(x).setY(y).setZ(z).setWidth(50).setHeight(50).setIsoWidth(50).setIsoHeight(50)
                .setLayer("TOKEN").setTokenType("NPC").setTokenShape("SQUARE").setPropertyType("Basic")
                .setSnapToGrid(true).setSnapToScale(true).setScaleX(1).setScaleY(1).setSizeScale(1)
                .setIsVisible(true).setTokenOpacity(1).setVblColorSensitivity(-1).setAlwaysVisibleTolerance(2)
                .setFacing(Int32Value.of(90)).setAnchorX(3).setAnchorY(4)
                .setLabel(StringValue.of(name)).setNotes(StringValue.of("Synthetic public note"))
                .setGmName(StringValue.of(name)).setGmNotes(StringValue.of("Synthetic GM note"))
                .setNotesType("text/plain").setGmNotesType("text/plain")
                .putProperties("fixturemarker", "preserve " + name).putSpeech("fixture", "Synthetic speech")
                .putSizeMap(SQUARE_GRID, MEDIUM).putImageAssetMap("", IMAGE_ID)
                .addTerrainModifiersIgnored(TerrainModifierOperationDto.NONE).build();
    }

    private static DrawablePaintDto paint(int color) {
        return DrawablePaintDto.newBuilder().setColorPaint(DrawableColorPaintDto.newBuilder().setColor(color)).build();
    }

    static IntPointDto point(int x, int y) {
        return IntPointDto.newBuilder().setX(x).setY(y).build();
    }

    public static ZoneDto zone(Campaign campaign) {
        require(campaign != null && campaign.getZones().size() == 1, "Expected one campaign map");
        var zone = campaign.getZone(new GUID(MAP_ID));
        require(zone != null, "Expected fixture map");
        return zone.toDto();
    }

    public static TokenDto token(ZoneDto zone, String id) {
        var matches = zone.getTokensList().stream().filter(t -> id.equals(t.getId())).toList();
        require(matches.size() == 1, "Expected one token with the fixture target identity");
        return matches.getFirst();
    }

    /** The stock Zone copy at server startup generates new token exposure GUIDs.
     *  Adopt only these identities when establishing the hosted baseline. Later comparisons
     *  retain the complete detached hosted baseline, including both generated GUIDs. */
    public static ZoneDto baselineFor(ZoneDto observed) {
        String first = token(observed, FIRST_ID).getExposedAreaGuid();
        String second = token(observed, SECOND_ID).getExposedAreaGuid();
        require(canonicalGuid(first) && canonicalGuid(second) && !first.equals(second),
                "Expected distinct canonical exposure GUIDs");
        var zone = initialZone();
        return zone.toBuilder()
                .setTokens(0, zone.getTokens(0).toBuilder().setExposedAreaGuid(first))
                .setTokens(1, zone.getTokens(1).toBuilder().setExposedAreaGuid(second)).build();
    }

    public static void assertBaseline(ZoneDto observed) {
        assertZone(baselineFor(observed), observed);
    }

    public static void assertCampaign(CampaignDto campaign, ZoneDto expectedZone) {
        require(campaign.getZonesCount() == 1, "Unexpected campaign map count");
        assertMessage(initialCampaign().toBuilder().clearZones().build(), campaign.toBuilder().clearZones().build(),
                "Unrelated campaign state or policy differs from fixture");
        assertZone(expectedZone, campaign.getZones(0));
    }

    public static ZoneDto expectedNext(ZoneDto baseline) {
        assertBaseline(baseline);
        return baseline.toBuilder().setInitiative(baseline.getInitiative().toBuilder().setCurrent(1)).build();
    }

    public static ZoneDto expectedMoved(ZoneDto baseline) {
        var next = expectedNext(baseline);
        var moved = token(next, SECOND_ID).toBuilder()
                .setX(200).setY(100).setLastX(100).setLastY(100)
                .setLastPath(PathDto.newBuilder().setPointType(PathDto.PointType.CELL_POINT)
                        .addCells(point(2, 2)).addCells(point(3, 2)).addCells(point(4, 2))
                        .addWaypoints(point(2, 2)).addWaypoints(point(4, 2))).build();
        var builder = next.toBuilder();
        for (int i = 0; i < next.getTokensCount(); i++) {
            if (SECOND_ID.equals(next.getTokens(i).getId())) builder.setTokens(i, moved);
        }
        return builder.build();
    }

    public static Message nextEnvelope(ZoneDto baseline) {
        return Message.newBuilder().setUpdateInitiativeMsg(UpdateInitiativeMsg.newBuilder()
                .setList(expectedNext(baseline).getInitiative())).build();
    }

    public static Message moveEnvelope(ZoneDto baseline) {
        return Message.newBuilder().setPutTokenMsg(PutTokenMsg.newBuilder().setZoneGuid(MAP_ID)
                .setToken(token(expectedMoved(baseline), SECOND_ID))).build();
    }

    public static void assertZone(ZoneDto expected, ZoneDto actual) {
        assertMessage(canonicalZone(expected), canonicalZone(actual),
                "Fixture map, initiative, tokens or unrelated state differs from expectation");
    }

    // Diagnostic output exposes only protobuf field paths, never any fixture or received values.
    private static void assertMessage(com.google.protobuf.Message expected, com.google.protobuf.Message actual,
                                      String reason) {
        if (expected.equals(actual)) return;
        var paths = new ArrayList<String>();
        differingFields(expected, actual, "", paths);
        throw new IllegalStateException(reason + " (fields: " + String.join(", ", paths) + ")");
    }

    private static void differingFields(com.google.protobuf.Message expected, com.google.protobuf.Message actual,
                                        String prefix, List<String> paths) {
        for (var field : expected.getDescriptorForType().getFields()) {
            if (paths.size() >= 8) return;
            String path = prefix + field.getName();
            var a = expected.getAllFields().get(field);
            var b = actual.getAllFields().get(field);
            if (java.util.Objects.equals(a, b)) continue;
            if (a instanceof com.google.protobuf.Message am && b instanceof com.google.protobuf.Message bm) {
                differingFields(am, bm, path + ".", paths);
            } else if (!field.isMapField() && a instanceof List<?> al && b instanceof List<?> bl
                    && al.size() == bl.size() && !al.isEmpty()
                    && al.getFirst() instanceof com.google.protobuf.Message) {
                for (int i = 0; i < al.size() && paths.size() < 8; i++) {
                    differingFields((com.google.protobuf.Message) al.get(i),
                            (com.google.protobuf.Message) bl.get(i), path + "[" + i + "].", paths);
                }
            } else {
                paths.add(path);
            }
        }
        if (paths.size() < 8 && !expected.getUnknownFields().equals(actual.getUnknownFields())) {
            paths.add(prefix + "unknown_fields");
        }
    }

    /** Zone's token map iteration order is unspecified. All other repeated fields, most
     * importantly initiative order and path history, remain exactly as provided. */
    private static ZoneDto canonicalZone(ZoneDto zone) {
        return zone.toBuilder().clearTokens().addAllTokens(zone.getTokensList().stream()
                .sorted(Comparator.comparing(TokenDto::getId)).toList()).build();
    }

    public static String zoneSha256(ZoneDto zone) {
        try {
            var canonical = canonicalZone(zone);
            var bytes = new byte[canonical.getSerializedSize()];
            var output = CodedOutputStream.newInstance(bytes);
            output.useDeterministicSerialization();
            canonical.writeTo(output);
            output.checkNoSpaceLeft();
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (IOException | NoSuchAlgorithmException failure) {
            throw new IllegalStateException("Fixture digest unavailable", failure);
        }
    }

    static boolean canonicalGuid(String id) {
        return id.matches("[0-9A-F]{32}");
    }

    static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
