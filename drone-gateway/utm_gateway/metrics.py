"""
Prometheus metrics for the Python processes. Scraped by the Prometheus in docker-compose:
ingester on :9101, gateway/scenario runner on :9102 (only while a scenario runs).
"""
from __future__ import annotations

import logging

from prometheus_client import Counter, Gauge, Histogram, start_http_server

log = logging.getLogger(__name__)

# milliseconds; dense at the low end where local latencies sit
LATENCY_BUCKETS_MS = (1, 2, 5, 10, 20, 35, 50, 75, 100, 150, 250, 500, 1000, 2500, 5000)

# ---- ingester ----------------------------------------------------------------------------------------
INGEST_REPORTS = Counter("utm_ingest_reports_total", "Telemetry reports written to Redis live state")
INGEST_LATENCY = Histogram("utm_ingest_latency_ms", "Gateway send -> report in Redis (ms)", buckets=LATENCY_BUCKETS_MS)
LIVE_DRONES = Gauge("utm_live_drones", "Drones currently in the Redis live-state GEO set")
REDIS_ERRORS = Counter("utm_ingest_redis_errors_total", "Redis failures the ingester retried")

# ---- gateway / scenario runner ------------------------------------------------------------------------
GATEWAY_REPORTS = Counter("utm_gateway_reports_total", "Remote ID reports published", ["source"])
COMMAND_LATENCY = Histogram("utm_gateway_command_latency_ms", "USS issued command -> applied to drone (ms)",
                            buckets=LATENCY_BUCKETS_MS)
COMMANDS_APPLIED = Counter("utm_gateway_commands_total", "Tactical commands applied", ["type"])
FLIGHTS = Gauge("utm_gateway_flights", "Flights by gateway state", ["state"])
SEPARATION_VIOLATION_TICKS = Counter("utm_separation_violation_ticks_total",
                                     "Ground truth: drone-pair ticks inside both separation minima")
SEPARATION_MIN_M = Gauge("utm_separation_min_horizontal_m",
                         "Ground truth: smallest horizontal distance so far between any pair within the vertical minimum")
SEPARATION_MIN_M.set(float("nan"))  # "no pair observed yet", not 0 m (which would read as a collision)


def serve(port: int) -> bool:
    try:
        start_http_server(port)
        log.info("metrics on :%d/metrics", port)
        return True
    except OSError as e:  # port taken (e.g. two scenario runs at once): run without metrics
        log.warning("metrics port %d unavailable (%s); continuing without metrics", port, e)
        return False
