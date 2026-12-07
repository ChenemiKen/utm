package io.utm.uss.integration;

import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.utm.common.model.TelemetryReport;
import io.utm.uss.tactical.Alert;
import io.utm.uss.tactical.Command;
import io.utm.uss.tactical.TacticalService;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Kafka side of the tactical layer: consumes utm.telemetry, publishes to utm.alerts and utm.commands.
 * Each USS uses its own consumer group so every node sees the full telemetry stream.
 */
public class KafkaTactical implements TacticalService.Outbox {

    private static final Logger log = LoggerFactory.getLogger(KafkaTactical.class);

    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper json;
    private final String alertsTopic;
    private final String commandsTopic;
    private final MeterRegistry metrics;
    private final Timer processing;
    private final DistributionSummary consumeLatency;
    private final DistributionSummary detectionLatency;
    private TacticalService tactical;
    private String ownUss;

    public KafkaTactical(KafkaTemplate<String, String> kafka, JsonMapper json, String alertsTopic, String commandsTopic,
                         MeterRegistry metrics) {
        this.kafka = kafka;
        this.metrics = metrics;
        this.processing = Timer.builder("utm.tactical.processing")
                .description("Time to run conformance, proximity and avoidance for one report")
                .publishPercentileHistogram().register(metrics);
        this.consumeLatency = DistributionSummary.builder("utm.telemetry.consume.latency")
                .description("Gateway send -> this USS consumes the report (ms)").baseUnit("milliseconds")
                .publishPercentileHistogram().minimumExpectedValue(1.0).maximumExpectedValue(10_000.0)
                .register(metrics);
        this.detectionLatency = DistributionSummary.builder("utm.alert.detection.latency")
                .description("Gateway send of the triggering report -> alert raised (ms)").baseUnit("milliseconds")
                .publishPercentileHistogram().minimumExpectedValue(1.0).maximumExpectedValue(10_000.0)
                .register(metrics);
        // the telemetry schema carries fields this node does not map (schema, source, altMslM...)
        this.json = json.rebuild().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();
        this.alertsTopic = alertsTopic;
        this.commandsTopic = commandsTopic;
    }

    public void bind(TacticalService tactical, String ownUss) {
        this.tactical = tactical;
        this.ownUss = ownUss;
    }

    @KafkaListener(
            id = "tactical-telemetry",
            topics = "${utm.tactical.telemetry-topic:utm.telemetry}",
            groupId = "uss-${utm.uss.id}-tactical",
            autoStartup = "${utm.tactical.enabled:true}",
            properties = "auto.offset.reset=latest")
    public void onTelemetry(String payload) {
        TelemetryReport report;
        try {
            report = json.readValue(payload, TelemetryReport.class);
        } catch (RuntimeException e) {
            log.warn("skipping malformed telemetry: {}", e.getMessage());
            return;
        }
        if (report.publishedAt() != null) {
            consumeLatency.record(Duration.between(report.publishedAt(), Instant.now()).toNanos() / 1e6);
        }
        metrics.counter("utm.telemetry.consumed", "own", String.valueOf(ownUss != null && ownUss.equals(report.ussId())))
                .increment();
        try {
            processing.record(() -> tactical.onReport(report));
        } catch (RuntimeException e) {
            log.error("tactical processing failed for {}", report.droneId(), e);
        }
    }

    @Override
    public void alert(Alert alert) {
        metrics.counter("utm.alerts", "type", alert.type().name()).increment();
        if (alert.detectionLatencyMs() >= 0) {
            detectionLatency.record(alert.detectionLatencyMs());
        }
        send(alertsTopic, alert.droneId(), alert);
        log.info("ALERT {} {} {} {}", alert.type(), alert.droneId(),
                alert.otherDroneId() == null ? "" : "vs " + alert.otherDroneId(), alert.detail());
    }

    @Override
    public void command(Command command) {
        metrics.counter("utm.commands", "type", command.type().name()).increment();
        send(commandsTopic, command.droneId(), command);
    }

    private void send(String topic, String key, Object value) {
        try {
            kafka.send(topic, key, json.writeValueAsString(value)).whenComplete((r, e) -> {
                if (e != null) {
                    log.error("failed to publish to {}", topic, e);
                }
            });
        } catch (RuntimeException e) {
            log.error("failed to serialise for {}", topic, e);
        }
    }
}
