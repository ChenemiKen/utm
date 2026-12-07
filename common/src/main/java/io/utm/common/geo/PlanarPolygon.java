package io.utm.common.geo;

import java.util.List;

/**
 * A simple polygon in local planar metres, providing the 2D predicates that
 * Volume4D builds on: intersection, containment and minimum distance.
 * Internal helper; prefer the geographic types in Volume4D.
 */
public final class PlanarPolygon {

    private final double[][] v; // vertices, implicitly closed

    public PlanarPolygon(double[][] vertices) {
        this.v = vertices;
    }

    public static PlanarPolygon project(Position origin, List<Position> ring) {
        double[][] pts = new double[ring.size()][];
        for (int i = 0; i < ring.size(); i++) {
            pts[i] = GeoMath.toLocalMetres(origin, ring.get(i));
        }
        return new PlanarPolygon(pts);
    }

    /** True if the polygons share any area or boundary point. */
    public boolean intersects(PlanarPolygon o) {
        for (int i = 0; i < v.length; i++) {
            double[] a1 = v[i], a2 = v[(i + 1) % v.length];
            for (int j = 0; j < o.v.length; j++) {
                double[] b1 = o.v[j], b2 = o.v[(j + 1) % o.v.length];
                if (segmentsIntersect(a1, a2, b1, b2)) {
                    return true;
                }
            }
        }
        // No edge crossings: one polygon may still lie entirely inside the other.
        return contains(o.v[0]) || o.contains(v[0]);
    }

    /** Minimum distance between the polygons in metres; 0 if they intersect. */
    public double distanceTo(PlanarPolygon o) {
        if (intersects(o)) {
            return 0.0;
        }
        double best = Double.POSITIVE_INFINITY;
        for (double[] p : v) {
            best = Math.min(best, o.distanceToBoundary(p));
        }
        for (double[] p : o.v) {
            best = Math.min(best, distanceToBoundary(p));
        }
        return best;
    }

    /** Ray-casting point-in-polygon test; boundary counts as inside. */
    public boolean contains(double[] p) {
        boolean inside = false;
        for (int i = 0, j = v.length - 1; i < v.length; j = i++) {
            double xi = v[i][0], yi = v[i][1], xj = v[j][0], yj = v[j][1];
            if (onSegment(v[j], v[i], p)) {
                return true;
            }
            if ((yi > p[1]) != (yj > p[1])
                    && p[0] < (xj - xi) * (p[1] - yi) / (yj - yi) + xi) {
                inside = !inside;
            }
        }
        return inside;
    }

    /** Distance from a point to the polygon in metres; 0 if the point is inside or on the boundary. */
    public double distanceToPoint(double[] p) {
        return contains(p) ? 0.0 : distanceToBoundary(p);
    }

    private double distanceToBoundary(double[] p) {
        double best = Double.POSITIVE_INFINITY;
        for (int i = 0; i < v.length; i++) {
            best = Math.min(best, pointSegmentDistance(p, v[i], v[(i + 1) % v.length]));
        }
        return best;
    }

    // ---- primitive geometry -------------------------------------------------

    private static double cross(double[] o, double[] a, double[] b) {
        return (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0]);
    }

    private static boolean onSegment(double[] a, double[] b, double[] p) {
        double eps = 1e-9;
        return Math.abs(cross(a, b, p)) < eps
                && p[0] >= Math.min(a[0], b[0]) - eps && p[0] <= Math.max(a[0], b[0]) + eps
                && p[1] >= Math.min(a[1], b[1]) - eps && p[1] <= Math.max(a[1], b[1]) + eps;
    }

    private static boolean segmentsIntersect(double[] p1, double[] p2, double[] p3, double[] p4) {
        double d1 = cross(p3, p4, p1);
        double d2 = cross(p3, p4, p2);
        double d3 = cross(p1, p2, p3);
        double d4 = cross(p1, p2, p4);
        if (((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0))
                && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0))) {
            return true;
        }
        return onSegment(p3, p4, p1) || onSegment(p3, p4, p2)
                || onSegment(p1, p2, p3) || onSegment(p1, p2, p4);
    }

    private static double pointSegmentDistance(double[] p, double[] a, double[] b) {
        double dx = b[0] - a[0], dy = b[1] - a[1];
        double len2 = dx * dx + dy * dy;
        double t = len2 == 0 ? 0 : ((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / len2;
        t = Math.max(0, Math.min(1, t));
        return Math.hypot(p[0] - (a[0] + t * dx), p[1] - (a[1] + t * dy));
    }
}
