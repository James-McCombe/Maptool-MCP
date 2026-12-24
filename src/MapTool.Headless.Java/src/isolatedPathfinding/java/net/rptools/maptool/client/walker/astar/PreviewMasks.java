// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.client.walker.astar;

import static net.rptools.maptool.client.walker.astar.PathPreview.limit;
import static net.rptools.maptool.client.walker.astar.PathPreview.require;

import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Rectangle2D;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import net.rptools.lib.GeometryUtil;
import net.rptools.maptool.client.walker.WalkerMetric;
import net.rptools.maptool.model.CellPoint;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Grid;
import net.rptools.maptool.model.TokenFootprint;
import net.rptools.maptool.model.Zone;
import org.locationtech.jts.algorithm.Distance;
import org.locationtech.jts.algorithm.Orientation;
import org.locationtech.jts.algorithm.RobustLineIntersector;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.PrecisionModel;
import org.locationtech.jts.index.strtree.STRtree;

/**
 * Request-local whole-contour mask selection for an expanding native square-grid search.
 *
 * <p>Contours of each topology type are indexed together. Selection includes any contour that
 * can influence a cell within the current step bound and the transitive closure of overlapping
 * envelopes, including touching shells, holes and islands. The selected area is never clipped.
 */
final class PreviewMasks {
  private static final int MAX_SCAN_SEGMENTS = 16384;
  private static final int MAX_INDEX_PAIRS = 32768;
  private static final long MAX_CONSTRUCTION_PAIRS = 262144;
  private static final int MAX_SELECTED_SEGMENTS = PathPreview.MAX_MASK_SEGMENTS;
  // GeometryUtil reduces precision twice. Include both reductions and grazing boundary contacts.
  private static final double PADDING = 2 / GeometryUtil.getPrecisionModel().getScale();
  private static final PrecisionModel FINE_PRECISION = new PrecisionModel(1e10);

  private final Grid grid;
  private final PathPreview.Budget budget;
  private final Map<Zone.TopologyType, Group> groups = new EnumMap<>(Zone.TopologyType.class);
  private final Envelope fullEnvelope = new Envelope();
  private int scanSegmentsRemaining = MAX_SCAN_SEGMENTS;
  private int selectedSegmentsRemaining = MAX_SELECTED_SEGMENTS;
  private long indexPairsRemaining = MAX_INDEX_PAIRS;
  private long constructionPairsRemaining = MAX_CONSTRUCTION_PAIRS;
  private int previousStepLimit = -1;
  private Map<Zone.TopologyType, Area> selectedMasks;

  private PreviewMasks(Grid grid, PathPreview.Budget budget) {
    this.grid = grid;
    this.budget = budget;
  }

  static PreviewMasks validate(
      Zone zone, GUID movingTokenId, boolean vblBlocksMove, PathPreview.Budget budget) {
    var masks = new PreviewMasks(zone.getGrid(), budget);
    for (var type : Zone.TopologyType.values()) {
      if (vblBlocksMove || type == Zone.TopologyType.MBL) {
        masks.groups.put(type, masks.new Group());
      }
    }
    // Preserve Zone.getTokenMaskTopologies/getMasks ordering within each native union.
    for (var token : zone.getAllTokens()) {
      budget.check();
      if (token.getId().equals(movingTokenId) || !token.hasAnyMaskTopology()) {
        continue;
      }
      require(token.getWidth() > 0 && token.getHeight() > 0
          && PathPreview.within(token.getWidth(), PathPreview.MAX_LOCAL_COORDINATE)
          && PathPreview.within(token.getHeight(), PathPreview.MAX_LOCAL_COORDINATE));
      require(token.getScaleX() > 0 && token.getScaleX() <= PathPreview.MAX_FOOTPRINT_OFFSET
          && token.getScaleY() > 0 && token.getScaleY() <= PathPreview.MAX_FOOTPRINT_OFFSET
          && token.getSizeScale() > 0 && token.getSizeScale() <= PathPreview.MAX_FOOTPRINT_OFFSET);
      require(PathPreview.within(token.getAnchorX(), PathPreview.MAX_LOCAL_COORDINATE)
          && PathPreview.within(token.getAnchorY(), PathPreview.MAX_LOCAL_COORDINATE));

      for (var type : token.getMaskTopologyTypes()) {
        // Preserve the individual token limit and validate before native Area transformation,
        // even for omitted movement types or masks outside the current route corridor.
        var original = token.getMaskTopology(type);
        var raw = masks.checkTokenMask(original, null);
        masks.reserveConstruction(raw.segments);
        var transformed = token.getTransformedMaskTopology(zone, type);
        require(transformed != null && !transformed.isEmpty());
        var group = masks.groups.get(type);
        int transformedRings;
        if (group == null) {
          transformedRings = masks.checkTokenMask(transformed, masks.grid).rings;
        } else {
          transformedRings = group.add(transformed, MAX_SELECTED_SEGMENTS);
        }
        geometry(raw.rings == transformedRings);
      }
    }
    for (var entry : masks.groups.entrySet()) {
      budget.check();
      var mapArea = zone.getMaskTopology(entry.getKey());
      if (mapArea != null && !mapArea.isEmpty()) {
        entry.getValue().add(mapArea, MAX_SCAN_SEGMENTS);
      }
    }
    return masks;
  }

