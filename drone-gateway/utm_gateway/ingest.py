"""
Live-state ingester: consumes utm.telemetry and keeps the latest position of every drone in Redis.

Redis layout
    utm:live:geo            GEO set, member = droneId          -> GEOSEARCH nearest-neighbour queries
    utm:live:drone:{id}     hash with the latest Remote ID report (+ ingestLatencyMs), TTL'd
    utm:live:seen           sorted set droneId -> last ingest (epoch s); used to prune stale GEO members,
                            because members of a GEO set cannot expire individually

Kept separate from the gateway on purpose: the gateway only publishes to Kafka, so any number of
consumers (this one, USS conformance monitors in Phase 4, the dashboard) read the same stream.
"""
from __future__ import annotations

import json
import logging
import statistics
import time
from datetime import datetime, timezone

from . import metrics
from .model import parse_instant

log = logging.getLogger(__name__)

GEO_KEY = "utm:live:geo"
SEEN_KEY = "utm:live:seen"
DRONE_KEY = "utm:live:drone:{}"


def to_redis_ops(report: dict, now: datetime, ttl_s: int):
    """Pure function: the Redis writes for one report. Returned as data so it can be unit-tested."""
    drone = report["droneId"]
    latency_ms = (now - parse_instant(report["publishedAt"])).total_seconds() * 1000.0
    fields = {k: ("" if v is None else str(v)) for k, v in report.items()}
    fields["ingestLatencyMs"] = f"{latency_ms:.1f}"
    return [
        ("geoadd", GEO_KEY, (report["lon"], report["lat"], drone)),
        ("hset", DRONE_KEY.format(drone), fields),
        ("expire", DRONE_KEY.format(drone), ttl_s),
        ("zadd", SEEN_KEY, {drone: now.timestamp()}),
    ], latency_ms


def apply_ops(pipe, ops) -> None:
    for op, key, arg in ops:
        if op == "geoadd":
            pipe.geoadd(key, arg)
        elif op == "hset":
            pipe.hset(key, mapping=arg)
        elif op == "expire":
            pipe.expire(key, arg)
        elif op == "zadd":
            pipe.zadd(key, arg)


def prune(r, now_s: float, ttl_s: int) -> int:
    stale = r.zrangebyscore(SEEN_KEY, "-inf", now_s - ttl_s)
    if stale:
        pipe = r.pipeline()
        pipe.zrem(GEO_KEY, *stale)
        pipe.zrem(SEEN_KEY, *stale)
        pipe.execute()
    return len(stale)


def run(bootstrap: str = "localhost:9092", redis_url: str = "redis://localhost:6379/0",
        topic: str = "utm.telemetry", group: str = "utm-live-state", ttl_s: int = 10,
        stats_every_s: float = 10.0, metrics_port: int | None = 9101) -> None:
    import redis
    from confluent_kafka import Consumer

    r = redis.Redis.from_url(redis_url, decode_responses=True)
    consumer = Consumer({
        "bootstrap.servers": bootstrap,
        "group.id": group,
        "auto.offset.reset": "latest",  # live state: old positions are useless
        "enable.auto.commit": True,
    })
    consumer.subscribe([topic])
    if metrics_port:
        metrics.serve(metrics_port)
    log.info("ingesting %s -> %s (ttl %ss)", topic, redis_url, ttl_s)

    latencies: list[float] = []
    count, last_stats, last_prune = 0, time.monotonic(), time.monotonic()
    backoff = 0.5
    try:
        while True:
            try:
                count, last_stats, last_prune = _cycle(consumer, r, ttl_s, latencies, count, last_stats,
                                                       last_prune, stats_every_s)
                backoff = 0.5
            except redis.RedisError as e:
                # Redis restarting or Docker paused: keep the process alive and retry. Reports that arrive
                # meanwhile are dropped, which is fine for live state (the next report supersedes them).
                metrics.REDIS_ERRORS.inc()
                log.warning("redis unavailable (%s); retrying in %.1fs", e, backoff)
                time.sleep(backoff)
                backoff = min(backoff * 2, 10.0)
    except KeyboardInterrupt:
        pass
    finally:
        consumer.close()


def _cycle(consumer, r, ttl_s, latencies, count, last_stats, last_prune, stats_every_s):
    """One consume -> Redis round plus periodic pruning and stats. Returns the updated counters."""
    # consume() blocks until the batch is full OR the timeout passes, so a long timeout adds
    # straight to latency at low message rates. 20 ms keeps it negligible.
    msgs = consumer.consume(num_messages=500, timeout=0.02)
    if msgs:
        pipe = r.pipeline(transaction=False)
        now = datetime.now(timezone.utc)
        for m in msgs:
            if m.error():
                log.warning("kafka error: %s", m.error())
                continue
            try:
                ops, latency = to_redis_ops(json.loads(m.value()), now, ttl_s)
            except (ValueError, KeyError) as e:
                log.warning("skipping malformed report: %s", e)
                continue
            apply_ops(pipe, ops)
            latencies.append(latency)
            metrics.INGEST_LATENCY.observe(latency)
            metrics.INGEST_REPORTS.inc()
            count += 1
        pipe.execute()
    mono = time.monotonic()
    if mono - last_prune >= 1.0:
        pruned = prune(r, time.time(), ttl_s)
        if pruned:
            log.info("pruned %d stale drone(s)", pruned)
        metrics.LIVE_DRONES.set(r.zcard(GEO_KEY))
        last_prune = mono
    if mono - last_stats >= stats_every_s:
        if latencies:
            q = statistics.quantiles(latencies, n=20) if len(latencies) > 1 else [latencies[0]] * 19
            log.info("%.1f msg/s, latency p50 %.1f ms p95 %.1f ms, live drones %d",
                     count / (mono - last_stats), statistics.median(latencies), q[18], r.zcard(GEO_KEY))
        latencies.clear()
        count, last_stats = 0, mono
    return count, last_stats, last_prune
