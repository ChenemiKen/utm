package io.utm.common.model;

import java.time.Instant;

/** Published to Kafka topic utm.intents whenever an intent is created or changes state. */
public record IntentEvent(IntentEventType type, OperationalIntent intent, Instant occurredAt) {}