  Rectangle2D bounds() {
    if (fullEnvelope.isNull()) {
      return null;
    }
    return new Rectangle2D.Double(fullEnvelope.getMinX(), fullEnvelope.getMinY(),
        fullEnvelope.getWidth(), fullEnvelope.getHeight());
  }

  private record PathCount(int rings, int segments) {}

  private PathCount checkTokenMask(Area area, Grid coordinateGrid) {
    int rings = 0;
    int segments = 0;
    var coordinates = new double[6];
    var path = area.getPathIterator(null);
    while (!path.isDone()) {
      budget.check();
      spendScan(1);
      limit(++segments <= MAX_SELECTED_SEGMENTS, "token_mask_segments");
      switch (path.currentSegment(coordinates)) {
        case PathIterator.SEG_MOVETO:
          rings++;
          // Fall through to the coordinate check.
        case PathIterator.SEG_LINETO:
          require(coordinateGrid == null
              ? PathPreview.within(coordinates[0], PathPreview.MAX_LOCAL_COORDINATE)
                  && PathPreview.within(coordinates[1], PathPreview.MAX_LOCAL_COORDINATE)
              : PathPreview.worldWithin(coordinates[0], coordinates[1], coordinateGrid));
          break;
        case PathIterator.SEG_CLOSE:
          break;
        default:
          throw new PathPreview.Abort(PathPreview.Status.INVALID_INPUT);
      }
      path.next();
    }
    return new PathCount(rings, segments);
  }

  Map<Zone.TopologyType, Area> select(
      CellPoint start, CellPoint goal, WalkerMetric metric, int stepLimit,
      TokenFootprint footprint, PathPreview.Budget budget) {
    require(budget == this.budget && stepLimit >= previousStepLimit);
    var result = new EnumMap<Zone.TopologyType, Area>(Zone.TopologyType.class);
    boolean changed = selectedMasks == null;
    for (var entry : groups.entrySet()) {
      budget.check();
      var group = entry.getValue();
      if (previousStepLimit == -1) {
        group.initializeSeeds(start, goal, metric, footprint);
      }
      var selected = group.select(stepLimit);
      changed |= selectedMasks == null || selectedMasks.get(entry.getKey()) != selected;
      result.put(entry.getKey(), selected);
    }
    previousStepLimit = stepLimit;
    if (changed) {
      selectedMasks = result;
    }
    return selectedMasks;
  }

  /** One original native union input; keep ring order when building a selected subset. */
  private final class Input {
    final Area area;
    final List<Ring> rings = new ArrayList<>();
    final TreeSet<Integer> selected = new TreeSet<>();
    int segments;
    int selectedSegments;
    Piece cached;

    Input(Area area) {
      this.area = area;
    }

