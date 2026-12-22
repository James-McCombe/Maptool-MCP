// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.client.walker.astar;

import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.function.LongSupplier;
import net.rptools.lib.GeometryUtil;
import net.rptools.maptool.client.walker.WalkerMetric;
import net.rptools.maptool.model.CellPoint;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Grid;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.TokenFootprint;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.ZonePoint;
import net.rptools.maptool.model.topology.MaskTopology;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.Polygon;

/**
 * A synchronous, single-leg restricted GM route preview using the native square-grid walker.
 *
 * <p>The caller must supply an exclusively owned, detached synthetic zone and keep it and the
 * footprint stable through the call. No player view or live model is acquired by this API.
 * Coordinates and the metric are explicit, and the initial leg has zero distance and diagonal
 * parity. A non-null moving token ID excludes its masks from movement blocking.
 *
 * <p>The deadline is checked cooperatively, including during input preparation. Individual native
 * geometry operations cannot be interrupted by these checks. This isolated implementation
 * restricts the amount and extent of geometry before such operations.
 */
public final class PathPreview {
  private static final long MAX_TIMEOUT_MILLIS = 5000;
  private static final int MAX_EXPANDED_NODES = 20000;
  private static final int MAX_CELL_COORDINATE = 2048;
  private static final int MAX_GRID_OFFSET = 100000;
  private static final int MAX_FOOTPRINT_OFFSET = 16;
  private static final int MAX_FOOTPRINT_CELLS = 64;
  private static final int MAX_TOKENS = 128;
  private static final int MAX_TERRAIN_CELLS = 1024;
  private static final int MAX_WALLS = 128;
  private static final int MAX_MASK_SEGMENTS = 512;
  private static final int MAX_PREPARED_MASK_POINTS = 2048;
  private static final double MAX_COST = 10000;
  private static final double MAX_LOCAL_COORDINATE = 1000000;

  private PathPreview() {}

  public enum Status {
    SUCCESS,
    EXHAUSTED,
    TIMEOUT,
    CANCELLED,
    WORK_LIMIT,
    INVALID_INPUT,
    GEOMETRY_ERROR
  }

  public record Cell(int x, int y) {}

  public record Result(Status status, List<Cell> cells, OptionalDouble distance) {
    public Result {
      cells = List.copyOf(cells);
      Objects.requireNonNull(status);
      Objects.requireNonNull(distance);
    }
  }

  /**
   * Preview an ordered route and native rounded distance in the zone's units. Only SUCCESS
   * includes either. EXHAUSTED is relative to the native search envelope.
   */
  public static Result compute(
      Zone zone,
      CellPoint start,
      CellPoint goal,
      TokenFootprint footprint,
      GUID movingTokenId,
      Set<Token.TerrainModifierOperation> terrainIgnored,
      WalkerMetric metric,
      boolean vblBlocksMove,
      long timeoutMillis,
      int maxExpandedNodes) {
    return compute(
        zone, start, goal, footprint, movingTokenId, terrainIgnored, metric, vblBlocksMove,
        timeoutMillis, maxExpandedNodes, System::nanoTime);
  }

