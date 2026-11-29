package io.utm.uss.config;

import io.utm.uss.planning.PlanningRules;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "utm.planning")
public record PlanningProperties(
        @DefaultValue("120") double maxAltitudeM,
        @DefaultValue("1h") Duration maxDuration,
        @DefaultValue("1m") Duration startTolerance,
        @DefaultValue("5m") Duration timeShiftStep,
        @DefaultValue("6") int maxTimeShifts,
        @DefaultValue("30") double altitudeStepM,
        @DefaultValue("2") int maxAltitudeShifts) {

    /** Weather fail-open lives with the weather settings, so it is passed in. */
    public PlanningRules toRules(boolean weatherFailOpen) {
        return new PlanningRules(maxAltitudeM, maxDuration, startTolerance, timeShiftStep,
                maxTimeShifts, altitudeStepM, maxAltitudeShifts, weatherFailOpen);
    }
}