    Piece selectedArea() {
      if (selected.isEmpty()) {
        return null;
      }
      if (cached != null) {
        return cached;
      }
      if (selected.size() == rings.size()) {
        cached = new Piece(new Area(area), segments);
      } else {
        // Whole contours and the closure retain the original nonzero winding. Inputs from the
        // unselected components have disjoint padded envelopes and cannot affect this area.
        reserveConstruction(selectedSegments);
        var path = new Path2D.Double(Path2D.WIND_NON_ZERO);
        for (int index : selected) {
          budget.check();
          var points = rings.get(index).points;
          path.moveTo(points[0].x, points[0].y);
          for (int i = 1; i < points.length - 1; i++) {
            path.lineTo(points[i].x, points[i].y);
          }
          path.closePath();
        }
        var area = new Area(path);
        geometry(!area.isEmpty());
        cached = new Piece(area, PathPreview.validateArea(area, grid, budget));
      }
      return cached;
    }
  }

  private record Piece(Area area, int segments) {}
  private record Seed(Ring ring, double minimumSteps) {}

  private record Ring(Input owner, int index, Coordinate[] points, Coordinate[] fine,
                      Coordinate[] coarse, Envelope envelope, int segments) {}

  private final class Group {
    final List<Input> inputs = new ArrayList<>();
    final STRtree index = new STRtree();
    final List<Seed> seeds = new ArrayList<>();
    int nextSeed;
    boolean dirty;
    Area union = new Area();

    int add(Area area, int maxSegments) {
      var input = readInput(area, maxSegments);
      inputs.add(input);
      for (var ring : input.rings) {
        index.insert(ring.envelope, ring);
      }
      return input.rings.size();
    }

    void initializeSeeds(CellPoint start, CellPoint goal, WalkerMetric metric,
        TokenFootprint footprint) {
      var offsets = new Envelope();
      for (var cell : footprint.getOccupiedCells(new CellPoint(0, 0))) {
        budget.check();
        offsets.expandToInclude(cell.x, cell.y);
      }
      for (var input : inputs) {
        for (var ring : input.rings) {
          budget.check();
          seeds.add(new Seed(ring, minimumSteps(ring.envelope, offsets, start, goal, metric)));
        }
      }
      seeds.sort(Comparator.comparingDouble(Seed::minimumSteps));
      index.build();
      budget.check();
    }

    Area select(int stepLimit) {
      var pending = new ArrayDeque<Ring>();
      while (nextSeed < seeds.size() && seeds.get(nextSeed).minimumSteps <= stepLimit) {
        budget.check();
        include(seeds.get(nextSeed++).ring, pending);
      }
      // Each included ring gets one index query for the whole request, including later rounds.
      while (!pending.isEmpty()) {
        budget.check();
        index.query(pending.removeFirst().envelope, item -> {
          spendIndexPair();
          include((Ring) item, pending);
        });
      }
      if (dirty) {
        union = combineSelected();
        dirty = false;
      }
      return union;
    }

    private void include(Ring ring, ArrayDeque<Ring> pending) {
      var owner = ring.owner;
      if (owner.selected.add(ring.index)) {
        selectedSegmentsRemaining -= ring.segments;
        limit(selectedSegmentsRemaining >= 0, "selected_mask_segments");
        owner.selectedSegments += ring.segments;
        owner.cached = null;
        pending.addLast(ring);
        dirty = true;
      }
    }

    private Area combineSelected() {
      // Keep the original native two-by-two union tree, including placeholders for wholly omitted
      // inputs. Removing those slots could regroup overlapping selected areas. Copy a piece only
      // when it must be modified, since an input subset can be reused across rounds.
      var pieces = new ArrayList<Piece>();
      for (var input : inputs) {
        budget.check();
        pieces.add(input.selectedArea());
      }
      while (pieces.size() > 1) {
        var next = new ArrayList<Piece>();
        for (int i = 0; i < pieces.size(); i += 2) {
          budget.check();
          var left = pieces.get(i);
          var right = i + 1 < pieces.size() ? pieces.get(i + 1) : null;
          if (left == null || right == null) {
            next.add(left == null ? right : left);
            continue;
          }
          spendConstruction((long) left.segments * right.segments);
          var area = new Area(left.area);
          area.add(right.area);
          next.add(new Piece(area, PathPreview.validateArea(area, grid, budget)));
        }
        pieces = next;
      }
      return pieces.isEmpty() || pieces.getFirst() == null ? new Area() : pieces.getFirst().area;
    }
  }