  static Result compute(
      Zone zone,
      CellPoint start,
      CellPoint goal,
      TokenFootprint footprint,
      GUID movingTokenId,
      Set<Token.TerrainModifierOperation> terrainIgnored,
      WalkerMetric metric,
      boolean vblBlocksMove,
      long timeoutMillis,
      int maxExpandedNodes,
      LongSupplier nanoTime) {
    if (Thread.currentThread().isInterrupted()) {
      return failure(Status.CANCELLED);
    }
    if (timeoutMillis <= 0 || timeoutMillis > MAX_TIMEOUT_MILLIS
        || maxExpandedNodes <= 0 || maxExpandedNodes > MAX_EXPANDED_NODES) {
      return failure(Status.INVALID_INPUT);
    }
    var budget = new Budget(timeoutMillis, maxExpandedNodes, nanoTime);
    try {
      budget.check();
      require(start != null && goal != null && terrainIgnored != null);
      // Freeze caller-owned coordinates before validation and discard old leg costs and flags.
      var startCell = new CellPoint(start.x, start.y);
      var goalCell = new CellPoint(goal.x, goal.y);
      Set<Token.TerrainModifierOperation> ignored;
      try {
        ignored = Set.copyOf(terrainIgnored);
      } catch (NullPointerException invalidTerrainSet) {
        throw new Abort(Status.INVALID_INPUT);
      }
      budget.check();
      var sourceMasks =
          validateRequest(zone, startCell, goalCell, footprint, movingTokenId, metric,
              vblBlocksMove, budget);
      try (var walker = new AStarSquareEuclideanWalker(zone, metric, budget)) {
        var path =
            walker.calculatePreviewPath(startCell, goalCell, footprint, movingTokenId, ignored,
                vblBlocksMove, sourceMasks);
        var cells = path.stream().map(point -> new Cell(point.x, point.y)).toList();
        double distance = walker.getDistance();
        require(Double.isFinite(distance) && distance >= 0);
        budget.check();
        return new Result(Status.SUCCESS, cells, OptionalDouble.of(distance));
      }
    } catch (Abort abort) {
      return failure(abort.status);
    } catch (RuntimeException geometryError) {
      // Native geometry preparation or search can fail for malformed input. No route is usable
      // when these operations fail, even if part of the search found an apparently valid path.
      if (Thread.currentThread().isInterrupted()) {
        return failure(Status.CANCELLED);
      }
      return failure(Status.GEOMETRY_ERROR);
    }
  }

  private static Result failure(Status status) {
    return new Result(status, List.of(), OptionalDouble.empty());
  }

