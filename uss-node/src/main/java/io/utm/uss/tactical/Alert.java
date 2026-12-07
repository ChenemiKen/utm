package io.utm.uss.tactical;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Published to Kafka topic utm.alerts.
 *
 * @param reportAt          sim time of the telemetry report that triggered the alert
 * @param detectedAt        wall-clock time the USS raised it
 * @param detectionLatencyMs wall-clock time from the gateway sending the report to the alert (evaluation metric)
 */
public record Alert(
        String id,
        Type type,
        String ussId,
        String droneId,
        String intentId,
        String otherDroneId,
        String detail,
        Instant reportAt,
        Instant detectedAt,
        double detectionLatencyMs) {

    public enum Type {
        NONCONFORMING, CONFORMANCE_RESTORED, PREDICTED_CONFLICT, SEPARATION_LOSS, CONFLICT_CLEARED
    }

    static Alert of(Type type, String ussId, io.utm.common.model.TelemetryReport r, String other, String detail,
                    Instant now) {
        double latency = r.publishedAt() == null ? -1 : Duration.between(r.publishedAt(), now).toNanos() / 1e6;
        return new Alert(UUID.randomUUID().toString(), type, ussId, r.droneId(), r.intentId(), other, detail,
                r.timestamp(), now, latency);
    }
}
