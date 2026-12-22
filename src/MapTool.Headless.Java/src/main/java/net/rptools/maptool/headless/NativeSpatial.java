// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.Rectangle;
import java.util.*;
import net.rptools.maptool.model.*;

/** Read-only spatial queries on the native model thread. All bounds are in zone pixels. */
final class NativeSpatial {
    private static final int MAX_CELLS = 256;

    private NativeSpatial() {}

    static Map<String, Object> mapGeometry(Campaign campaign, Zone zone) {
        var grid = zone.getGrid();
        var type = gridType(grid);
        var result = mapContext(campaign, zone);
        // Zone width and height are legacy metadata. Under the optional board image the
        // background tiles or fills indefinitely. Reading geometry must not fetch the image.
        result.put("mapDimensions", Map.of("status", "unbounded",
                "storedWidth", zone.getWidth(), "storedHeight", zone.getHeight()));
        result.put("board", Map.of("x", zone.getBoardX(), "y", zone.getBoardY(),
                "imagePresent", zone.getMapAssetId() != null));

        var geometry = new LinkedHashMap<String, Object>();
        geometry.put("type", type);
        geometry.put("size", grid.getSize());
        geometry.put("offsetX", grid.getOffsetX());
        geometry.put("offsetY", grid.getOffsetY());
        double units = zone.getUnitsPerCell();
        geometry.put("unitsPerCell", Double.isFinite(units) ? units : null);
        geometry.put("cellWidth", type.equals("gridless") ? null : positiveFinite(grid.getCellWidth()));
        geometry.put("cellHeight", type.equals("gridless") ? null : positiveFinite(grid.getCellHeight()));
        geometry.put("occupiedCellsSupported", supportsOccupiedCells(grid) && validGridGeometry(grid));
        result.put("grid", geometry);
        return result;
    }

    static Map<String, Object> tokenFootprint(Campaign campaign, Zone zone, Token token) {
        var result = mapContext(campaign, zone);
        result.put("tokenId", token.getId().toString());
        result.put("gridType", gridType(zone.getGrid()));
        result.put("position", point(token.getX(), token.getY()));
        result.put("snapToGrid", token.isSnapToGrid());
        result.put("snapToScale", token.isSnapToScale());
        result.put("dimensions", Map.of("width", token.getWidth(), "height", token.getHeight()));

        var geometry = tokenGeometry(zone, token);
        var footprint = geometry.footprint();
        result.put("footprint", footprint == null ? null : Map.of(
                "name", Objects.toString(footprint.getName(), ""), "scale", footprint.getScale()));
        result.put("footprintBoundsStatus", geometry.boundsStatus());
        result.put("footprintBounds", geometry.bounds() == null ? null : rectangle(geometry.bounds()));

        var occupied = geometry.occupied();
        boolean cellsAvailable = geometry.cellsStatus().equals("available");
        var cells = new LinkedHashMap<String, Object>();
        cells.put("status", geometry.cellsStatus());
        cells.put("count", cellsAvailable ? occupied.size() : null);
        cells.put("truncated", cellsAvailable && occupied.size() > MAX_CELLS);
        cells.put("cells", cellsAvailable ? occupied.stream()
                .sorted(Comparator.comparingInt((CellPoint p) -> p.x).thenComparingInt(p -> p.y))
                .limit(MAX_CELLS).map(p -> point(p.x, p.y)).toList() : List.of());
        cells.put("bounds", cellsAvailable ? rectangle(geometry.cellBounds()) : null);
        result.put("occupiedCells", cells);
        return result;
    }

    /** Native geometry captured for one query, including all cells before serialization limits. */
    record TokenGeometry(TokenFootprint footprint, String boundsStatus, Rectangle bounds,
                         String cellsStatus, Rectangle cellBounds, Set<CellPoint> occupied) {}

