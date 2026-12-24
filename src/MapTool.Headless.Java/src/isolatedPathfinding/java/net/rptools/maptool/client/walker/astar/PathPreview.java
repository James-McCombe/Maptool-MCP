// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.client.walker.astar;

import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Rectangle2D;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.function.LongSupplier;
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
 * geometry operations cannot be interrupted by these checks. This detached implementation
 * restricts the amount and extent of geometry before such operations.
 */
public final class PathPreview {
  static final long MAX_TIMEOUT_MILLIS = 5000;
  static final int MAX_EXPANDED_NODES = 20000;
  static final int DEFAULT_INITIAL_SEARCH_SQUARES = 25;
  private static final int SEARCH_INCREMENT = 5;
  static final int MAX_CELL_COORDINATE = 2048;
  private static final int MAX_GRID_OFFSET = 100000;
  static final int MAX_FOOTPRINT_OFFSET = 16;
  private static final int MAX_FOOTPRINT_CELLS = 64;
  private static final int MAX_TOKENS = 128;
  private static final int MAX_TERRAIN_CELLS = 1024;
  private static final int MAX_WALLS = 128;
  static final int MAX_MASK_SEGMENTS = 512;
  private static final int MAX_PREPARED_MASK_POINTS = 2048;
  private static final double MAX_COST = 10000;
  static final double MAX_LOCAL_COORDINATE = 1000000;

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
        timeoutMillis, maxExpandedNodes, DEFAULT_INITIAL_SEARCH_SQUARES);
  }

  /**
   * Start with the requested geometric step window, raised if necessary to reach the goal.
   * A window may grow during a search; the same total work limits apply throughout.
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
      int maxExpandedNodes,
      int initialSearchSquares) {
    return compute(
        zone, start, goal, footprint, movingTokenId, terrainIgnored, metric, vblBlocksMove,
        timeoutMillis, maxExpandedNodes, initialSearchSquares, System::nanoTime, squares -> {});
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
    return compute(
        zone, start, goal, footprint, movingTokenId, terrainIgnored, metric, vblBlocksMove,
        timeoutMillis, maxExpandedNodes, DEFAULT_INITIAL_SEARCH_SQUARES, nanoTime, squares -> {});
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
      int initialSearchSquares,
      LongSupplier nanoTime,
      IntConsumer attemptStarted) {
    if (Thread.currentThread().isInterrupted()) {
      return failure(Status.CANCELLED);
    }
    if (timeoutMillis <= 0 || timeoutMillis > MAX_TIMEOUT_MILLIS
        || maxExpandedNodes <= 0 || maxExpandedNodes > MAX_EXPANDED_NODES
        || initialSearchSquares <= 0) {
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
      var validated =
          validateRequest(zone, startCell, goalCell, footprint, movingTokenId, metric, budget);
      var movingFootprint = validated.movingFootprint();
      var masks = PreviewMasks.validate(zone, movingTokenId, vblBlocksMove, budget);
      int searchSquares =
          Math.max(initialSearchSquares, SearchWindow.steps(startCell, goalCell, metric));
      try (var walker =
          new PreviewAStarSquareEuclideanWalker(zone, metric, budget, validated.terrainCells())) {
        while (true) {
          budget.checkExpansion();
          attemptStarted.accept(searchSquares);
          budget.check();
          var window = new SearchWindow(startCell, goalCell, metric, searchSquares);
          var sourceMasks = masks.select(startCell, goalCell, metric, searchSquares, movingFootprint, budget);
          try {
            var path =
                walker.calculatePreviewPath(
                    startCell, goalCell, movingFootprint, ignored, sourceMasks, masks.bounds(), window);
            double rawCost = path.getLast().distanceTraveled;
            double distance = walker.getDistance();
            require(Double.isFinite(rawCost) && rawCost >= 0
                && Double.isFinite(distance) && distance >= 0);
            budget.check();

            // A route leaving this window needs strictly more than searchSquares steps.
            // Only rely on that lower bound if all applicable native step costs are at least one.
            if (walker.previewCoveredDomain()
                || rawCost == 0
                || (rawCost <= searchSquares && !walker.previewHasDiscountedTerrain())) {
              var cells = path.stream().map(point -> new Cell(point.x, point.y)).toList();
              budget.check();
              return new Result(Status.SUCCESS, cells, OptionalDouble.of(distance));
            }
          } catch (Abort abort) {
            // If any reachable edge was excluded by the window, the native search may still
            // find a detour after widening it. All other failure outcomes are terminal.
            if (abort.status != Status.EXHAUSTED || !walker.previewClippedNeighbor()) {
              throw abort;
            }
          }
          // A retry is only possible while the window excludes part of the finite native envelope.
          budget.check();
          searchSquares += SEARCH_INCREMENT;
        }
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

  record ValidatedRequest(
      TokenFootprint movingFootprint, Map<GUID, Set<CellPoint>> terrainCells) {}

  static ValidatedRequest validateRequest(
      Zone zone,
      CellPoint start,
      CellPoint goal,
      TokenFootprint footprint,
      GUID movingTokenId,
      WalkerMetric metric,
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
    var verifiedFootprint = new VerifiedFootprint(footprint, budget);
    // Even when start and goal coincide, reject a footprint whose anchor changes its offsets.
    verifiedFootprint.getOccupiedCells(start);
    budget.check();

    if (movingTokenId != null) {
      require(zone.getToken(movingTokenId) != null);
    }

    limit(zone.getTokenCount() <= MAX_TOKENS, "tokens");
    int terrainCells = 0;
    var validatedTerrainCells = new HashMap<GUID, Set<CellPoint>>();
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
      var tokenFootprint = new VerifiedFootprint(token.getFootprint(grid), budget);
      var origin = grid.convert(new ZonePoint(token.getX(), token.getY()));
      validateCell(origin);
      if (contributesTerrain) {
        require(within(token.getTerrainModifier(), MAX_COST));
        if (operation == Token.TerrainModifierOperation.ADD) {
          // Bound the supported proof-of-concept costs to non-negative steps.
          require(token.getTerrainModifier() >= 0);
        }
        var occupied = tokenFootprint.verifyActual(origin, token.getOccupiedCells(grid));
        terrainCells += occupied.size();
        limit(terrainCells <= MAX_TERRAIN_CELLS, "terrain_cells");
        validatedTerrainCells.put(token.getId(), occupied);
      } else {
        // Native token mask transforms use the footprint bounds at the actual token origin.
        tokenFootprint.getOccupiedCells(origin);
      }
    }

    int walls = 0;
    // Bound native wall union preparation, including disabled walls and unconnected vertices.
    try (var stream = zone.getWalls().getVertices()) {
      var vertices = stream.iterator();
      while (vertices.hasNext()) {
        budget.check();
        limit(++walls <= 2 * MAX_WALLS, "wall_vertices");
        var point = vertices.next().position();
        require(worldWithin(point.getX(), point.getY(), grid));
      }
    }
    try (var stream = zone.getWalls().getWalls()) {
      var edges = stream.iterator();
      walls = 0;
      while (edges.hasNext()) {
        budget.check();
        limit(++walls <= MAX_WALLS, "walls");
        edges.next();
      }
    }
    budget.check();
    return new ValidatedRequest(verifiedFootprint, validatedTerrainCells);
  }

  /**
   * Geometric lower bound on the number of native moves needed to visit a cell en route to
   * the goal. Only NO_DIAGONALS has four neighbors in the pinned walker.
   */
  record SearchWindow(CellPoint start, CellPoint goal, WalkerMetric metric, int searchSquares) {
    static int steps(CellPoint first, CellPoint second, WalkerMetric metric) {
      int dx = Math.abs(first.x - second.x);
      int dy = Math.abs(first.y - second.y);
      return metric == WalkerMetric.NO_DIAGONALS ? dx + dy : Math.max(dx, dy);
    }

    boolean contains(CellPoint cell) {
      return steps(start, cell, metric) + steps(cell, goal, metric) <= searchSquares;
    }

    boolean covers(Rectangle2D nativeBounds, Grid grid) {
      // Native A* checks the parent cell for intersection with its bounds and may advance one
      // further cell. Include that last ring. The sum of two grid distances is convex, so
      // checking all four corners encloses every possible candidate in the native rectangle.
      int minX = (int) Math.floor((nativeBounds.getMinX() - grid.getOffsetX()) / grid.getSize()) - 1;
      int minY = (int) Math.floor((nativeBounds.getMinY() - grid.getOffsetY()) / grid.getSize()) - 1;
      int maxX = (int) Math.ceil((nativeBounds.getMaxX() - grid.getOffsetX()) / grid.getSize());
      int maxY = (int) Math.ceil((nativeBounds.getMaxY() - grid.getOffsetY()) / grid.getSize());
      return contains(new CellPoint(minX, minY)) && contains(new CellPoint(minX, maxY))
          && contains(new CellPoint(maxX, minY)) && contains(new CellPoint(maxX, maxY));
    }
  }

  static boolean within(double value, double max) {
    return Double.isFinite(value) && Math.abs(value) <= max;
  }

  static boolean worldWithin(double x, double y, Grid grid) {
    return within((x - grid.getOffsetX()) / grid.getSize(), MAX_CELL_COORDINATE)
        && within((y - grid.getOffsetY()) / grid.getSize(), MAX_CELL_COORDINATE);
  }

  private static void validateCell(CellPoint cell) {
    require(within(cell.x, MAX_CELL_COORDINATE) && within(cell.y, MAX_CELL_COORDINATE));
  }

  /**
   * The square search window is based on fixed occupied-cell offsets. Native footprints may
   * apply arbitrary position-dependent translators. Check every actual set the detached walker
   * and mask selector use against the offsets captured at the origin.
   */
  private static final class VerifiedFootprint extends TokenFootprint {
    private final TokenFootprint original;
    private final Budget budget;
    private final Set<CellPoint> offsets;

    VerifiedFootprint(TokenFootprint footprint, Budget budget) {
      require(footprint != null && footprint.getScale() > 0
          && footprint.getScale() <= MAX_FOOTPRINT_OFFSET);
      this.original = footprint;
      this.budget = budget;
      var origin = new CellPoint(0, 0);
      var cells = original.getOccupiedCells(origin);
      budget.check();
      require(origin.x == 0 && origin.y == 0 && cells != null);
      limit(cells.size() <= MAX_FOOTPRINT_CELLS, "footprint_cells");
      var captured = new HashSet<CellPoint>();
      for (var cell : cells) {
        require(cell != null && within(cell.x, MAX_FOOTPRINT_OFFSET)
            && within(cell.y, MAX_FOOTPRINT_OFFSET));
        captured.add(new CellPoint(cell.x, cell.y));
      }
      require(captured.size() == cells.size() && captured.contains(new CellPoint(0, 0)));
      this.offsets = Set.copyOf(captured);
    }

    @Override
    public Set<CellPoint> getOccupiedCells(CellPoint anchor) {
      budget.check();
      // Some native calls pass an A* node's position directly. Do not expose that mutable
      // point to arbitrary translators, but preserve the values they would otherwise receive.
      var input = new CellPoint(anchor.x, anchor.y, anchor.distanceTraveled,
          anchor.distanceTraveledWithoutTerrain);
      input.setAStarCanceled(anchor.isAStarCanceled());
      var actual = original.getOccupiedCells(input);
      budget.check();
      require(input.x == anchor.x && input.y == anchor.y);
      return verifyActual(anchor, actual);
    }

    Set<CellPoint> verifyActual(CellPoint anchor, Set<CellPoint> cells) {
      budget.check();
      require(cells != null && cells.size() == offsets.size());
      var verified = new HashSet<CellPoint>();
      for (var cell : cells) {
        require(cell != null);
        long xOffset = (long) cell.x - anchor.x;
        long yOffset = (long) cell.y - anchor.y;
        require(within(xOffset, MAX_FOOTPRINT_OFFSET) && within(yOffset, MAX_FOOTPRINT_OFFSET)
            && offsets.contains(new CellPoint((int) xOffset, (int) yOffset)));
        verified.add(new CellPoint(cell.x, cell.y));
      }
      require(verified.size() == offsets.size());
      return verified;
    }
  }

  static int validateArea(Area area, Grid grid, Budget budget) {
    if (area == null) {
      return 0;
    }
    int count = 0;
    double[] coords = new double[6];
    var iterator = area.getPathIterator(null);
    while (!iterator.isDone()) {
      budget.check();
      limit(++count <= MAX_MASK_SEGMENTS, "prepared_area_segments");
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

  static void require(boolean condition) {
    if (!condition) {
      throw new Abort(Status.INVALID_INPUT);
    }
  }

  static void limit(boolean condition) {
    if (!condition) {
      throw new Abort(Status.WORK_LIMIT);
    }
  }

  static void limit(boolean condition, String resource) {
    if (!condition) throw new Abort(Status.WORK_LIMIT, resource);
  }

  static final class Abort extends RuntimeException {
    final Status status;
    final String resource;

    Abort(Status status) {
      this(status, null);
    }

    Abort(Status status, String resource) {
      this.status = status;
      this.resource = resource;
    }
  }

  static final class Budget {
    private final LongSupplier nanoTime;
    private final long startNanos;
    private final long timeoutNanos;
    private final int maxExpanded;
    private int expanded;
    private int preparedMaskPointsRemaining = MAX_PREPARED_MASK_POINTS;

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

    void checkExpansion() {
      check();
      limit(expanded < maxExpanded, "expanded_nodes");
    }

    void expand() {
      checkExpansion();
      expanded++;
    }

    int expandedNodes() {
      return expanded;
    }

    void checkPreparedMasks(List<MaskTopology> masks, Map<Zone.TopologyType, Area> sourceMasks) {
      check();
      var reconstructed = new EnumMap<Zone.TopologyType, Area>(Zone.TopologyType.class);
      for (var type : sourceMasks.keySet()) {
        reconstructed.put(type, new Area());
      }
      for (var mask : masks) {
        check();
        var polygon = mask.getPolygon();
        int points = polygon.getNumPoints();
        limit(points <= preparedMaskPointsRemaining, "prepared_mask_points");
        preparedMaskPointsRemaining -= points;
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