  private static Map<Zone.TopologyType, Area> validateRequest(
      Zone zone,
      CellPoint start,
      CellPoint goal,
      TokenFootprint footprint,
      GUID movingTokenId,
      WalkerMetric metric,
      boolean vblBlocksMove,
      Budget budget) {
    require(zone != null && footprint != null && metric != null);
    require(zone.getGrid() != null && zone.getGrid().getClass() == SquareGrid.class);
    var grid = zone.getGrid();
    require(grid.getSize() >= Grid.MIN_GRID_SIZE && grid.getSize() <= Grid.MAX_GRID_SIZE);
    require(within(grid.getOffsetX(), MAX_GRID_OFFSET) && within(grid.getOffsetY(), MAX_GRID_OFFSET));
    require(zone.getUnitsPerCell() > 0 && within(zone.getUnitsPerCell(), MAX_COST)
        && zone.getAStarRounding() != null);
    validateCell(start);
    validateCell(goal);
    validateFootprint(footprint);
    budget.check();

    if (movingTokenId != null) {
      require(zone.getToken(movingTokenId) != null);
    }

    limit(zone.getTokenCount() <= MAX_TOKENS);
    int terrainCells = 0;
    int maskSegments = 0;
    var areasByType = new EnumMap<Zone.TopologyType, List<Area>>(Zone.TopologyType.class);
    for (var type : Zone.TopologyType.values()) {
      if (!vblBlocksMove && type != Zone.TopologyType.MBL) {
        continue;
      }
      maskSegments += validateArea(zone.getMaskTopology(type), grid, budget);
      limit(maskSegments <= MAX_MASK_SEGMENTS);
      areasByType.put(type, new ArrayList<>());
    }
    for (var token : zone.getAllTokens()) {
      budget.check();
      var operation = token.getTerrainModifierOperation();
      boolean contributesTerrain = operation != Token.TerrainModifierOperation.NONE;
      boolean contributesMasks =
          !token.getId().equals(movingTokenId) && token.hasAnyMaskTopology();
      if (!contributesTerrain && !contributesMasks) {
        continue;
      }

      require(worldWithin(token.getX(), token.getY(), grid));
      var tokenFootprint = token.getFootprint(grid);
      int occupied = validateFootprint(tokenFootprint);
      var origin = grid.convert(new ZonePoint(token.getX(), token.getY()));
      validateCell(origin);
      if (contributesTerrain) {
        require(within(token.getTerrainModifier(), MAX_COST));
        if (operation == Token.TerrainModifierOperation.ADD) {
          // Bound the supported proof-of-concept costs to non-negative steps.
          require(token.getTerrainModifier() >= 0);
        }
        terrainCells += occupied;
        limit(terrainCells <= MAX_TERRAIN_CELLS);
      }
      if (contributesMasks) {
        require(token.getWidth() > 0 && token.getHeight() > 0
            && within(token.getWidth(), MAX_LOCAL_COORDINATE)
            && within(token.getHeight(), MAX_LOCAL_COORDINATE));
        require(token.getScaleX() > 0 && token.getScaleX() <= MAX_FOOTPRINT_OFFSET
            && token.getScaleY() > 0 && token.getScaleY() <= MAX_FOOTPRINT_OFFSET
            && token.getSizeScale() > 0 && token.getSizeScale() <= MAX_FOOTPRINT_OFFSET);
        require(within(token.getAnchorX(), MAX_LOCAL_COORDINATE)
            && within(token.getAnchorY(), MAX_LOCAL_COORDINATE));

        for (var type : token.getMaskTopologyTypes()) {
          maskSegments += validateArea(token.getMaskTopology(type), null, budget);
          limit(maskSegments <= MAX_MASK_SEGMENTS);
          var transformed = token.getTransformedMaskTopology(zone, type);
          // The native getter transforms the original area without changing the token.
          require(transformed != null && !transformed.isEmpty());
          validateArea(transformed, grid, budget);
          var areas = areasByType.get(type);
          if (areas != null) {
            areas.add(transformed);
          }
        }
      }
    }

    int walls = 0;
    // Bound native wall union preparation, including disabled walls and unconnected vertices.
    try (var stream = zone.getWalls().getVertices()) {
      var vertices = stream.iterator();
      while (vertices.hasNext()) {
        budget.check();
        limit(++walls <= 2 * MAX_WALLS);
        var point = vertices.next().position();
        require(worldWithin(point.getX(), point.getY(), grid));
      }
    }
    try (var stream = zone.getWalls().getWalls()) {
      var edges = stream.iterator();
      walls = 0;
      while (edges.hasNext()) {
        budget.check();
        limit(++walls <= MAX_WALLS);
        edges.next();
      }
    }
    // Match Zone.getMasks ordering: transformed token areas, in zone order, then the map area.
    // Bound the union itself before the native walker's geometry conversion. Preserve the
    // original union for checking that native precision reduction does not discard topology.
    var sourceMasks = new EnumMap<Zone.TopologyType, Area>(Zone.TopologyType.class);
    for (var entry : areasByType.entrySet()) {
      budget.check();
      var mapArea = zone.getMaskTopology(entry.getKey());
      if (mapArea != null) {
        entry.getValue().add(mapArea);
      }
      var union = GeometryUtil.union(entry.getValue());
      validateArea(union, grid, budget);
      sourceMasks.put(entry.getKey(), union);
    }
    budget.check();
    return sourceMasks;
  }

  private static boolean within(double value, double max) {
    return Double.isFinite(value) && Math.abs(value) <= max;
  }

  private static boolean worldWithin(double x, double y, Grid grid) {
    return within((x - grid.getOffsetX()) / grid.getSize(), MAX_CELL_COORDINATE)
        && within((y - grid.getOffsetY()) / grid.getSize(), MAX_CELL_COORDINATE);
  }

  private static void validateCell(CellPoint cell) {
    require(within(cell.x, MAX_CELL_COORDINATE) && within(cell.y, MAX_CELL_COORDINATE));
  }

  private static int validateFootprint(TokenFootprint footprint) {
    // Square-grid footprint offsets are relative to the origin. TokenFootprint always includes it.
    require(footprint != null && footprint.getScale() > 0
        && footprint.getScale() <= MAX_FOOTPRINT_OFFSET);
    var cells = footprint.getOccupiedCells(new CellPoint(0, 0));
    limit(cells.size() <= MAX_FOOTPRINT_CELLS);
    for (var cell : cells) {
      require(within(cell.x, MAX_FOOTPRINT_OFFSET) && within(cell.y, MAX_FOOTPRINT_OFFSET));
    }
    return cells.size();
  }

