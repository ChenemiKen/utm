package io.utm.common.geo;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class WktCodecTest {

    private static final List<Position> RING = List.of(
            new Position(51.5, -0.12), new Position(51.5, -0.11),
            new Position(51.51, -0.11), new Position(51.51, -0.12));

    @Test
    void writesLonLatOrderAndClosesRing() {
        String wkt = WktCodec.toWkt(RING);
        assertTrue(wkt.startsWith("POLYGON((-0.12000000 51.50000000,"));
        assertTrue(wkt.endsWith("-0.12000000 51.50000000))"));
    }

    @Test
    void roundTrips() {
        assertEquals(RING, WktCodec.fromWkt(WktCodec.toWkt(RING)));
    }

    @Test
    void parsesPostgisOutputWithoutSpacesAfterCommas() {
        List<Position> ring = WktCodec.fromWkt("POLYGON((-0.12 51.5,-0.11 51.5,-0.11 51.51,-0.12 51.5))");
        assertEquals(3, ring.size());
        assertEquals(new Position(51.5, -0.12), ring.get(0));
    }

    @Test
    void rejectsNonPolygonAndHoles() {
        assertThrows(IllegalArgumentException.class, () -> WktCodec.fromWkt("POINT(1 2)"));
        assertThrows(IllegalArgumentException.class,
                () -> WktCodec.fromWkt("POLYGON((0 0,4 0,4 4,0 0),(1 1,2 1,2 2,1 1))"));
    }
}
