"""
Records utm.alerts and utm.commands for one run: every message whose drone belongs to the run (drone ids
carry a per-run prefix). Alerts carry the USS-measured detection latency (gateway send -> alert raised),
so these are exact per-event values rather than histogram estimates.
"""
from __future__ import annotations

import json
import math
import threading
import time
import uuid


class Recorder:
    def __init__(self, prefix: str, bootstrap: str = "localhost:9092",
                 topics: tuple[str, ...] = ("utm.alerts", "utm.commands")):
        from confluent_kafka import Consumer

        self.prefix = prefix
        self.messages: dict[str, list[dict]] = {t: [] for t in topics}
        self._consumer = Consumer({
            "bootstrap.servers": bootstrap,
            "group.id": f"utm-eval-{uuid.uuid4().hex[:8]}",
            "auto.offset.reset": "latest",
            "enable.auto.commit": False,
        })
        self._consumer.subscribe(list(topics))
        self._stop = threading.Event()
        self._thread = threading.Thread(target=self._loop, name="recorder", daemon=True)

    def start(self, ready_timeout_s: float = 20.0) -> None:
        deadline = time.monotonic() + ready_timeout_s
        while not self._consumer.assignment() and time.monotonic() < deadline:
            self._consumer.poll(0.2)
        if not self._consumer.assignment():
            raise RuntimeError("recorder: no partitions assigned (is Kafka up?)")
        self._thread.start()

    def _loop(self) -> None:
        while not self._stop.is_set():
            for m in self._consumer.consume(num_messages=200, timeout=0.2):
                if m.error():
                    continue
                try:
                    body = json.loads(m.value())
                except ValueError:
                    continue
                if str(body.get("droneId", "")).startswith(self.prefix):
                    self.messages[m.topic()].append(body)

    def stop(self, drain_s: float = 2.0) -> None:
        time.sleep(drain_s)  # late alerts/commands for the last reports
        self._stop.set()
        self._thread.join(timeout=5)
        self._consumer.close()

    @property
    def alerts(self) -> list[dict]:
        return self.messages.get("utm.alerts", [])

    @property
    def commands(self) -> list[dict]:
        return self.messages.get("utm.commands", [])


def summarise_alerts(alerts: list[dict], commands: list[dict]) -> dict:
    """Counts by type and the detection latency distribution (exact, from the alert payloads)."""
    by_type: dict[str, int] = {}
    for a in alerts:
        by_type[a.get("type", "?")] = by_type.get(a.get("type", "?"), 0) + 1
    cmd_types: dict[str, int] = {}
    for c in commands:
        cmd_types[c.get("type", "?")] = cmd_types.get(c.get("type", "?"), 0) + 1
    lat = sorted(a["detectionLatencyMs"] for a in alerts
                 if a.get("type") in ("PREDICTED_CONFLICT", "SEPARATION_LOSS", "NONCONFORMING")
                 and (a.get("detectionLatencyMs") or -1) >= 0)
    return {"alerts_by_type": by_type, "commands_by_type": cmd_types,
            "commanded_drones": sorted({c.get("droneId") for c in commands}),
            "detection_latency_ms": exact_stats(lat)}


def exact_stats(values: list[float]) -> dict:
    v = sorted(values)
    if not v:
        return {"count": 0, "mean": None, "p50": None, "p95": None, "p99": None, "max": None}

    def pct(q: float) -> float:  # nearest-rank
        return v[min(len(v) - 1, max(0, math.ceil(q * len(v)) - 1))]

    return {"count": len(v), "mean": sum(v) / len(v), "p50": pct(0.5), "p95": pct(0.95), "p99": pct(0.99),
            "max": v[-1]}
