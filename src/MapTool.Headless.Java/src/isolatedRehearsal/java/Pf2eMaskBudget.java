// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.geom.Area;
import java.awt.geom.PathIterator;
import java.util.ArrayList;
import java.util.List;
import net.rptools.lib.GeometryUtil;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.topology.MaskTopology;
import org.locationtech.jts.geom.Envelope;

/** Offline guard for the reviewed polygonal masks. Nothing is clipped or rebuilt for ZoneView. */
final class Pf2eMaskBudget {
    private static final int MAX_COMPARISONS = 8_388_608;
    private int comparisons;
    private int overlaps;
    private int maxInput;
    private int maxOutput;

    int overlaps() { return overlaps; }
    int comparisons() { return comparisons; }
    int maxInput() { return maxInput; }
    int maxOutput() { return maxOutput; }

    void check(Zone zone) {
        // Zone.getMasks unions each topology type independently, in token then map order.
        // Charge each layer's source and result separately, and bound pair work across
        // all layers. A linear path needs no second pass through a flattening iterator.
        for (var type : Zone.TopologyType.values()) {
            var areas = new ArrayList<Area>();
            var rawBudget = new NativeTopology.Budget();
            for (var token : zone.getAllTokens()) {
                var mask = token.getMaskTopology(type);
                if (mask == null || mask.isEmpty()) continue;
                require(mask.isPolygonal());
                rawBudget.checkPath(mask.getPathIterator(null));
                areas.add(NativeTopology.transformMask(zone, token, type));
            }
            var map = zone.getMaskTopology(type);
            if (map != null && !map.isEmpty()) areas.add(map);
            if (!areas.isEmpty()) checkLayer(areas, type);
        }
    }

    void checkLayer(List<Area> areas, Zone.TopologyType type) {
        var previous = new ArrayList<Envelope>();
        int count = 0;
        for (var area : areas) {
            require(area.isPolygonal());
            var edges = new ArrayList<Envelope>();
            count += scan(area.getPathIterator(null), edges, NativeTopology.MAX_PATH_SEGMENTS - count);
            // Only edges from distinct operands can intersect during Area.add.
            // Inclusive bounds also cover tangency, vertical edges and ring closures.
            require((long) previous.size() * edges.size() <= MAX_COMPARISONS - comparisons);
            comparisons += previous.size() * edges.size();
            for (var edge : edges) {
                for (var prior : previous) {
                    if (prior.intersects(edge)) require(++overlaps <= NativeTopology.MAX_UNION_PAIRS);
                }
            }
            previous.addAll(edges);
        }
        maxInput = Math.max(maxInput, count);
        var union = GeometryUtil.union(areas);
        require(!union.isEmpty() && union.isPolygonal());
        var output = new ArrayList<Envelope>();
        int segments = scan(union.getPathIterator(null), output, NativeTopology.MAX_PATH_SEGMENTS);
        maxOutput = Math.max(maxOutput, segments);
        int rings = segments - output.size(); // every move begins exactly one closed contour
        int converted = 0;
        for (var mask : MaskTopology.createFromLegacy(type, union)) {
            var polygon = mask.getPolygon();
            require(!polygon.isEmpty() && polygon.isValid() && polygon.getArea() > 0);
            converted += 1 + polygon.getNumInteriorRing();
        }
        require(converted == rings);
    }

    static int scan(PathIterator path, List<Envelope> edges, int remaining) {
        var point = new double[6];
        int count = 0;
        boolean open = false;
        double x = 0, y = 0, startX = 0, startY = 0;
        while (!path.isDone()) {
            require(++count <= remaining);
            int kind = path.currentSegment(point);
            if (kind == PathIterator.SEG_CLOSE) {
                require(open);
                edges.add(new Envelope(x, startX, y, startY));
                open = false;
            } else {
                require(Double.isFinite(point[0]) && Double.isFinite(point[1])
                        && Math.abs(point[0]) <= 100_000_000 && Math.abs(point[1]) <= 100_000_000);
                if (kind == PathIterator.SEG_MOVETO) {
                    require(!open);
                    open = true;
                    startX = point[0];
                    startY = point[1];
                } else {
                    require(kind == PathIterator.SEG_LINETO && open);
                    edges.add(new Envelope(x, point[0], y, point[1]));
                }
                x = point[0];
                y = point[1];
            }
            path.next();
        }
        require(!open && count > 0);
        return count;
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("Unsupported offline fog mask or work limit");
    }
}
