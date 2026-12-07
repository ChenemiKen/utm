package io.utm.uss.tactical;

import io.utm.common.geo.GeoMath;
import io.utm.common.geo.Position;
import io.utm.common.model.SeparationMinima;
import io.utm.common.model.TelemetryReport;
import java.time.Duration;
import java.util.Optional;

/**
 * Pairwise conflict prediction under a constant-velocity assumption.
 *
 * <p>With relative position p, relative velocity v (horizontal) and relative height z, vertical rate
 * w, a loss of separation at time t means |p + v t| &lt; H and |z + w t| &lt; V. Each condition holds on
 * an interval of t (a quadratic and a linear inequality), so the first loss within the look-ahead
 * window is the start of the intersection of the two intervals with [0, T]. This is exact for linear
 * motion, unlike sampling the trajectories.
 *
 * <p>Two volumes are involved, as in detect-and-avoid practice: prediction uses a larger <em>alerting</em>
 * volume so there is time to manoeuvre, while a <em>loss</em> of separation is judged against the minima.
 */
public final class ConflictDetector {

    /**
     * @param horizontalM / verticalM separation now (other extrapolated to own report time)
     * @param timeToLossS seconds until the alerting volume is breached; 0 if breached now; NaN if not within look-ahead
     * @param rangeRateMs rate of change of horizontal distance; negative = closing
     * @param lossNow     separation minima breached right now
     */
    public record Encounter(TelemetryReport other, double horizontalM, double verticalM,
                            double timeToLossS, double rangeRateMs, boolean lossNow) {
        public boolean predicted() {
            return !Double.isNaN(timeToLossS);
        }
    }

    private ConflictDetector() {}

    /** Prediction and loss both against {@code m}. */
    public static Optional<Encounter> assess(TelemetryReport own, TelemetryReport other, SeparationMinima m,
                                             double lookaheadS, double maxAgeS) {
        return assess(own, other, m, m, lookaheadS, maxAgeS);
    }

    /** Empty if the other report is too old to trust. Predicts against {@code alert}, judges loss against {@code m}. */
    public static Optional<Encounter> assess(TelemetryReport own, TelemetryReport other, SeparationMinima m,
                                             SeparationMinima alert, double lookaheadS, double maxAgeS) {
        double age = Duration.between(other.timestamp(), own.timestamp()).toMillis() / 1000.0;
        if (Math.abs(age) > maxAgeS) {
            return Optional.empty();
        }
        Position origin = new Position(own.lat(), own.lon());
        double[] o = GeoMath.toLocalMetres(origin, new Position(other.lat(), other.lon()));
        double[] vo = other.velocityEastNorth(), vs = own.velocityEastNorth();
        // Bring the other drone to our report's instant so both positions describe the same moment.
        double px = o[0] + vo[0] * age, py = o[1] + vo[1] * age;
        double z = other.heightAglM() + other.verticalSpeedMs() * age - own.heightAglM();
        double vx = vo[0] - vs[0], vy = vo[1] - vs[1];
        double w = other.verticalSpeedMs() - own.verticalSpeedMs();

        double range = Math.hypot(px, py);
        double rangeRate = range < 1e-9 ? 0 : (px * vx + py * vy) / range;

        double[] hz = quadraticBelow(vx * vx + vy * vy, 2 * (px * vx + py * vy), px * px + py * py - sq(alert.horizontalM()));
        double[] vt = linearBelow(z, w, alert.verticalM());
        double lo = Math.max(0, Math.max(hz[0], vt[0]));
        double hi = Math.min(lookaheadS, Math.min(hz[1], vt[1]));
        double ttl = lo <= hi ? lo : Double.NaN;
        boolean loss = range < m.horizontalM() && Math.abs(z) < m.verticalM();
        return Optional.of(new Encounter(other, range, Math.abs(z), ttl, rangeRate, loss));
    }

    /** Interval of t where a t^2 + b t + c &lt; 0 (a &ge; 0); empty as [+inf, -inf]. */
    static double[] quadraticBelow(double a, double b, double c) {
        if (a < 1e-12) { // no relative horizontal motion: distance is constant
            return c < 0 ? new double[] {Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY} : empty();
        }
        double disc = b * b - 4 * a * c;
        if (disc <= 0) {
            return empty();
        }
        double r = Math.sqrt(disc);
        return new double[] {(-b - r) / (2 * a), (-b + r) / (2 * a)};
    }

    /** Interval of t where |z + w t| &lt; v. */
    static double[] linearBelow(double z, double w, double v) {
        if (Math.abs(w) < 1e-9) {
            return Math.abs(z) < v ? new double[] {Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY} : empty();
        }
        double t1 = (-v - z) / w, t2 = (v - z) / w;
        return new double[] {Math.min(t1, t2), Math.max(t1, t2)};
    }

    private static double[] empty() {
        return new double[] {Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY};
    }

    private static double sq(double x) {
        return x * x;
    }
}
