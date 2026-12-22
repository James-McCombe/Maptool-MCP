// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.Int32Value;
import com.google.protobuf.StringValue;
import com.google.protobuf.UnknownFieldSet;
import java.awt.EventQueue;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.rptools.maptool.client.walker.astar.PathPreview;
import net.rptools.maptool.model.CellPoint;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Grid;
import net.rptools.maptool.model.GridlessGrid;
import net.rptools.maptool.model.Path;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.server.proto.*;
import net.rptools.maptool.server.proto.drawing.IntPointDto;

/** Complete token wire replacement using ordered cell history from a detached route. */
final class NativeMoveTokenTests {
    static void run() throws Exception {
        EventQueue.invokeAndWait(() -> {
            preservationAndWire();
            rejectedInputs();
        });
    }

    private static void preservationAndWire() {
        // Odd grid size and signed offsets distinguish cell positions, pixel positions,
        // and the drag anchor at cell center.
        var grid = grid();
        var original = token();
        var originalBytes = original.toByteString();
        check(NativeMoveToken.validate(original, grid).equals(cell(-2, 1)), "aligned start cell");

        // Use a fresh history for a one-step move and a multi-step route. A final path
        // records every visited cell but has only the start and destination as waypoints.
        verifyMove(original, grid, List.of(cell(-2, 1), cell(-1, 1)), -44, 42);
        verifyMove(original, grid,
                List.of(cell(-2, 1), cell(-2, 2), cell(-1, 3), cell(0, 3), cell(1, 2)), 58, 93);

        var mutableCells = new ArrayList<>(List.of(cell(-2, 1), cell(-1, 0)));
        var firstMove = NativeMoveToken.moved(original, grid, mutableCells);
        mutableCells.clear();
        check(firstMove.getLastPath().getCellsCount() == 2, "new token is detached from route list");
        verifyMove(firstMove, grid, List.of(cell(-1, 0), cell(0, 0)), 7, -9);
        check(original.toByteString().equals(originalBytes), "source DTO and large properties remain unchanged");
        check(firstMove.getLastX() == original.getX() && firstMove.getLastY() == original.getY(),
                "first move's previous coordinates persist");
    }

    private static void verifyMove(TokenDto original, Grid grid, List<PathPreview.Cell> cells,
                                   int expectedX, int expectedY) {
        var expectedPath = PathDto.newBuilder().setPointType(PathDto.PointType.CELL_POINT);
        cells.forEach(p -> expectedPath.addCells(point(p.x(), p.y())));
        expectedPath.addWaypoints(point(cells.getFirst().x(), cells.getFirst().y()));
        expectedPath.addWaypoints(point(cells.getLast().x(), cells.getLast().y()));
        var expected = original.toBuilder()
                .setX(expectedX).setY(expectedY)
                .setLastX(original.getX()).setLastY(original.getY())
                .setLastPath(expectedPath).build();
        var moved = NativeMoveToken.moved(original, grid, cells);
        check(moved.equals(expected), "only current position, previous position and ordered path may change");

        var mapId = new GUID().toString();
        var actualEnvelope = NativeMoveToken.envelope(mapId, moved);
        var expectedEnvelope = Message.newBuilder().setPutTokenMsg(PutTokenMsg.newBuilder()
                .setZoneGuid(mapId).setToken(expected)).build();
        check(actualEnvelope.toByteString().equals(expectedEnvelope.toByteString()),
                "one full PutTokenMsg with raw expected token and exact map id");

        // Mirror the pinned desktop's Revert Last Move coordinate read. It uses the
        // first path cell, not lastX/lastY or the previous move's stale history.
        var decoded = Path.fromDto(moved.getLastPath());
        check(decoded.getCellPath().size() == cells.size(), "native codec keeps all ordered cells");
        check(decoded.getWayPointList().size() == 2, "native codec keeps start and end waypoints");
        var revert = grid.convert((CellPoint) decoded.getCellPath().getFirst());
        check(revert.x == original.getX() && revert.y == original.getY(),
                "native desktop revert target is the immediately preceding location");
    }

