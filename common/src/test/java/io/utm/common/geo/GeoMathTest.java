package io.utm.common.geo;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class GeoMathTest {

    @Test
    void haversineLondonToParisIsAbout343km() {
        Position london = new Position(51.5074, -0.1278);
        Position paris = new Position(48.8566, 2.3522);
        double km = GeoMath.haversineM(london, paris) / 1000.0;
        assertEquals(343.5, km, 2.0);
    }

    @Test
    void haversineOfIdenticalPointsIsZero() {
        Position p = new Position(51.5, -0.12);
        assertEquals(0.0, GeoMath.haversineM(p, p), 1e-9);
    }

    @Test
    void localProjectionRoundTrips() {
        Position origin = new Position(51.5, -0.12);
        Position p = new Position(51.51, -0.10);
        double[] xy = GeoMath.toLocalMetres(origin, p);
        Position back = GeoMath.fromLocalMetres(origin, xy[0], xy[1]);
        assertEquals(p.lat(), back.lat(), 1e-9);
        assertEquals(p.lon(), back.lon(), 1e-9);
    }

    @Test
    void localProjectionAgreesWithHaversineOverShortRange() {
        Position origin = new Position(51.5, -0.12);
        Position p = GeoMath.fromLocalMetres(origin, 3000, 4000); // 5 km away
        assertEquals(5000.0, GeoMath.haversineM(origin, p), 5000 * 0.005);
    }

    @Test
    void rejectsInvalidCoordinates() {
        assertThrows(IllegalArgumentException.class, () -> new Position(91, 0));
        assertThrows(IllegalArgumentException.class, () -> new Position(0, 181));
    }
}