    static TokenGeometry tokenGeometry(Zone zone, Token token) {
        var grid = zone.getGrid();
        var type = gridType(grid);

        String boundsStatus = "unsupported_grid";
        String cellsStatus = "unsupported_grid";
        TokenFootprint footprintInfo = null;
        Rectangle bounds = null;
        Rectangle cellBounds = null;
        Set<CellPoint> occupied = Set.of();
        if (supportsOccupiedCells(grid) || type.equals("gridless")) {
            cellsStatus = type.equals("gridless") ? "gridless"
                    : token.isSnapToGrid() && token.isSnapToScale() ? "invalid_geometry" : "unsnapped";
            boundsStatus = "invalid_geometry";
            if (validGridGeometry(grid) && safeRelativePosition(grid, token.getX(), token.getY())) {
                var footprint = token.getFootprint(grid);
                if (footprint != null && positiveFinite(footprint.getScale()) != null) {
                    footprintInfo = footprint;
                    var anchor = grid.convert(new ZonePoint(token.getX(), token.getY()));
                    // The native footprint uses the converted anchor even when it is only
                    // needed as the nominal size of a freely positioned or freely sized token.
                    occupied = token.getOccupiedCells(grid);
                    cellBounds = occupiedBounds(grid, anchor, occupied);
                    if (cellBounds != null) {
                        bounds = safeFootprintBounds(zone, token, footprint, cellBounds);
                        if (bounds != null) {
                            boundsStatus = "available";
                            if (cellsStatus.equals("invalid_geometry")) cellsStatus = "available";
                        }
                    }
                }
            }
        }
        boolean cellsAvailable = cellsStatus.equals("available");
        return new TokenGeometry(footprintInfo, boundsStatus, bounds, cellsStatus,
                cellsAvailable ? cellBounds : null, cellsAvailable ? Set.copyOf(occupied) : Set.of());
    }

    static Map<String, Object> mapContext(Campaign campaign, Zone zone) {
        var result = new LinkedHashMap<String, Object>();
        result.put("campaignId", campaign.getId().toString());
        result.put("mapId", zone.getId().toString());
        result.put("coordinateSpace", "zone_pixels");
        return result;
    }

    static String gridType(Grid grid) {
        // Recognize only the pinned runtime's known configurations. Do not assume a new
        // grid class or isometric hex has the same geometry as a supported class.
        if (grid.getClass() == SquareGrid.class) return "square";
        if (grid.getClass() == GridlessGrid.class) return "gridless";
        if (grid.isIsometric()) return "isometric";
        if (grid.getClass() == HexGridHorizontal.class) return "hex_horizontal";
        if (grid.getClass() == HexGridVertical.class) return "hex_vertical";
        return "unsupported";
    }

    static boolean supportsOccupiedCells(Grid grid) {
        return switch (gridType(grid)) {
            case "square", "hex_horizontal", "hex_vertical" -> true;
            default -> false;
        };
    }

    static boolean validGridGeometry(Grid grid) {
        return grid.getSize() >= Grid.MIN_GRID_SIZE && grid.getSize() <= Grid.MAX_GRID_SIZE
                && validCellDimension(grid.getCellWidth()) && validCellDimension(grid.getCellHeight());
    }

    private static boolean validCellDimension(double value) {
        return Double.isFinite(value) && value >= 1 && value <= Integer.MAX_VALUE / 2;
    }

    private static Double positiveFinite(double value) {
        return Double.isFinite(value) && value > 0 ? value : null;
    }

    static boolean safeRelativePosition(Grid grid, int x, int y) {
        if (grid instanceof GridlessGrid) return true;
        // Native conversion performs int subtraction and may need the adjacent cell.
        // Reserve that margin instead of obtaining a wrapped coordinate.
        return Math.abs((long) x - grid.getOffsetX()) + 2 * grid.getCellWidth() <= Integer.MAX_VALUE
                && Math.abs((long) y - grid.getOffsetY()) + 2 * grid.getCellHeight() <= Integer.MAX_VALUE;
    }

