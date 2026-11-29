package io.utm.common.model;

import io.utm.common.geo.PlanarPolygon;
import io.utm.common.geo.Position;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * A 4D operational volume: a polygonal horizontal footprint, an altitude band
 * (metres) and a time window. This is the unit of strategic deconfliction,
 * modelled on the Volume4D object in ASTM F3548-21.
 */
public record Volume4D(
        List<Position> footprint,
        double altMinM,
        double altMaxM,
        Instant timeStart,
        Instant timeEnd) {

    public Volume4D {
        if (footprint == null || footprint.size() < 3) {
            throw new IllegalArgumentException("footprint needs at least 3 vertices");
        }
        if (altMaxM < altMinM) {
            throw new IllegalArgumentException("altMaxM must be >= altMinM");
        }
        if (!timeEnd.isAfter(timeStart)) {
            throw new IllegalArgumentException("timeEnd must be after timeStart");
        }
        footprint = List.copyOf(footprint);
    }

    /** True if time windows overlap once each side is padded by {@code bufferS} seconds. */
    public boolean overlapsTime(Volume4D o, double bufferS) {
        long pad = (long) Math.ceil(bufferS * 1000);
        Instant aStart = timeStart.minusMillis(pad), aEnd = timeEnd.plusMillis(pad);
        return !aStart.isAfter(o.timeEnd) && !aEnd.isBefore(o.timeStart);
    }

    /** True if altitude bands overlap once padded by {@code bufferM} metres. */
    public boolean overlapsAltitude(Volume4D o, double bufferM) {
        return altMinM - bufferM <= o.altMaxM && altMaxM + bufferM >= o.altMinM;
    }

    /** Minimum horizontal distance between footprints in metres; 0 if they overlap. */
    public double horizontalDistanceM(Volume4D o) {
        Position origin = footprint.get(0);
        return PlanarPolygon.project(origin, footprint)
                .distanceTo(PlanarPolygon.project(origin, o.footprint));
    }

    /**
     * The strategic deconfliction predicate. Two volumes conflict only when they
     * are too close in all of time, altitude and horizontal space. Mirrors the
     * SQL function find_conflicting_intents() in the database.
     */
    public boolean conflictsWith(Volume4D o, SeparationMinima m) {
        // Cheapest checks first: time and altitude are scalar comparisons.
        if (!overlapsTime(o, m.temporalS())) {
            return false;
        }
        if (!overlapsAltitude(o, m.verticalM())) {
            return false;
        }
        return horizontalDistanceM(o) <= m.horizontalM();
    }

    /** A copy of this volume moved in time by {@code offset} (negative moves it earlier). */
    public Volume4D shiftedBy(Duration offset) {
        return new Volume4D(footprint, altMinM, altMaxM, timeStart.plus(offset), timeEnd.plus(offset));
    }

    /** A copy of this volume with its altitude band moved by {@code deltaM} metres. */
    public Volume4D withAltitudeOffset(double deltaM) {
        return new Volume4D(footprint, altMinM + deltaM, altMaxM + deltaM, timeStart, timeEnd);
    }

    public Duration duration() {
        return Duration.between(timeStart, timeEnd);
    }
}
