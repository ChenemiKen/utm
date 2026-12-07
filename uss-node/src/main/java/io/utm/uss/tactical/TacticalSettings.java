package io.utm.uss.tactical;

import io.utm.common.model.SeparationMinima;

/**
 * Tuning of the tactical layer. Plain record so the monitors stay framework-free and unit-testable.
 *
 * @param minima           separation minima in flight (horizontal m, vertical m; temporal unused here)
 * @param lookaheadS       how far ahead conflicts are predicted (closest-approach horizon)
 * @param searchRadiusM    Redis GEOSEARCH radius for neighbours
 * @param maxReportAgeS    neighbour reports older than this are ignored as stale
 * @param horizontalTolM   conformance tolerance outside the footprint (GNSS noise)
 * @param verticalTolM     conformance tolerance outside the altitude band
 * @param timeTolS         conformance tolerance outside the time window
 * @param flagAfter        consecutive nonconforming reports before an intent is flagged
 * @param clearAfter       consecutive conforming reports before the flag is cleared
 * @param avoidance        whether avoidance commands are issued (false = detect-only baseline)
 * @param yieldGraceS      how long the right-of-way drone waits for the other to act before acting itself
 * @param resumeClearS     how long a conflict must stay clear before the drone resumes its plan
 * @param altMarginM       how far inside its own band a drone is sent when changing altitude
 * @param alertBufferHM    added to the horizontal minimum for conflict prediction (earlier warning)
 * @param alertBufferVM    added to the vertical minimum for conflict prediction
 */
public record TacticalSettings(
        SeparationMinima minima,
        double lookaheadS,
        double searchRadiusM,
        double maxReportAgeS,
        double horizontalTolM,
        double verticalTolM,
        double timeTolS,
        int flagAfter,
        int clearAfter,
        boolean avoidance,
        double yieldGraceS,
        double resumeClearS,
        double altMarginM,
        double alertBufferHM,
        double alertBufferVM) {

    public static final TacticalSettings DEFAULT = new TacticalSettings(
            SeparationMinima.DEFAULT, 30, 400, 3, 5, 5, 5, 3, 3, true, 5, 3, 3, 25, 5);

    public TacticalSettings withAvoidance(boolean on) {
        return new TacticalSettings(minima, lookaheadS, searchRadiusM, maxReportAgeS, horizontalTolM, verticalTolM,
                timeTolS, flagAfter, clearAfter, on, yieldGraceS, resumeClearS, altMarginM, alertBufferHM,
                alertBufferVM);
    }

    /** The volume conflicts are predicted against: the minima plus the alerting buffers. */
    public SeparationMinima alertMinima() {
        return new SeparationMinima(minima.horizontalM() + alertBufferHM, minima.verticalM() + alertBufferVM,
                minima.temporalS());
    }
}
