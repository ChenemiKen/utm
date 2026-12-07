package io.utm.uss.tactical;

import io.utm.common.geo.GeoMath;
import io.utm.common.geo.PlanarPolygon;
import io.utm.common.geo.Position;
import io.utm.common.model.TelemetryReport;
import io.utm.common.model.Volume4D;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Checks each of this USS's drones against its own declared volume (F3548 conformance monitoring).
 *
 * <p>Take-off and landing necessarily pass below the altitude band, so a drone below the band is
 * accepted while it is transiting vertically (simulator phase CLIMB/DESCEND, or for a real link with
 * no phase, while its vertical speed is non-trivial). It must still be inside the footprint.
 *
 * <p>Hysteresis: a drone is flagged after {@code flagAfter} consecutive bad reports and cleared after
 * {@code clearAfter} good ones, so a single noisy GNSS fix neither flags nor clears it.
 */
public class ConformanceMonitor {

    public record Verdict(boolean conforming, String reason) {
        static final Verdict OK = new Verdict(true, "");
    }

    /** A change in a drone's flagged status. */
    public record Transition(boolean nowConforming, String reason) {}

    private static final class Track {
        boolean flagged;
        int bad;
        int good;
    }

    private final TacticalSettings s;
    private final Map<String, Track> tracks = new HashMap<>();

    public ConformanceMonitor(TacticalSettings settings) {
        this.s = settings;
    }

    public Verdict assess(TelemetryReport r, Volume4D v) {
        if (r.timestamp().isAfter(v.timeEnd().plusMillis((long) (s.timeTolS() * 1000)))) {
            return r.airborne() ? new Verdict(false, "airborne after the end of its time window") : Verdict.OK;
        }
        if (!r.airborne()) {
            return Verdict.OK;
        }
        if (r.timestamp().isBefore(v.timeStart().minusMillis((long) (s.timeTolS() * 1000)))) {
            return new Verdict(false, "airborne before its time window");
        }
        Position origin = v.footprint().get(0);
        double outside = PlanarPolygon.project(origin, v.footprint())
                .distanceToPoint(GeoMath.toLocalMetres(origin, new Position(r.lat(), r.lon())));
        if (outside > s.horizontalTolM()) {
            return new Verdict(false, String.format("%.0f m outside its footprint", outside));
        }
        double h = r.heightAglM();
        if (h > v.altMaxM() + s.verticalTolM()) {
            return new Verdict(false, String.format("%.0f m above its altitude band", h - v.altMaxM()));
        }
        if (h < v.altMinM() - s.verticalTolM() && !transiting(r)) {
            return new Verdict(false, String.format("%.0f m below its altitude band", v.altMinM() - h));
        }
        return Verdict.OK;
    }

    private static boolean transiting(TelemetryReport r) {
        if (r.phase() == null || r.phase().isBlank() || "UNKNOWN".equals(r.phase())) {
            return Math.abs(r.verticalSpeedMs()) >= 0.5;
        }
        return "CLIMB".equals(r.phase()) || "DESCEND".equals(r.phase());
    }

    /** Feeds one report; returns a transition only when the drone's flagged status changes. */
    public Optional<Transition> observe(TelemetryReport r, Volume4D v) {
        Verdict verdict = assess(r, v);
        Track t = tracks.computeIfAbsent(r.droneId(), k -> new Track());
        if (verdict.conforming()) {
            t.bad = 0;
            t.good++;
            if (t.flagged && t.good >= s.clearAfter()) {
                t.flagged = false;
                return Optional.of(new Transition(true, "back inside its volume"));
            }
        } else {
            t.good = 0;
            t.bad++;
            if (!t.flagged && t.bad >= s.flagAfter()) {
                t.flagged = true;
                return Optional.of(new Transition(false, verdict.reason()));
            }
        }
        return Optional.empty();
    }

    public boolean isFlagged(String droneId) {
        Track t = tracks.get(droneId);
        return t != null && t.flagged;
    }

    public void forget(String droneId) {
        tracks.remove(droneId);
    }
}