  private static int validateArea(Area area, Grid grid, Budget budget) {
    if (area == null) {
      return 0;
    }
    int count = 0;
    double[] coords = new double[6];
    var iterator = area.getPathIterator(null);
    while (!iterator.isDone()) {
      budget.check();
      limit(++count <= MAX_MASK_SEGMENTS);
      switch (iterator.currentSegment(coords)) {
        case PathIterator.SEG_MOVETO, PathIterator.SEG_LINETO -> {
          require(grid == null
              ? within(coords[0], MAX_LOCAL_COORDINATE) && within(coords[1], MAX_LOCAL_COORDINATE)
              : worldWithin(coords[0], coords[1], grid));
        }
        case PathIterator.SEG_CLOSE -> {}
        default -> throw new Abort(Status.INVALID_INPUT);
      }
      iterator.next();
    }
    return count;
  }

  private static void require(boolean condition) {
    if (!condition) {
      throw new Abort(Status.INVALID_INPUT);
    }
  }

  private static void limit(boolean condition) {
    if (!condition) {
      throw new Abort(Status.WORK_LIMIT);
    }
  }

  static final class Abort extends RuntimeException {
    final Status status;

    Abort(Status status) {
      this.status = status;
    }
  }

  static final class Budget {
    private final LongSupplier nanoTime;
    private final long startNanos;
    private final long timeoutNanos;
    private final int maxExpanded;
    private int expanded;

    Budget(long timeoutMillis, int maxExpanded, LongSupplier nanoTime) {
      this.nanoTime = nanoTime;
      this.startNanos = nanoTime.getAsLong();
      this.timeoutNanos = timeoutMillis * 1000000;
      this.maxExpanded = maxExpanded;
    }

    void check() {
      if (Thread.currentThread().isInterrupted()) {
        throw new Abort(Status.CANCELLED);
      }
      if (nanoTime.getAsLong() - startNanos >= timeoutNanos) {
        throw new Abort(Status.TIMEOUT);
      }
    }

    void expand() {
      check();
      limit(expanded < maxExpanded);
      expanded++;
    }

    void checkPreparedMasks(List<MaskTopology> masks, Map<Zone.TopologyType, Area> sourceMasks) {
      int points = 0;
      check();
      var reconstructed = new EnumMap<Zone.TopologyType, Area>(Zone.TopologyType.class);
      for (var type : sourceMasks.keySet()) {
        reconstructed.put(type, new Area());
      }
      for (var mask : masks) {
        check();
        var polygon = mask.getPolygon();
        points += polygon.getNumPoints();
        limit(points <= MAX_PREPARED_MASK_POINTS);
        if (!polygon.isValid()) {
          throw new Abort(Status.GEOMETRY_ERROR);
        }
        reconstructed.get(mask.getType()).add(toArea(polygon));
      }

      // The pinned converter can log and omit invalid or precision-collapsed polygons. For this
      // restricted synthetic input, require the converted masks to preserve the entire source
      // area exactly. A missing part of a barrier cannot produce a usable route.
      for (var entry : sourceMasks.entrySet()) {
        check();
        if (!entry.getValue().equals(reconstructed.get(entry.getKey()))) {
          throw new Abort(Status.GEOMETRY_ERROR);
        }
      }
      check();
    }

    private static Area toArea(Polygon polygon) {
      var shape = new Path2D.Double(Path2D.WIND_EVEN_ODD);
      appendRing(shape, polygon.getExteriorRing());
      for (int i = 0; i < polygon.getNumInteriorRing(); i++) {
        appendRing(shape, polygon.getInteriorRingN(i));
      }
      return new Area(shape);
    }

    private static void appendRing(Path2D.Double shape, LineString ring) {
      var coords = ring.getCoordinateSequence();
      if (coords.size() == 0) {
        return;
      }
      shape.moveTo(coords.getX(0), coords.getY(0));
      for (int i = 1; i < coords.size(); i++) {
        shape.lineTo(coords.getX(i), coords.getY(i));
      }
      shape.closePath();
    }
  }
}
