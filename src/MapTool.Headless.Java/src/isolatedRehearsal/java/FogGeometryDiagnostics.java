// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.awt.geom.Area;
import java.awt.geom.PathIterator;

/** Aggregate measurements only; no coordinates or campaign identity leave the offline model. */
final class FogGeometryDiagnostics {
    private static final double FLATNESS = 0.0001;

    private FogGeometryDiagnostics() {}

    static JsonObject compare(Area before, Area after) {
        var added = new Area(after);
        added.subtract(before);
        var removed = new Area(before);
        removed.subtract(after);
        var result = new JsonObject();
        result.addProperty("nativeEquals", before.equals(after));
        result.addProperty("sourceApproximatePixelsSquared", measure(before).area());
        result.addProperty("targetApproximatePixelsSquared", measure(after).area());
        result.addProperty("measurementFlatnessPixels", FLATNESS);
        result.add("added", measure(added).toJson());
        result.add("removed", measure(removed).toJson());
        return result;
    }

    private record Measurement(double area, int contours, int segments, double largestContourArea,
                               double widestContour, double tallestContour, boolean empty) {
        JsonObject toJson() {
            var result = new JsonObject();
            result.addProperty("empty", empty);
            result.addProperty("approximatePixelsSquared", area);
            result.addProperty("contours", contours);
            result.addProperty("flattenedSegments", segments);
            result.addProperty("largestContourApproximatePixelsSquared", largestContourArea);
            result.addProperty("widestContourPixels", widestContour);
            result.addProperty("tallestContourPixels", tallestContour);
            return result;
        }
    }

    /** Green's theorem on flattened contour edges. Translate locally to reduce cancellation. */
    private static Measurement measure(Area area) {
        var iterator = area.getPathIterator(null, FLATNESS);
        var point = new double[6];
        double totalTwice = 0, contourTwice = 0, maxContour = 0, maxWidth = 0, maxHeight = 0;
        double x0 = 0, y0 = 0, previousX = 0, previousY = 0;
        double minX = 0, maxX = 0, minY = 0, maxY = 0;
        int contours = 0, segments = 0;
        boolean open = false;
        while (!iterator.isDone()) {
            int operation = iterator.currentSegment(point);
            if (operation == PathIterator.SEG_MOVETO) {
                if (open) throw new IllegalStateException("Unclosed native fog contour");
                x0 = point[0];
                y0 = point[1];
                previousX = previousY = 0;
                minX = maxX = minY = maxY = 0;
                contourTwice = 0;
                open = true;
                contours++;
            } else if (operation == PathIterator.SEG_LINETO && open) {
                double x = point[0] - x0, y = point[1] - y0;
                contourTwice += previousX * y - previousY * x;
                previousX = x;
                previousY = y;
                minX = Math.min(minX, x);
                maxX = Math.max(maxX, x);
                minY = Math.min(minY, y);
                maxY = Math.max(maxY, y);
                segments++;
            } else if (operation == PathIterator.SEG_CLOSE && open) {
                totalTwice += contourTwice;
                maxContour = Math.max(maxContour, Math.abs(contourTwice) / 2);
                maxWidth = Math.max(maxWidth, maxX - minX);
                maxHeight = Math.max(maxHeight, maxY - minY);
                open = false;
            } else {
                throw new IllegalStateException("Unexpected flattened native fog contour");
            }
            iterator.next();
        }
        if (open || !Double.isFinite(totalTwice + maxContour + maxWidth + maxHeight))
            throw new IllegalStateException("Invalid native fog geometry measurement");
        return new Measurement(Math.abs(totalTwice) / 2, contours, segments, maxContour, maxWidth, maxHeight,
                area.isEmpty());
    }
}
