package io.utm.uss.tactical;

import io.utm.common.geo.GeoMath;
import io.utm.common.geo.Position;
import io.utm.common.model.TelemetryReport;
import io.utm.common.model.Volume4D;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** Builders for tactical tests: positions given in local metres around ORIGIN. */
final class Reports {

    static final Position ORIGIN = new Position(51.49, -0.14);
    static final Instant T0 = Instant.parse("2026-11-30T10:00:00Z");

    private Reports() {}

    /** A cruising drone at (east, north, height) moving at speed along track (deg), t seconds after T0. */
    static TelemetryReport at(String drone, String uss, String intent, double east, double north, double h,
                              double speed, Double track, double vs, double t) {
        Position p = GeoMath.fromLocalMetres(ORIGIN, east, north);
        Instant ts = T0.plusMillis((long) (t * 1000));
        return new TelemetryReport(drone, uss, intent, (long) t, ts, p.lat(), p.lon(), h, speed, track, vs,
                "Airborne", "CRUISE", ts);
    }

    static TelemetryReport cruising(String drone, double east, double north, double h, double speed, Double track) {
        return at(drone, "uss-a", "11111111-1111-1111-1111-111111111111", east, north, h, speed, track, 0, 0);
    }

    static TelemetryReport withPhase(TelemetryReport r, String status, String phase, double vs) {
        return new TelemetryReport(r.droneId(), r.ussId(), r.intentId(), r.seq(), r.timestamp(), r.lat(), r.lon(),
                r.heightAglM(), r.speedMs(), r.trackDeg(), vs, status, phase, r.publishedAt());
    }

    /** A square volume [east0, east0+side] x [north0, north0+side], 50-100 m, 10 minutes from T0. */
    static Volume4D square(double east0, double north0, double side) {
        return new Volume4D(List.of(
                GeoMath.fromLocalMetres(ORIGIN, east0, north0),
                GeoMath.fromLocalMetres(ORIGIN, east0 + side, north0),
                GeoMath.fromLocalMetres(ORIGIN, east0 + side, north0 + side),
                GeoMath.fromLocalMetres(ORIGIN, east0, north0 + side)), 50, 100, T0, T0.plus(Duration.ofMinutes(10)));
    }
}