    static boolean safeCellPosition(Grid grid, CellPoint cell) {
        // On the major hex axis the full cell diameter conservatively bounds the step.
        return grid instanceof GridlessGrid
                || (Math.abs(cell.x * grid.getCellWidth()) + Math.abs((long) grid.getOffsetX())
                            + grid.getCellWidth() <= Integer.MAX_VALUE
                && Math.abs(cell.y * grid.getCellHeight()) + Math.abs((long) grid.getOffsetY())
                            + grid.getCellHeight() <= Integer.MAX_VALUE);
    }

    private static Rectangle occupiedBounds(Grid grid, CellPoint anchor, Set<CellPoint> cells) {
        if (cells.isEmpty() || !cells.contains(anchor)) return null;
        Rectangle bounds = null;
        for (var cell : cells) {
            if (!safeCellPosition(grid, cell)) return null;
            var cellBounds = grid.getBounds(cell);
            if (!validBounds(cellBounds)) return null;
            if (bounds == null) {
                bounds = new Rectangle(cellBounds);
            } else {
                // Rectangle's int union can saturate. Reject an unrepresentable union.
                double minX = Math.min(bounds.getMinX(), cellBounds.getMinX());
                double minY = Math.min(bounds.getMinY(), cellBounds.getMinY());
                double maxX = Math.max(bounds.getMaxX(), cellBounds.getMaxX());
                double maxY = Math.max(bounds.getMaxY(), cellBounds.getMaxY());
                if (maxX - minX > Integer.MAX_VALUE || maxY - minY > Integer.MAX_VALUE) return null;
                bounds.add(cellBounds);
            }
        }
        return bounds;
    }

    private static Rectangle safeFootprintBounds(Zone zone, Token token, TokenFootprint footprint,
                                                   Rectangle nominalBounds) {
        // Token.getFootprintBounds casts scaled dimensions and centering offsets to int.
        // Validate their range first, then delegate the actual geometry to the native API.
        if (!token.isSnapToScale() && (token.getWidth() <= 0 || token.getHeight() <= 0
                || positiveFinite(token.getScaleX()) == null || positiveFinite(token.getScaleY()) == null)) return null;
        double width = token.isSnapToScale() ? nominalBounds.width * footprint.getScale()
                : token.getWidth() * token.getScaleX();
        double height = token.isSnapToScale() ? nominalBounds.height * footprint.getScale()
                : token.getHeight() * token.getScaleY();
        if (!validDimension(width) || !validDimension(height)) return null;
        long x = token.isSnapToGrid() ? nominalBounds.x : token.getX();
        long y = token.isSnapToGrid() ? nominalBounds.y : token.getY();
        if (token.isSnapToGrid() && token.getLayer().isSnapToGridAtCenter()) {
            x -= (int) ((width - nominalBounds.width) / 2d);
            y -= (int) ((height - nominalBounds.height) / 2d);
        }
        if (x < Integer.MIN_VALUE || y < Integer.MIN_VALUE || x > Integer.MAX_VALUE
                || y > Integer.MAX_VALUE || x + (int) width > Integer.MAX_VALUE
                || y + (int) height > Integer.MAX_VALUE) return null;
        var bounds = token.getFootprintBounds(zone);
        return validBounds(bounds) ? bounds : null;
    }

    private static boolean validDimension(double value) {
        return Double.isFinite(value) && value >= 1 && value <= Integer.MAX_VALUE;
    }

    private static boolean validBounds(Rectangle bounds) {
        return bounds.width > 0 && bounds.height > 0
                && (long) bounds.x + bounds.width <= Integer.MAX_VALUE
                && (long) bounds.y + bounds.height <= Integer.MAX_VALUE;
    }

    private static Map<String, Integer> point(int x, int y) {
        return Map.of("x", x, "y", y);
    }

    private static Map<String, Integer> rectangle(Rectangle bounds) {
        return Map.of("x", bounds.x, "y", bounds.y, "width", bounds.width, "height", bounds.height);
    }
}
