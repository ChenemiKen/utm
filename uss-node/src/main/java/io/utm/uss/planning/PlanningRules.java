package io.utm.uss.planning;

import java.time.Duration;

/**
 * Operator-independent planning policy.
 *
 * @param maxAltitudeM ceiling for any plan (120 m matches the common open-category limit)
 * @param startTolerance how far in the past a start time may be before the plan is invalid
 * @param timeShiftStep, maxTimeShifts alternatives tried: start later by step, 2*step, ... up to max
 * @param altitudeStepM, maxAltitudeShifts alternatives tried: shift the band up/down by step, 2*step, ...
 * @param weatherFailOpen if true, a plan is accepted (with a note) when no forecast is available
 */
public record PlanningRules(
        double maxAltitudeM,
        Duration maxDuration,
        Duration startTolerance,
        Duration timeShiftStep,
        int maxTimeShifts,
        double altitudeStepM,
        int maxAltitudeShifts,
        boolean weatherFailOpen) {

    public static final PlanningRules DEFAULT = new PlanningRules(
            120.0, Duration.ofHours(1), Duration.ofMinutes(1),
            Duration.ofMinutes(5), 6, 30.0, 2, false);
}
