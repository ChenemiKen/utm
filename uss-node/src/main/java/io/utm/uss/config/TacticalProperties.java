package io.utm.uss.config;

import io.utm.common.model.SeparationMinima;
import io.utm.uss.tactical.TacticalSettings;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** utm.tactical.* — see {@link TacticalSettings} for what each value means. */
@ConfigurationProperties(prefix = "utm.tactical")
public record TacticalProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("true") boolean avoidance,
        @DefaultValue("utm.telemetry") String telemetryTopic,
        @DefaultValue("utm.alerts") String alertsTopic,
        @DefaultValue("utm.commands") String commandsTopic,
        @DefaultValue("50") double horizontalM,
        @DefaultValue("15") double verticalM,
        @DefaultValue("30") double lookaheadS,
        @DefaultValue("400") double searchRadiusM,
        @DefaultValue("3") double maxReportAgeS,
        @DefaultValue("5") double horizontalTolM,
        @DefaultValue("5") double verticalTolM,
        @DefaultValue("5") double timeTolS,
        @DefaultValue("3") int flagAfter,
        @DefaultValue("3") int clearAfter,
        @DefaultValue("5") double yieldGraceS,
        @DefaultValue("3") double resumeClearS,
        @DefaultValue("3") double altMarginM,
        @DefaultValue("25") double alertBufferHM,
        @DefaultValue("5") double alertBufferVM) {

    public TacticalSettings toSettings() {
        return new TacticalSettings(new SeparationMinima(horizontalM, verticalM, 0), lookaheadS, searchRadiusM,
                maxReportAgeS, horizontalTolM, verticalTolM, timeTolS, flagAfter, clearAfter, avoidance,
                yieldGraceS, resumeClearS, altMarginM, alertBufferHM, alertBufferVM);
    }
}
