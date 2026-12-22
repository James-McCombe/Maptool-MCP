// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.Shape;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.math.BigDecimal;
import java.util.*;
import java.util.function.Function;
import java.util.function.IntConsumer;
import net.rptools.lib.GeometryUtil;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import org.locationtech.jts.algorithm.Distance;
import org.locationtech.jts.algorithm.Orientation;
import org.locationtech.jts.algorithm.RobustLineIntersector;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.PrecisionModel;
import org.locationtech.jts.index.strtree.STRtree;

/** Bounded whole-contour selection for retrying a native mask query. */
final class NativeMaskSelection {
    // Account for both precision reductions in GeometryUtil.toJtsPolygons, including
    // rounding close to a query boundary. Inclusive envelopes also retain grazing contacts.
    private static final double PADDING = 2 / GeometryUtil.getPrecisionModel().getScale();
    private static final PrecisionModel FINE_PRECISION = new PrecisionModel(1 / NativeTopology.NATIVE_FLATNESS);

    record SelectedInput(Shape shape, boolean token, int rings, IntConsumer verifyReducedCount) {
        void validateRingCount(int actual) {
            if (actual == rings) return;
            if (actual <= 0 || actual >= rings || verifyReducedCount == null)
                throw new NativeTopology.InvalidGeometry();
            verifyReducedCount.accept(actual);
        }
    }
    private record Ring(Coordinate[] points, Coordinate[] fine, Coordinate[] coarse, Envelope envelope) {}
    private record Input(Zone.TopologyType type, Area area, boolean token, List<Ring> rings) {}
    private record Edge(int index, Coordinate start, Coordinate end) {}
    private record BoundaryEnd(Coordinate other, int sign) {}
    private record PrecisionEdge(int index, int ring, int ringIndex, int ringSize,
                                 Coordinate start, Coordinate end, Coordinate roundedStart, Coordinate roundedEnd) {
        boolean moved() { return !start.equals2D(roundedStart) || !end.equals2D(roundedEnd); }

        Envelope sweptEnvelope(boolean coarseStep) {
            var envelope = new Envelope(start, end);
            envelope.expandToInclude(roundedStart);
            envelope.expandToInclude(roundedEnd);
            if (coarseStep) envelope.expandBy(PADDING);
            return envelope;
        }
    }

    private int segmentsRemaining = NativeTopology.MAX_PATH_SEGMENTS;
    private long pairsRemaining = NativeTopology.MAX_UNION_PAIRS;

    private NativeMaskSelection() {}

    static Map<Zone.TopologyType, List<SelectedInput>> select(Zone zone, List<Token> tokens, Token actor,
                                                             Envelope query, boolean crossType) {
        return new NativeMaskSelection().selectInputs(zone, tokens, actor, padded(query), crossType);
    }