  private double minimumSteps(Envelope envelope, Envelope offsets,
      CellPoint start, CellPoint goal, WalkerMetric metric) {
    // Invert the possible occupied-center offsets to find where the moving footprint's
    // origin may be when touching this envelope. The convex hull and every center-to-center
    // movement ray are covered because the continuous two-end lower-bound region is convex.
    double size = grid.getSize();
    double originX = grid.getOffsetX() + size / 2;
    double originY = grid.getOffsetY() + size / 2;
    double minX = (envelope.getMinX() - originX) / size - offsets.getMaxX();
    double maxX = (envelope.getMaxX() - originX) / size - offsets.getMinX();
    double minY = (envelope.getMinY() - originY) / size - offsets.getMaxY();
    double maxY = (envelope.getMaxY() - originY) / size - offsets.getMinY();
    double x = axisSteps(start.x, goal.x, minX, maxX);
    double y = axisSteps(start.y, goal.y, minY, maxY);
    if (metric == WalkerMetric.NO_DIAGONALS) {
      return x + y;
    }
    // In rotated coordinates the Chebyshev distance equals half the Manhattan distance.
    // The enclosing rotated rectangle gives a conservative independent-axis lower bound.
    double u = axisSteps((double) start.x + start.y, (double) goal.x + goal.y,
        minX + minY, maxX + maxY);
    double v = axisSteps((double) start.x - start.y, (double) goal.x - goal.y,
        minX - maxY, maxX - minY);
    return Math.max(Math.max(x, y), (u + v) / 2);
  }

  private static double axisSteps(double start, double goal, double min, double max) {
    double gap = Math.max(0, Math.max(min - Math.max(start, goal), Math.min(start, goal) - max));
    return Math.abs(start - goal) + 2 * gap;
  }

  private Input readInput(Area area, int maxSegments) {
    var input = new Input(area);
    List<Coordinate> points = null;
    var coordinates = new double[6];
    var path = area.getPathIterator(null);
    int ringSegments = 0;
    while (!path.isDone()) {
      budget.check();
      spendScan(1);
      limit(++input.segments <= maxSegments, "input_mask_segments");
      ringSegments++;
      switch (path.currentSegment(coordinates)) {
        case PathIterator.SEG_MOVETO -> {
          geometry(points == null);
          points = new ArrayList<>();
          points.add(point(coordinates));
        }
        case PathIterator.SEG_LINETO -> {
          geometry(points != null);
          points.add(point(coordinates));
        }
        case PathIterator.SEG_CLOSE -> {
          geometry(points != null);
          input.rings.add(readRing(input, points, ringSegments));
          points = null;
          ringSegments = 0;
        }
        default -> throw new PathPreview.Abort(PathPreview.Status.INVALID_INPUT);
      }
      path.next();
    }
    geometry(points == null && !input.rings.isEmpty());
    validateInterRingPrecision(input.rings, true);
    validateInterRingPrecision(input.rings, false);
    return input;
  }

  private Ring readRing(Input owner, List<Coordinate> points, int segments) {
    if (points.size() > 1 && points.getFirst().equals2D(points.getLast())) {
      points.removeLast();
    }
    geometry(points.size() >= 3 && new HashSet<>(points).size() == points.size());
    points.add(points.getFirst());
    var original = points.toArray(Coordinate[]::new);
    var envelope = new Envelope();
    for (var point : original) {
      envelope.expandToInclude(point);
    }
    fullEnvelope.expandToInclude(envelope);
    envelope.expandBy(PADDING);
    validateRing(original, original);
    var fine = rounded(original, FINE_PRECISION);
    validateRing(original, fine);
    var coarse = rounded(fine, GeometryUtil.getPrecisionModel());
    validateRing(fine, coarse);
    return new Ring(owner, owner.rings.size(), original, fine, coarse, envelope, segments);
  }

