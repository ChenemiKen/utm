package io.utm.common.model;

import static org.junit.jupiter.api.Assertions.*;

import io.utm.common.geo.GeoMath;
import io.utm.common.geo.Position;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class Volume4DTest {

    private static final Position ORIGIN = new Position(51.5, -0.12);
    private static final Instant T0 = Instant.parse("2026-10-05T10:00:00Z");

    /** Axis-aligned square of side {@code sideM}, south-west corner offset from ORIGIN. */
    private static Volume4D square(double eastM, double northM, double sideM,
                                   double altMin, double altMax, Instant start, Instant end) {
        List<Position> ring = List.of(
                GeoMath.fromLocalMetres(ORIGIN, eastM, northM),
                GeoMath.fromLocalMetres(ORIGIN, eastM + sideM, northM),
                GeoMath.fromLocalMetres(ORIGIN, eastM + sideM, northM + sideM),
                GeoMath.fromLocalMetres(ORIGIN, eastM, northM + sideM));
        return new Volume4D(ring, altMin, altMax, start, end);
    }

    private static Volume4D at(double eastM, double northM) {
        return square(eastM, northM, 100, 50, 100, T0, T0.plusSeconds(600));
    }

    @Test
    void overlappingVolumesConflictWithNoBuffer() {
        assertTrue(at(0, 0).conflictsWith(at(50, 50), SeparationMinima.NONE));
    }

    @Test
    void farApartVolumesDoNotConflict() {
        assertFalse(at(0, 0).conflictsWith(at(5000, 0), SeparationMinima.DEFAULT));
    }

    @Test
    void containedVolumeConflicts() {
        Volume4D big = square(0, 0, 1000, 50, 100, T0, T0.plusSeconds(600));
        Volume4D small = square(400, 400, 100, 50, 100, T0, T0.plusSeconds(600));
        assertTrue(big.conflictsWith(small, SeparationMinima.NONE));
        assertTrue(small.conflictsWith(big, SeparationMinima.NONE));
    }

    @Test
    void crossingWithoutVertexInsideConflicts() {
        // A long thin east-west strip crossing a long thin north-south strip: a plus sign.
        Volume4D ew = new Volume4D(List.of(
                GeoMath.fromLocalMetres(ORIGIN, -500, -10), GeoMath.fromLocalMetres(ORIGIN, 500, -10),
                GeoMath.fromLocalMetres(ORIGIN, 500, 10), GeoMath.fromLocalMetres(ORIGIN, -500, 10)),
                50, 100, T0, T0.plusSeconds(600));
        Volume4D ns = new Volume4D(List.of(
                GeoMath.fromLocalMetres(ORIGIN, -10, -500), GeoMath.fromLocalMetres(ORIGIN, 10, -500),
                GeoMath.fromLocalMetres(ORIGIN, 10, 500), GeoMath.fromLocalMetres(ORIGIN, -10, 500)),
                50, 100, T0, T0.plusSeconds(600));
        assertTrue(ew.conflictsWith(ns, SeparationMinima.NONE));
    }

    @Test
    void horizontalBufferTriggersConflictJustInsideMinimum() {
        // Squares 100 m wide; gap of 40 m between them.
        Volume4D a = at(0, 0);
        Volume4D b = at(140, 0);
        assertEquals(40.0, a.horizontalDistanceM(b), 0.5);
        assertTrue(a.conflictsWith(b, new SeparationMinima(50, 0, 0)));
        assertFalse(a.conflictsWith(b, new SeparationMinima(30, 0, 0)));
    }

    @Test
    void altitudeSeparationPreventsConflict() {
        Volume4D low = square(0, 0, 100, 0, 40, T0, T0.plusSeconds(600));
        Volume4D high = square(0, 0, 100, 100, 150, T0, T0.plusSeconds(600));
        assertFalse(low.conflictsWith(high, new SeparationMinima(0, 15, 0)));
        // 60 m vertical gap shrinks below a 70 m vertical minimum.
        assertTrue(low.conflictsWith(high, new SeparationMinima(0, 70, 0)));
    }

    @Test
    void temporalSeparationPreventsConflict() {
        Volume4D early = square(0, 0, 100, 50, 100, T0, T0.plusSeconds(600));
        Volume4D late = square(0, 0, 100, 50, 100, T0.plusSeconds(900), T0.plusSeconds(1500));
        assertFalse(early.conflictsWith(late, new SeparationMinima(0, 0, 60)));
        // 300 s gap between the windows; a 400 s temporal buffer closes it.
        assertTrue(early.conflictsWith(late, new SeparationMinima(0, 0, 400)));
    }

    @Test
    void conflictIsSymmetric() {
        Volume4D a = at(0, 0);
        Volume4D b = at(120, 30);
        SeparationMinima m = SeparationMinima.DEFAULT;
        assertEquals(a.conflictsWith(b, m), b.conflictsWith(a, m));
    }

    @Test
    void rejectsInvalidVolumes() {
        List<Position> two = List.of(ORIGIN, new Position(51.6, -0.1));
        assertThrows(IllegalArgumentException.class,
                () -> new Volume4D(two, 0, 10, T0, T0.plusSeconds(1)));
        assertThrows(IllegalArgumentException.class,
                () -> square(0, 0, 100, 100, 50, T0, T0.plusSeconds(60)));
        assertThrows(IllegalArgumentException.class,
                () -> square(0, 0, 100, 0, 50, T0, T0));
    }

    @Test
    void shiftingTimeAndAltitudeReturnsNewVolume() {
        Volume4D v = at(0, 0);
        Volume4D later = v.shiftedBy(java.time.Duration.ofMinutes(5));
        assertEquals(v.timeStart().plusSeconds(300), later.timeStart());
        assertEquals(v.duration(), later.duration());
        Volume4D higher = v.withAltitudeOffset(30);
        assertEquals(v.altMinM() + 30, higher.altMinM(), 1e-9);
        assertEquals(v.altMaxM() + 30, higher.altMaxM(), 1e-9);
        assertEquals(v.timeStart(), higher.timeStart());
    }
}