    private Map<Zone.TopologyType, List<SelectedInput>> selectInputs(Zone zone, List<Token> tokens, Token actor,
                                                                    Envelope query, boolean crossType) {
        var inputs = new ArrayList<Input>();
        for (var type : Zone.TopologyType.values()) {
            var map = zone.getMaskTopology(type);
            if (map != null && !map.isEmpty()) inputs.add(new Input(type, map, false, readRings(map)));
            for (var token : tokens) {
                if (token == actor) continue;
                var original = token.getMaskTopology(type);
                if (original == null || original.isEmpty()) continue;
                // Validate the whole original mask and bound the native Area construction
                // before its transform, including masks located outside the query.
                var originalRings = readRings(original);
                reserveConstruction(originalRings);
                var transformed = NativeTopology.transformMask(zone, token, type);
                var transformedRings = readRings(transformed);
                if (transformedRings.size() != originalRings.size()) throw new NativeTopology.InvalidGeometry();
                inputs.add(new Input(type, transformed, true, transformedRings));
            }
        }

        var selected = Collections.newSetFromMap(new IdentityHashMap<Ring, Boolean>());
        if (crossType) {
            selectGroup(inputs, query, selected);
        } else {
            for (var type : Zone.TopologyType.values())
                selectGroup(inputs.stream().filter(input -> input.type() == type).toList(), query, selected);
        }

        var inputCounts = new EnumMap<Zone.TopologyType, Integer>(Zone.TopologyType.class);
        for (var input : inputs) inputCounts.merge(input.type(), 1, Integer::sum);
        var result = new EnumMap<Zone.TopologyType, List<SelectedInput>>(Zone.TopologyType.class);
        for (var input : inputs) {
            var rings = input.rings().stream().filter(selected::contains).toList();
            if (rings.isEmpty()) continue;
            Shape shape = input.area();
            IntConsumer verifyReducedCount = null;
            if (rings.size() != input.rings().size()) {
                // The envelope closure retains all enclosing, contained and touching
                // rings together. Preserve the original non-zero winding without clipping.
                reserveConstruction(rings);
                var path = new Path2D.Double(Path2D.WIND_NON_ZERO);
                for (var ring : rings) {
                    var points = ring.points();
                    path.moveTo(points[0].x, points[0].y);
                    for (int i = 1; i < points.length - 1; i++) path.lineTo(points[i].x, points[i].y);
                    path.closePath();
                }
                if (inputCounts.get(input.type()) == 1) {
                    // GeometryUtil's singleton union only clones an Area. Avoid
                    // renormalizing this subset: AWT may merge contours along an
                    // internal seam that its full-area traversal originally retained.
                    shape = path;
                } else {
                    var area = new Area(path);
                    if (area.isEmpty()) throw new NativeTopology.InvalidGeometry();
                    // The ordinary retry budget will count the reconstructed
                    // shape. Only read it again against selection's allowances
                    // when there is a reduction in ring count to prove safe.
                    verifyReducedCount = actual -> proveMerge(rings, area, actual);
                    shape = area;
                }
            }
            result.computeIfAbsent(input.type(), ignored -> new ArrayList<>())
                    .add(new SelectedInput(shape, input.token(), rings.size(), verifyReducedCount));
        }
        return result;
    }

    private void selectGroup(List<Input> inputs, Envelope query, Set<Ring> selected) {
        var index = new STRtree();
        for (var input : inputs)
            for (var ring : input.rings()) index.insert(ring.envelope(), ring);
        var pending = new ArrayDeque<Ring>();
        // A connected component of overlapping envelopes is inseparable for this
        // conservative retry, even when only one of its contours touches the query.
        org.locationtech.jts.index.ItemVisitor visit = item -> {
            spendPairs(1);
            var ring = (Ring) item;
            if (selected.add(ring)) pending.addLast(ring);
        };
        index.query(query, visit);
        while (!pending.isEmpty()) index.query(pending.removeFirst().envelope(), visit);
    }

    private List<Ring> readRings(Area area) {
        var rings = new ArrayList<Ring>();
        List<Coordinate> points = null;
        var coordinates = new double[6];
        var path = area.getPathIterator(null);
        while (!path.isDone()) {
            if (--segmentsRemaining < 0) throw new NativeTopology.InvalidGeometry();
            switch (path.currentSegment(coordinates)) {
                case PathIterator.SEG_MOVETO -> {
                    if (points != null) throw new NativeTopology.InvalidGeometry();
                    points = new ArrayList<>();
                    points.add(point(coordinates));
                }
                case PathIterator.SEG_LINETO -> {
                    if (points == null) throw new NativeTopology.InvalidGeometry();
                    points.add(point(coordinates));
                }
                case PathIterator.SEG_CLOSE -> {
                    if (points == null) throw new NativeTopology.InvalidGeometry();
                    rings.add(readRing(points));
                    points = null;
                }
                default -> throw new NativeTopology.InvalidGeometry(); // No curved fallback.
            }
            path.next();
        }
        if (points != null || rings.isEmpty()) throw new NativeTopology.InvalidGeometry();
        validateInterRingPrecision(rings, true);
        validateInterRingPrecision(rings, false);
        return rings;
    }

    private void proveMerge(List<Ring> original, Area area, int expectedCount) {
        var rebuilt = readRings(area);
        if (rebuilt.size() != expectedCount) throw new NativeTopology.InvalidGeometry();
        // AWT can erase stationary horizontal seams between independent shells.
        // A change in ring count is safe only if the oriented boundary still
        // describes exactly the same coverage at each native precision. Shells
        // with holes require native hole assignment, so decline them here.
        if (original.stream().anyMatch(ring -> Orientation.isCCW(ring.points()))
                || rebuilt.stream().anyMatch(ring -> Orientation.isCCW(ring.points())))
            throw new NativeTopology.InvalidGeometry();
        proveBoundary(original, rebuilt, Ring::points);
        proveBoundary(original, rebuilt, Ring::fine);
        proveBoundary(original, rebuilt, Ring::coarse);
    }