  private record Edge(int index, Coordinate start, Coordinate end) {}

  private record PrecisionEdge(int index, int ring, int ringIndex, int ringSize,
                               Coordinate start, Coordinate end,
                               Coordinate roundedStart, Coordinate roundedEnd) {
    boolean moved() {
      return !start.equals2D(roundedStart) || !end.equals2D(roundedEnd);
    }

    Envelope sweptEnvelope(boolean coarseStep) {
      var envelope = new Envelope(start, end);
      envelope.expandToInclude(roundedStart);
      envelope.expandToInclude(roundedEnd);
      if (coarseStep) {
        envelope.expandBy(PADDING);
      }
      return envelope;
    }
  }

  private static Coordinate[] rounded(Coordinate[] points, PrecisionModel precision) {
    var result = new Coordinate[points.length];
    for (int i = 0; i < points.length; i++) {
      result[i] = points[i].copy();
      precision.makePrecise(result[i]);
      geometry(Double.isFinite(result[i].x) && Double.isFinite(result[i].y));
    }
    return result;
  }

  private void validateRing(Coordinate[] before, Coordinate[] after) {
    int n = after.length - 1;
    geometry(org.locationtech.jts.algorithm.Area.ofRing(after) > 0
        && Orientation.isCCW(before) == Orientation.isCCW(after));
    if (Arrays.equals(before, after)) {
      // The source AWT Area supplies normalized straight contours.
      return;
    }
    geometry(new HashSet<>(Arrays.asList(after).subList(0, n)).size() == n);
    var index = new STRtree();
    var edges = new ArrayList<Edge>(n);
    for (int i = 0; i < n; i++) {
      budget.check();
      var edge = new Edge(i, after[i], after[i + 1]);
      edges.add(edge);
      index.insert(new Envelope(edge.start, edge.end), edge);
    }
    var intersection = new RobustLineIntersector();
    for (var edge : edges) {
      budget.check();
      index.query(new Envelope(edge.start, edge.end), item -> {
        var other = (Edge) item;
        if (other.index <= edge.index) {
          return;
        }
        boolean adjacent = other.index == edge.index + 1
            || edge.index == 0 && other.index == n - 1;
        if (!adjacent) {
          spendIndexPair();
        }
        intersection.computeIntersection(edge.start, edge.end, other.start, other.end);
        geometry(adjacent ? intersection.getIntersectionNum() == 1 : !intersection.hasIntersection());
      });
    }
  }

  private void validateInterRingPrecision(List<Ring> rings, boolean fineStep) {
    if (rings.size() < 2) {
      return;
    }
    boolean independentShells = rings.stream().noneMatch(ring -> Orientation.isCCW(ring.fine));
    var edges = new ArrayList<PrecisionEdge>();
    for (int ringIndex = 0; ringIndex < rings.size(); ringIndex++) {
      budget.check();
      var ring = rings.get(ringIndex);
      var before = fineStep ? ring.points : ring.fine;
      var after = fineStep ? ring.fine : ring.coarse;
      for (int i = 0; i < before.length - 1; i++) {
        edges.add(new PrecisionEdge(edges.size(), ringIndex, i, before.length - 1,
            before[i], before[i + 1], after[i], after[i + 1]));
      }
    }
    if (fineStep && edges.stream().noneMatch(PrecisionEdge::moved)) {
      return;
    }
    // A noncollapsed ring can become coincident with a different ring after rounding.
    // Test overlapping swept envelopes so new contacts and nesting changes are visible.
    var index = new STRtree();
    for (var edge : edges) {
      budget.check();
      index.insert(edge.sweptEnvelope(!fineStep), edge);
    }
    var intersection = new RobustLineIntersector();
    for (var edge : edges) {
      budget.check();
      if (fineStep && !edge.moved()) {
        continue;
      }
      index.query(edge.sweptEnvelope(!fineStep), item -> {
        var other = (PrecisionEdge) item;
        if (other.index == edge.index || (!fineStep || other.moved()) && other.index < edge.index) {
          return;
        }
        if (other.ring == edge.ring) {
          int gap = Math.abs(edge.ringIndex - other.ringIndex);
          if (gap != 1 && gap != edge.ringSize - 1) {
            spendIndexPair();
          }
          return;
        }
        spendIndexPair();
        // AWT may retain a horizontal seam between two independent, stationary shells.
        if (independentShells && unchangedHorizontalSeam(rings, edge, other)) {
          return;
        }
        int before = pointContact(intersection, edge.start, edge.end, other.start, other.end);
        int after = pointContact(intersection, edge.roundedStart, edge.roundedEnd,
            other.roundedStart, other.roundedEnd);
        geometry(before == after && !sideChanged(edge, other) && !sideChanged(other, edge));
        if (!fineStep && after == 0) {
          geometry(Distance.segmentToSegment(edge.roundedStart, edge.roundedEnd,
              other.roundedStart, other.roundedEnd) > PADDING);
        }
      });
    }
  }