    private static void rejectedInputs() {
        var grid = grid();
        var token = token();
        var route = List.of(cell(-2, 1), cell(-1, 1));
        for (var malformed : List.of(
                token.toBuilder().clearId().build(),
                token.toBuilder().setId("not-a-guid").build(),
                token.toBuilder().setSnapToGrid(false).build(),
                token.toBuilder().setSnapToScale(false).build(),
                token.toBuilder().setLayer("OBJECT").build(),
                token.toBuilder().setX(token.getX() + 1).build(),
                token.toBuilder().setY(token.getY() - 1).build(),
                token.toBuilder().setX(Integer.MIN_VALUE).build(),
                token.toBuilder().setY(Integer.MAX_VALUE).build())) {
            rejected(() -> NativeMoveToken.validate(malformed, grid));
            rejected(() -> NativeMoveToken.moved(malformed, grid, route));
        }
        for (var malformed : List.of(
                List.<PathPreview.Cell>of(),
                List.of(cell(-2, 1)),
                List.of(cell(-1, 1), cell(0, 1)),
                List.of(cell(-2, 1), cell(0, 1)),
                List.of(cell(-2, 1), cell(-1, 1), cell(-1, 1)),
                List.of(cell(-2, 1), cell(-1, 1), cell(-2, 1)),
                List.of(cell(-2, 1), cell(-1, 1), cell(-2, 1), cell(-2, 2)),
                List.of(cell(-2, 1), cell(Integer.MIN_VALUE, 1)),
                Arrays.asList(cell(-2, 1), null))) {
            rejected(() -> NativeMoveToken.moved(token, grid, malformed));
        }
        rejected(() -> NativeMoveToken.moved(token, grid, null));
        rejected(() -> NativeMoveToken.validate(token, new GridlessGrid()));
        rejected(() -> NativeMoveToken.envelope("invalid-map-guid", token));

        var limit = token.toBuilder().setX(2048 * 51 + 7).setY(-9).build();
        verifyMove(limit, grid, List.of(cell(2048, 0), cell(2047, 0)), 2047 * 51 + 7, -9);
        rejected(() -> NativeMoveToken.moved(limit, grid, List.of(cell(2048, 0), cell(2049, 0))));
    }

    private static SquareGrid grid() {
        var grid = new SquareGrid();
        grid.setSize(51);
        grid.setOffset(7, -9);
        return grid;
    }

    private static TokenDto token() {
        return TokenDto.newBuilder().setId(new GUID().toString())
                .setExposedAreaGuid(new GUID().toString())
                .setName("Synthetic actor").setLayer("TOKEN").setTokenType("NPC").setTokenShape("SQUARE")
                .setPropertyType("Basic").setX(-95).setY(42).setLastX(-146).setLastY(-9)
                .setAnchorX(11).setAnchorY(-6).setWidth(51).setHeight(51).setSizeScale(1)
                .setScaleX(1).setScaleY(1).setZ(6).setSnapToGrid(true).setSnapToScale(true)
                .setIsVisible(true).setTokenOpacity(0.75f).setFacing(Int32Value.of(90))
                .setLabel(StringValue.of("")).setNotes(StringValue.newBuilder().setValue("a synthetic note")
                        .setUnknownFields(unknown()))
                .setUnknownFields(unknown())
                .setGmNotes(StringValue.of("synthetic GM note")).addOwnerList("Synthetic Owner")
                .putSpeech("phrase", "Hello").putState("Wounded", TokenDto.State.newBuilder().setBoolValue(true).build())
                .putProperties("History", "{\"entries\":[\"" + "demo-".repeat(25_000) + "\"]}")
                .putProperties("UnicodeName", "\"Geralt \u2603\"")
                .setLastPath(PathDto.newBuilder().setPointType(PathDto.PointType.CELL_POINT)
                        .addCells(point(-3, 0)).addCells(point(-2, 1))
                        .addWaypoints(point(-3, 0)).addWaypoints(point(-2, 1)))
                .build();
    }

    private static IntPointDto point(int x, int y) {
        return IntPointDto.newBuilder().setX(x).setY(y).build();
    }

    private static PathPreview.Cell cell(int x, int y) {
        return new PathPreview.Cell(x, y);
    }

    private static UnknownFieldSet unknown() {
        return UnknownFieldSet.newBuilder().addField(10001,
                UnknownFieldSet.Field.newBuilder().addVarint(1).build()).build();
    }

    private static void rejected(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Malformed or unsupported movement accepted");
        } catch (IllegalArgumentException | IllegalStateException expected) {
            // Invalid synthetic input must be rejected before a message can be dispatched.
        }
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }
}
