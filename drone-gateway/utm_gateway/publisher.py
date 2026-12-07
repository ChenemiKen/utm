"""Where Remote ID reports go: Kafka topic utm.telemetry, keyed by drone id so each drone stays ordered."""
from __future__ import annotations

import json
import logging
from typing import Protocol

log = logging.getLogger(__name__)

TELEMETRY_TOPIC = "utm.telemetry"


class TelemetryPublisher(Protocol):
    def publish(self, report: dict) -> None: ...

    def flush(self, timeout_s: float = 10.0) -> int: ...


class KafkaTelemetryPublisher:
    def __init__(self, bootstrap: str = "localhost:9092", topic: str = TELEMETRY_TOPIC):
        from confluent_kafka import Producer  # imported lazily so unit tests need no broker library

        self.topic = topic
        self.delivered = 0
        self.failed = 0
        self.producer = Producer({
            "bootstrap.servers": bootstrap,
            "linger.ms": 5,  # small batching window; keeps latency low at 1 Hz x N drones
            "enable.idempotence": True,
            "client.id": "utm-drone-gateway",
        })

    def _on_delivery(self, err, _msg) -> None:
        if err is None:
            self.delivered += 1
        else:
            self.failed += 1
            log.warning("telemetry delivery failed: %s", err)

    def publish(self, report: dict) -> None:
        payload = json.dumps(report, separators=(",", ":")).encode()
        while True:
            try:
                self.producer.produce(self.topic, key=report["droneId"], value=payload, on_delivery=self._on_delivery)
                break
            except BufferError:  # local queue full: let the broker drain it, then retry
                self.producer.poll(0.1)
        self.producer.poll(0)

    def flush(self, timeout_s: float = 10.0) -> int:
        return self.producer.flush(timeout_s)


class ListTelemetryPublisher:
    """In-memory publisher for tests and dry runs."""

    def __init__(self):
        self.reports: list[dict] = []

    def publish(self, report: dict) -> None:
        self.reports.append(report)

    def flush(self, timeout_s: float = 10.0) -> int:
        return 0