  private static boolean unchangedHorizontalSeam(
      List<Ring> rings, PrecisionEdge edge, PrecisionEdge other) {
    double y = edge.start.y;
    if (edge.end.y != y || other.start.y != y || other.end.y != y) {
      return false;
    }
    double overlapStart = Math.max(
        Math.min(edge.start.x, edge.end.x), Math.min(other.start.x, other.end.x));
    double overlapEnd = Math.min(
        Math.max(edge.start.x, edge.end.x), Math.max(other.start.x, other.end.x));
    return overlapStart < overlapEnd && stationary(rings.get(edge.ring), edge.ringIndex)
        && stationary(rings.get(other.ring), other.ringIndex);
  }

  private static boolean stationary(Ring ring, int index) {
    for (int i = index; i <= index + 1; i++) {
      if (!ring.points[i].equals2D(ring.fine[i]) || !ring.points[i].equals2D(ring.coarse[i])) {
        return false;
      }
    }
    return true;
  }

  private static int pointContact(
      RobustLineIntersector intersection, Coordinate a, Coordinate b, Coordinate c, Coordinate d) {
    intersection.computeIntersection(a, b, c, d);
    if (!intersection.hasIntersection()) {
      return 0;
    }
    // Preserve a single contact at the same corresponding vertices, including a T contact.
    geometry(intersection.getIntersectionNum() == 1 && !intersection.isProper());
    var point = intersection.getIntersection(0);
    int contact = 0;
    if (point.equals2D(a)) contact |= 1;
    if (point.equals2D(b)) contact |= 2;
    if (point.equals2D(c)) contact |= 4;
    if (point.equals2D(d)) contact |= 8;
    geometry(contact != 0);
    return contact;
  }

  private static boolean sideChanged(PrecisionEdge edge, PrecisionEdge other) {
    return Orientation.index(edge.start, edge.end, other.start)
        * Orientation.index(edge.roundedStart, edge.roundedEnd, other.roundedStart) < 0
        || Orientation.index(edge.start, edge.end, other.end)
        * Orientation.index(edge.roundedStart, edge.roundedEnd, other.roundedEnd) < 0;
  }

  private Coordinate point(double[] coordinates) {
    require(PathPreview.worldWithin(coordinates[0], coordinates[1], grid));
    return new Coordinate(coordinates[0], coordinates[1]);
  }

  private static void geometry(boolean valid) {
    if (!valid) {
      throw new PathPreview.Abort(PathPreview.Status.GEOMETRY_ERROR);
    }
  }

  private void spendScan(int segments) {
    scanSegmentsRemaining -= segments;
    limit(scanSegmentsRemaining >= 0, "mask_scan_segments");
  }

  private void spendIndexPair() {
    budget.check();
    limit(--indexPairsRemaining >= 0, "mask_index_pairs");
  }

  private void reserveConstruction(int segments) {
    spendConstruction((long) segments * (segments - 1) / 2);
  }

  private void spendConstruction(long pairs) {
    constructionPairsRemaining -= pairs;
    limit(constructionPairsRemaining >= 0, "mask_construction_pairs");
    budget.check();
  }
}
