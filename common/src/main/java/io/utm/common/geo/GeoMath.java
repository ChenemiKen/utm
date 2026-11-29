package io.utm.common.geo;

/**
 * Geodesy helpers. Over the scales UTM operates at (tens of km) these
 * formulae are accurate to well under 0.5%.
 */
public final class GeoMath {

    /** Mean Earth radius in metres (IUGG). */
    public static final double EARTH_RADIUS_M = 6_371_008.8;

    private GeoMath() {}

    /** Great-circle distance between two positions, in metres. */
    public static double haversineM(Position a, Position b) {
        double phi1 = Math.toRadians(a.lat());
        double phi2 = Math.toRadians(b.lat());
        double dPhi = phi2 - phi1;
        double dLambda = Math.toRadians(b.lon() - a.lon());
        double h = Math.sin(dPhi / 2) * Math.sin(dPhi / 2)
                + Math.cos(phi1) * Math.cos(phi2) * Math.sin(dLambda / 2) * Math.sin(dLambda / 2);
        return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1.0, Math.sqrt(h)));
    }

    /**
     * Projects a position to local planar metres (x = east, y = north) around
     * {@code origin} using an equirectangular approximation. Valid for areas a
     * few tens of km across, which covers a single UTM operating region.
     */
    public static double[] toLocalMetres(Position origin, Position p) {
        double x = Math.toRadians(p.lon() - origin.lon())
                * Math.cos(Math.toRadians(origin.lat())) * EARTH_RADIUS_M;
        double y = Math.toRadians(p.lat() - origin.lat()) * EARTH_RADIUS_M;
        return new double[] {x, y};
    }

    /** Inverse of {@link #toLocalMetres}. */
    public static Position fromLocalMetres(Position origin, double xEastM, double yNorthM) {
        double lat = origin.lat() + Math.toDegrees(yNorthM / EARTH_RADIUS_M);
        double lon = origin.lon()
                + Math.toDegrees(xEastM / (EARTH_RADIUS_M * Math.cos(Math.toRadians(origin.lat()))));
        return new Position(lat, lon);
    }
}