    private void proveBoundary(List<Ring> original, List<Ring> rebuilt, Function<Ring, Coordinate[]> coordinates) {
        // A directed segment contributes +1 at its start and -1 at its end
        // along its supporting line. Opposite contributions cancel at a seam,
        // or where collinear segments join. Subtracting the rebuilt boundary
        // must cancel every endpoint on every line. Since the segments are
        // bounded, this proves equality of the signed winding boundaries.
        var ends = new HashMap<Coordinate, List<BoundaryEnd>>();
        for (var ring : original) addBoundary(ends, coordinates.apply(ring), 1);
        for (var ring : rebuilt) addBoundary(ends, coordinates.apply(ring), -1);
        if (!ends.isEmpty()) throw new NativeTopology.InvalidGeometry();
    }

    private void addBoundary(Map<Coordinate, List<BoundaryEnd>> ends, Coordinate[] ring, int sign) {
        for (int i = 0; i < ring.length - 1; i++) {
            addBoundaryEnd(ends, ring[i], ring[i + 1], sign);
            addBoundaryEnd(ends, ring[i + 1], ring[i], -sign);
        }
    }

    private void addBoundaryEnd(Map<Coordinate, List<BoundaryEnd>> ends, Coordinate vertex, Coordinate other, int sign) {
        // Normalize signed zero so coincident points always use the same key.
        var key = new Coordinate(vertex.x == 0 ? 0 : vertex.x, vertex.y == 0 ? 0 : vertex.y);
        var remaining = ends.computeIfAbsent(key, ignored -> new ArrayList<>());
        for (int i = 0; i < remaining.size(); i++) {
            spendPairs(1);
            var candidate = remaining.get(i);
            if (candidate.sign() != sign && collinear(vertex, other, candidate.other())) {
                remaining.remove(i);
                if (remaining.isEmpty()) ends.remove(key);
                return;
            }
        }
        remaining.add(new BoundaryEnd(other, sign));
    }

    private static boolean collinear(Coordinate vertex, Coordinate a, Coordinate b) {
        // Exact endpoint identity and axis-aligned edges are the ordinary seam
        // cases. For diagonal edges, compare determinants using the exact
        // binary coordinates, without epsilon or floating-point cancellation.
        if (a.equals2D(b)) return true;
        if (a.x == vertex.x) return b.x == vertex.x;
        if (a.y == vertex.y) return b.y == vertex.y;
        var x = new BigDecimal(vertex.x);
        var y = new BigDecimal(vertex.y);
        var ax = new BigDecimal(a.x).subtract(x);
        var ay = new BigDecimal(a.y).subtract(y);
        var bx = new BigDecimal(b.x).subtract(x);
        var by = new BigDecimal(b.y).subtract(y);
        return ax.multiply(by).compareTo(ay.multiply(bx)) == 0;
    }

    private Ring readRing(List<Coordinate> points) {
        if (points.size() > 1 && points.getFirst().equals2D(points.getLast())) points.removeLast();
        if (points.size() < 3 || new HashSet<>(points).size() != points.size())
            throw new NativeTopology.InvalidGeometry();
        points.add(points.getFirst());
        var original = points.toArray(Coordinate[]::new);
        var envelope = new Envelope();
        for (var point : original) envelope.expandToInclude(point);
        // Area supplies normalized linear contours. Independently reject collapse,
        // repeated vertices, orientation reversal or new self-intersection when the
        // native precision models round those contours, even outside the query.
        validateRing(original, original);
        var fine = rounded(original, FINE_PRECISION);
        validateRing(original, fine);
        var coarse = rounded(fine, GeometryUtil.getPrecisionModel());
        validateRing(fine, coarse);
        return new Ring(original, fine, coarse, padded(envelope));
    }

