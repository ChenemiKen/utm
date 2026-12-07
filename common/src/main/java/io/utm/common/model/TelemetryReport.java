package io.utm.common.model;

import java.time.Instant;

/**
 * One Remote ID-style position report from Kafka topic utm.telemetry (schema utm.telemetry.v1,
 * produced by the drone gateway). Only the fields the USS nodes use are mapped.
 *
 * @param intentId        null for an unmanaged drone that has no operational intent
 * @param trackDeg        direction of travel, degrees from true north; null when unknown (hovering)
 * @param verticalSpeedMs positive up
 * @param publishedAt     wall-clock time the gateway sent the report, for latency measurement
 */
public record TelemetryReport(
        String droneId,
        String ussId,
        String intentId,
        long seq,
        Instant timestamp,
        double lat,
        double lon,
        double heightAglM,
        double speedMs,
        Double trackDeg,
        double verticalSpeedMs,
        String operationalStatus,
        String phase,
        Instant publishedAt) {

    public boolean airborne() {
        return "Airborne".equals(operationalStatus);
    }

    /** True if the drone flies under an operational intent managed by some USS. */
    public boolean managed() {
        return intentId != null && !intentId.isBlank();
    }

    /** Horizontal velocity as {east, north} in m/s. */
    public double[] velocityEastNorth() {
        if (trackDeg == null) {
            return new double[] {0, 0};
        }
        double t = Math.toRadians(trackDeg);
        return new double[] {speedMs * Math.sin(t), speedMs * Math.cos(t)};
    }
}
