// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import net.rptools.maptool.client.walker.astar.PathPreview;
import net.rptools.maptool.model.CellPoint;
import net.rptools.maptool.model.Grid;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.InvalidGUIDException;
import net.rptools.maptool.model.Path;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.ZonePoint;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.PutTokenMsg;
import net.rptools.maptool.server.proto.TokenDto;

/** Detached wire construction for a single-leg snapped token movement on a square grid. */
final class NativeMoveToken {
    // Use the same coordinate and work limits as the isolated PathPreview.
    private static final int MAX_CELL = 2_048;
    private static final int MAX_GRID_OFFSET = 100_000;
    private static final int MAX_PATH_CELLS = 20_001;

    private NativeMoveToken() {}

    static PathPreview.Cell validate(TokenDto token, Grid grid) {
        if (token == null || !canonicalGuid(token.getId()) || !"TOKEN".equals(token.getLayer())
                || !token.getSnapToGrid() || !token.getSnapToScale())
            throw new IllegalArgumentException("Movement requires a snapped token on the token layer");
        if (grid == null || grid.getClass() != SquareGrid.class
                || grid.getSize() < Grid.MIN_GRID_SIZE || grid.getSize() > Grid.MAX_GRID_SIZE
                || Math.abs((long) grid.getOffsetX()) > MAX_GRID_OFFSET
                || Math.abs((long) grid.getOffsetY()) > MAX_GRID_OFFSET)
            throw new IllegalArgumentException("Movement requires a bounded square grid");

        // Reject out-of-range coordinates before the native square-grid integer subtraction.
        long worldLimit = (long) MAX_CELL * grid.getSize();
        if (Math.abs((long) token.getX() - grid.getOffsetX()) > worldLimit
                || Math.abs((long) token.getY() - grid.getOffsetY()) > worldLimit)
            throw new IllegalArgumentException("Token position outside the movement bounds");
        CellPoint start = grid.convert(new ZonePoint(token.getX(), token.getY()));
        ZonePoint exact = grid.convert(start);
        if (exact.x != token.getX() || exact.y != token.getY())
            throw new IllegalArgumentException("Token position is not aligned to the grid");
        return new PathPreview.Cell(start.x, start.y);
    }

    /** Uses the complete successful path from the authorized synthetic movement calculation. */
    static TokenDto moved(TokenDto token, Grid grid, List<PathPreview.Cell> cells) {
        PathPreview.Cell start = validate(token, grid);
        if (cells == null || cells.size() < 2 || cells.size() > MAX_PATH_CELLS
                || !start.equals(cells.getFirst()))
            throw new IllegalArgumentException("Movement requires a complete nonempty route from the token");

        var points = new ArrayList<CellPoint>(cells.size());
        var visited = new HashSet<PathPreview.Cell>();
        PathPreview.Cell previous = null;
        for (var cell : cells) {
            if (cell == null || Math.abs((long) cell.x()) > MAX_CELL
                    || Math.abs((long) cell.y()) > MAX_CELL || !visited.add(cell))
                throw new IllegalArgumentException("Unsupported movement route cell");
            if (previous != null && (Math.abs(cell.x() - previous.x()) > 1
                    || Math.abs(cell.y() - previous.y()) > 1))
                throw new IllegalArgumentException("Movement route has a gap");
            points.add(new CellPoint(cell.x(), cell.y()));
            previous = cell;
        }

        // AbstractZoneWalker.getPath appends the starting waypoint, then the single partial
        // path without its duplicated start. Path.toDto writes cells and waypoints in order.
        // Search distance and cancellation metadata are not part of the pinned PathDto.
        var path = new Path<CellPoint>();
        path.appendWaypoint(points.getFirst());
        path.appendPartialPath(points.subList(1, points.size()));

        // For a snapped TOKEN, the drag anchor is its origin plus the grid's center offset.
        // ZoneRenderer.commitMoveSelectionSet adds that same offset to the final cell,
        // so Token.moveDragAnchorTo sets the origin to the converted final cell. Its setX/setY
        // methods record the preceding absolute coordinates as lastX/lastY.
        ZonePoint destination = grid.convert(points.getLast());

        // The caller checks lossless native-model parity with the fresh raw token. Preserve the
        // entire raw message here, including unrelated nested messages and unknown fields.
        return token.toBuilder()
                .setLastX(token.getX()).setLastY(token.getY())
                .setX(destination.x).setY(destination.y)
                .setLastPath(path.toDto())
                .build();
    }

    /** Mirrors the envelope in ServerCommandClientImpl.putToken without updating a model. */
    static Message envelope(String mapId, TokenDto moved) {
        if (!canonicalGuid(mapId) || moved == null || !canonicalGuid(moved.getId()))
            throw new IllegalArgumentException("Invalid movement target");
        return Message.newBuilder().setPutTokenMsg(
                PutTokenMsg.newBuilder().setZoneGuid(mapId).setToken(moved)).build();
    }

    private static boolean canonicalGuid(String id) {
        try {
            return id != null && GUID.valueOf(id).toString().equals(id);
        } catch (InvalidGUIDException invalid) {
            return false;
        }
    }
}