    private void validateInterRingPrecision(List<Ring> rings, boolean fineStep) {
        if (rings.size() < 2) return;
        boolean independentShells = rings.stream().noneMatch(ring -> Orientation.isCCW(ring.fine()));
        var edges = new ArrayList<PrecisionEdge>();
        for (int ringIndex = 0; ringIndex < rings.size(); ringIndex++) {
            var ring = rings.get(ringIndex);
            var before = fineStep ? ring.points() : ring.fine();
            var after = fineStep ? ring.fine() : ring.coarse();
            for (int i = 0; i < before.length - 1; i++)
                edges.add(new PrecisionEdge(edges.size(), ringIndex, i, before.length - 1,
                        before[i], before[i + 1], after[i], after[i + 1]));
        }
        if (fineStep && edges.stream().noneMatch(PrecisionEdge::moved)) return;

        // A non-collapsed ring can still collapse against a different ring, e.g.
        // an entire narrow shell and its hole becoming coincident. Index the full
        // before/after envelopes so we also inspect formerly separated boundaries.
        var index = new STRtree();
        for (var edge : edges) index.insert(edge.sweptEnvelope(!fineStep), edge);
        var intersection = new RobustLineIntersector();
        for (var edge : edges) {
            if (fineStep && !edge.moved()) continue;
            index.query(edge.sweptEnvelope(!fineStep), item -> {
                var other = (PrecisionEdge) item;
                // Test each candidate only once. Same-ring self/neighbor visits are
                // linear in path length; charge other same-ring visits as well so
                // dense swept envelopes cannot circumvent the shared work budget.
                if (other.index() == edge.index() || (!fineStep || other.moved()) && other.index() < edge.index()) return;
                if (other.ring() == edge.ring()) {
                    int gap = Math.abs(edge.ringIndex() - other.ringIndex());
                    if (gap != 1 && gap != edge.ringSize() - 1) spendPairs(1);
                    return;
                }
                spendPairs(1);

                // GeometryUtil.toJtsPolygons converts clockwise shells separately.
                // With no holes to assign, a pre-existing horizontal seam between
                // distinct shells is harmless if neither edge moves under either
                // native precision model. Keep the pair charge and every other
                // contact check, including new overlaps and nearby disjoint edges.
                if (independentShells && unchangedHorizontalSeam(rings, edge, other)) return;

                int before = pointContact(intersection, edge.start(), edge.end(), other.start(), other.end());
                int after = pointContact(intersection, edge.roundedStart(), edge.roundedEnd(),
                        other.roundedStart(), other.roundedEnd());
                if (before != after || sideChanged(edge, other) || sideChanged(other, edge))
                    throw new NativeTopology.InvalidGeometry();
                // The coarse native precision reducer can node nearby boundaries
                // even if a vertex is already on-grid. A disjoint pair within the
                // precision padding is ambiguous without performing that reduction.
                if (!fineStep && after == 0 && Distance.segmentToSegment(edge.roundedStart(), edge.roundedEnd(),
                        other.roundedStart(), other.roundedEnd()) <= PADDING) throw new NativeTopology.InvalidGeometry();
            });
        }
    }

    private static boolean unchangedHorizontalSeam(List<Ring> rings, PrecisionEdge edge, PrecisionEdge other) {
        double y = edge.start().y;
        if (edge.end().y != y || other.start().y != y || other.end().y != y) return false;
        double overlapStart = Math.max(Math.min(edge.start().x, edge.end().x), Math.min(other.start().x, other.end().x));
        double overlapEnd = Math.min(Math.max(edge.start().x, edge.end().x), Math.max(other.start().x, other.end().x));
        return overlapStart < overlapEnd && stationary(rings.get(edge.ring()), edge.ringIndex())
                && stationary(rings.get(other.ring()), other.ringIndex());
    }

    private static boolean stationary(Ring ring, int index) {
        for (int i = index; i <= index + 1; i++) {
            if (!ring.points()[i].equals2D(ring.fine()[i]) || !ring.points()[i].equals2D(ring.coarse()[i])) return false;
        }
        return true;
    }

    private static int pointContact(RobustLineIntersector intersection, Coordinate a, Coordinate b,
                                    Coordinate c, Coordinate d) {
        intersection.computeIntersection(a, b, c, d);
        if (!intersection.hasIntersection()) return 0;
        // Preserve a single contact at the same corresponding vertex or vertices,
        // including a T contact. A proper crossing or shared segment is ambiguous.
        if (intersection.getIntersectionNum() != 1 || intersection.isProper())
            throw new NativeTopology.InvalidGeometry();
        var point = intersection.getIntersection(0);
        int contact = 0;
        if (point.equals2D(a)) contact |= 1;
        if (point.equals2D(b)) contact |= 2;
        if (point.equals2D(c)) contact |= 4;
        if (point.equals2D(d)) contact |= 8;
        if (contact == 0) throw new NativeTopology.InvalidGeometry();
        return contact;
    }

    private static boolean sideChanged(PrecisionEdge edge, PrecisionEdge other) {
        // Reject a strict reversal, even if rounding leaves two final edges
        // disjoint. Collinear edges which remain separate are harmless by themselves.
        return Orientation.index(edge.start(), edge.end(), other.start())
                * Orientation.index(edge.roundedStart(), edge.roundedEnd(), other.roundedStart()) < 0
                || Orientation.index(edge.start(), edge.end(), other.end())
                * Orientation.index(edge.roundedStart(), edge.roundedEnd(), other.roundedEnd()) < 0;
    }

    private static Coordinate[] rounded(Coordinate[] points, PrecisionModel precision) {
        var rounded = new Coordinate[points.length];
        for (int i = 0; i < points.length; i++) {
            rounded[i] = points[i].copy();
            precision.makePrecise(rounded[i]);
            if (!NativeTopology.validCoordinate(rounded[i].x) || !NativeTopology.validCoordinate(rounded[i].y))
                throw new NativeTopology.InvalidGeometry();
        }
        return rounded;
    }

    private void validateRing(Coordinate[] before, Coordinate[] after) {
        int n = after.length - 1;
        if (org.locationtech.jts.algorithm.Area.ofRing(after) <= 0
                || Orientation.isCCW(before) != Orientation.isCCW(after)) throw new NativeTopology.InvalidGeometry();
        if (Arrays.equals(before, after)) return;
        if (new HashSet<>(Arrays.asList(after).subList(0, n)).size() != n)
            throw new NativeTopology.InvalidGeometry();
        // Test rounded nonadjacent edges with an index rather than all edge pairs.
        // Adjacent edges may meet only at their common endpoint, not double back.
        var index = new STRtree();
        var edges = new ArrayList<Edge>(n);
        for (int i = 0; i < n; i++) {
            var edge = new Edge(i, after[i], after[i + 1]);
            edges.add(edge);
            index.insert(new Envelope(edge.start(), edge.end()), edge);
        }
        var intersection = new RobustLineIntersector();
        for (var edge : edges) {
            index.query(new Envelope(edge.start(), edge.end()), item -> {
                var other = (Edge) item;
                if (other.index() <= edge.index()) return;
                boolean adjacent = other.index() == edge.index() + 1 || edge.index() == 0 && other.index() == n - 1;
                if (!adjacent) spendPairs(1);
                intersection.computeIntersection(edge.start(), edge.end(), other.start(), other.end());
                if (adjacent ? intersection.getIntersectionNum() != 1 : intersection.hasIntersection())
                    throw new NativeTopology.InvalidGeometry();
            });
        }
    }

    private void reserveConstruction(List<Ring> rings) {
        long edges = 0;
        for (var ring : rings) edges += ring.points().length - 1;
        spendPairs(edges * (edges - 1) / 2);
    }

    private void spendPairs(long pairs) {
        pairsRemaining -= pairs;
        if (pairsRemaining < 0) throw new NativeTopology.InvalidGeometry();
    }

    private static Envelope padded(Envelope envelope) {
        if (envelope.isNull() || !NativeTopology.validCoordinate(envelope.getMinX())
                || !NativeTopology.validCoordinate(envelope.getMaxX()) || !NativeTopology.validCoordinate(envelope.getMinY())
                || !NativeTopology.validCoordinate(envelope.getMaxY())) throw new NativeTopology.InvalidGeometry();
        var padded = new Envelope(envelope);
        padded.expandBy(PADDING);
        return padded;
    }

    private static Coordinate point(double[] coordinates) {
        if (!NativeTopology.validCoordinate(coordinates[0]) || !NativeTopology.validCoordinate(coordinates[1]))
            throw new NativeTopology.InvalidGeometry();
        return new Coordinate(coordinates[0], coordinates[1]);
    }
}
