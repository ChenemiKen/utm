"""
The gateway proper. For each drone it ties together:

    drone source (simulator now, PX4/MAVLink later) -> Remote ID encoder -> Kafka utm.telemetry
    and the drone's USS, which it tells when the flight activates (take-off) and ends (landed),
    plus tactical commands from utm.commands, which it hands to the drone.

All flights are driven by one tick loop rather than a thread per drone, so 20+ drones cost one
thread and runs are reproducible. Calls to the USS go through a small worker pool so a slow HTTP
round-trip never stalls telemetry for the other drones.
"""
from __future__ import annotations

import itertools
import json
import logging
import math
import time
from concurrent.futures import Executor, Future, ThreadPoolExecutor
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from typing import Protocol

from . import geo, metrics, remote_id
from .geo import Position
from .model import DroneSample, OperationalIntent, parse_instant
from .publisher import TelemetryPublisher

log = logging.getLogger(__name__)


class DroneSource(Protocol):
    """Anything that can report a drone's state at a given instant: the simulator or a MAVLink link."""

    def start(self) -> None: ...

    def step(self, now: datetime) -> DroneSample: ...

    def command(self, kind: str, target_alt_m: float | None = None) -> None: ...

    @property
    def done(self) -> bool: ...


class Lifecycle(Protocol):
    """The slice of the USS API the gateway needs (UssClient satisfies it)."""

    def activate(self, intent_id: str) -> OperationalIntent: ...

    def end(self, intent_id: str) -> OperationalIntent: ...


class CommandSource(Protocol):
    """Non-blocking source of utm.commands messages."""

    def poll(self) -> list[dict]: ...


class SimClock:
    """
    Simulation time. scale=1 is real time (use for experiments). scale>1 runs faster than the wall
    clock for development; every timestamp the gateway emits is sim time, so consumers stay
    consistent, but sim time then runs ahead of the services' own clocks.
    """

    def __init__(self, start: datetime | None = None, scale: float = 1.0):
        if scale <= 0:
            raise ValueError("scale must be positive")
        self.start = start or datetime.now(timezone.utc)
        self.scale = scale
        self._mono0 = time.monotonic()

    def now(self) -> datetime:
        return self.start + timedelta(seconds=(time.monotonic() - self._mono0) * self.scale)

    def wall_seconds(self, sim_seconds: float) -> float:
        return sim_seconds / self.scale


class _Inline(Executor):
    """Runs submitted calls immediately; makes Flight deterministic in unit tests."""

    def submit(self, fn, /, *args, **kwargs):
        f: Future = Future()
        try:
            f.set_result(fn(*args, **kwargs))
        except BaseException as e:
            f.set_exception(e)
        return f


def _retrying(call, attempts: int = 3):
    def go():
        for i in range(attempts):
            try:
                return call()
            except Exception:
                if i == attempts - 1:
                    raise
                time.sleep(0.2 * (i + 1))
    return go


@dataclass
class Flight:
    """One drone. Managed flights have an intent and a USS; unmanaged traffic has neither, only start_at."""

    drone_id: str
    uss_id: str
    intent: OperationalIntent | None
    source: DroneSource
    uss: Lifecycle | None
    source_name: str = "kinematic"
    executor: Executor = field(default_factory=_Inline)
    start_at: datetime | None = None

    # WAITING -> ACTIVATING -> FLYING -> ENDING -> FINISHED, or -> ABORTED if activation is refused
    state: str = "WAITING"
    seq: int = 0
    published: int = 0
    max_gap_s: float = 0.0
    error: str | None = None
    activated_at: datetime | None = None
    ended_at: datetime | None = None
    events: list[str] = field(default_factory=list)
    commands: list[tuple[str, float]] = field(default_factory=list)  # (type, issue -> apply latency ms)
    last_sample: DroneSample | None = None
    _pending: Future | None = None
    _last_report: datetime | None = None

    @property
    def managed(self) -> bool:
        return self.intent is not None and self.uss is not None

    @property
    def label(self) -> str:
        return self.intent.id[:8] if self.intent else "unmanaged"

    @property
    def finished(self) -> bool:
        return self.state in ("FINISHED", "ABORTED")

    def _start_time(self) -> datetime:
        return self.start_at if self.start_at is not None else self.intent.volume.time_start

    def tick(self, now: datetime, out: TelemetryPublisher) -> None:
        if self.state == "WAITING":
            self.source.step(now)  # keep the source's clock in step; nothing to report on the ground
            if now >= self._start_time():
                if not self.managed:
                    self.source.start()
                    self.state, self.activated_at = "FLYING", now
                    self._event(f"unmanaged flight started at {now:%H:%M:%S}")
                else:
                    self._pending = self.executor.submit(self.uss.activate, self.intent.id)
                    self.state = "ACTIVATING"
        if self.state == "ACTIVATING":
            if not self._pending.done():
                self.source.step(now)  # the drone waits on the ground until its USS confirms
                return
            if (e := self._pending.exception()) is not None:
                self._abort(f"activation refused: {e}")
                return
            self.source.start()
            self.state, self.activated_at = "FLYING", now
            self._event(f"activated at {now:%H:%M:%S}")
        if self.state == "FLYING":
            self._publish(self.source.step(now), out)
            if self.source.done:
                self.ended_at = now
                if self.managed:
                    self._pending = self.executor.submit(_retrying(lambda: self.uss.end(self.intent.id)))
                    self.state = "ENDING"
                else:
                    self.state = "FINISHED"
                    self._event(f"left the area at {now:%H:%M:%S}")
        if self.state == "ENDING" and self._pending.done():
            if (e := self._pending.exception()) is not None:
                self.error = f"landed but could not end intent: {e}"
                log.warning("%s: %s", self.drone_id, self.error)
            self.state = "FINISHED"
            self._event(f"landed and ended at {self.ended_at:%H:%M:%S}")

    def apply_command(self, cmd: dict) -> None:
        """Execute a utm.commands message addressed to this drone."""
        if self.state != "FLYING":
            return
        kind, alt = cmd.get("type", ""), cmd.get("targetAltM")
        self.source.command(kind, alt)
        latency = -1.0
        if cmd.get("issuedAt"):
            latency = (datetime.now(timezone.utc) - parse_instant(cmd["issuedAt"])).total_seconds() * 1000
        self.commands.append((kind, latency))
        metrics.COMMANDS_APPLIED.labels(kind).inc()
        if latency >= 0:
            metrics.COMMAND_LATENCY.observe(latency)
        self._event(f"command {kind}{'' if alt is None else f' to {alt:.0f} m'}: {cmd.get('reason', '')}")

    def _publish(self, sample: DroneSample, out: TelemetryPublisher) -> None:
        if self._last_report is not None:
            self.max_gap_s = max(self.max_gap_s, (sample.at - self._last_report).total_seconds())
        self._last_report = sample.at
        self.last_sample = sample
        self.seq += 1
        out.publish(remote_id.encode(sample, drone_id=self.drone_id, uss_id=self.uss_id,
                                     intent_id=self.intent.id if self.intent else None,
                                     seq=self.seq, source=self.source_name))
        self.published += 1
        metrics.GATEWAY_REPORTS.labels(self.source_name).inc()

    def _abort(self, reason: str) -> None:
        self.state, self.error = "ABORTED", reason
        self._event(reason)
        log.warning("%s: %s", self.drone_id, reason)

    def _event(self, text: str) -> None:
        self.events.append(text)
        log.info("%s [%s]: %s", self.drone_id, self.label, text)


class SeparationTracker:
    """
    Ground truth for the evaluation: after every tick, checks every pair of airborne drones against the
    separation minima using the positions the drones actually reported. Independent of the USS nodes,
    so it also counts violations the tactical layer missed.
    """

    def __init__(self, horizontal_m: float = 50.0, vertical_m: float = 15.0):
        self.h, self.v = horizontal_m, vertical_m
        self.min_h: dict[tuple[str, str], float] = {}  # closest horizontal approach while vertically too close
        self.violation_ticks: dict[tuple[str, str], int] = {}

    def observe(self, flights: list[Flight]) -> None:
        airborne = [f for f in flights if f.state == "FLYING" and f.last_sample and f.last_sample.airborne]
        for a, b in itertools.combinations(airborne, 2):
            sa, sb = a.last_sample.msg, b.last_sample.msg
            pa, pb = Position(sa.lat / 1e7, sa.lon / 1e7), Position(sb.lat / 1e7, sb.lon / 1e7)
            dv = abs(sa.relative_alt - sb.relative_alt) / 1000.0
            if dv >= self.v:
                continue
            dh = geo.haversine_m(pa, pb)
            key = tuple(sorted((a.drone_id, b.drone_id)))
            self.min_h[key] = min(dh, self.min_h.get(key, math.inf))
            metrics.SEPARATION_MIN_M.set(min(self.min_h.values()))
            if dh < self.h:
                self.violation_ticks[key] = self.violation_ticks.get(key, 0) + 1
                metrics.SEPARATION_VIOLATION_TICKS.inc()

    def to_dict(self) -> dict:
        return {
            "horizontal_m": self.h, "vertical_m": self.v,
            "violation_ticks": sum(self.violation_ticks.values()),
            "pairs_violated": len(self.violation_ticks),
            "min_horizontal_m": min(self.min_h.values()) if self.min_h else None,
            "pairs": [{"a": k[0], "b": k[1], "min_horizontal_m": round(d, 2),
                       "violation_ticks": self.violation_ticks.get(k, 0)}
                      for k, d in sorted(self.min_h.items(), key=lambda kv: kv[1])],
        }

    def report(self) -> str:
        if not self.min_h:
            return "separation: no pair was ever within the vertical minimum"
        lines = [f"separation (H {self.h:.0f} m / V {self.v:.0f} m): "
                 f"{sum(self.violation_ticks.values())} violation tick(s) across {len(self.violation_ticks)} pair(s)"]
        for key, d in sorted(self.min_h.items(), key=lambda kv: kv[1])[:10]:
            ticks = self.violation_ticks.get(key, 0)
            lines.append(f"  {key[0]} / {key[1]}: closest {d:.0f} m at <{self.v:.0f} m vertical"
                         f"{f', VIOLATED for {ticks} tick(s)' if ticks else ''}")
        return "\n".join(lines)


def lifecycle_pool(n_flights: int) -> ThreadPoolExecutor:
    return ThreadPoolExecutor(max_workers=min(16, max(2, n_flights)), thread_name_prefix="uss-call")


def run(flights: list[Flight], out: TelemetryPublisher, clock: SimClock, rate_hz: float = 1.0,
        max_wall_s: float | None = None, commands: CommandSource | None = None,
        tracker: SeparationTracker | None = None) -> int:
    """
    Tick every flight at `rate_hz` of sim time until all have finished (or max_wall_s elapses).
    Returns how many ticks overran their period (the gateway itself could not keep up).
    """
    by_drone = {f.drone_id: f for f in flights}
    period_wall = clock.wall_seconds(1.0 / rate_hz)
    started = time.monotonic()
    next_tick = started
    overruns = 0
    def drain_commands() -> None:
        if commands is not None:
            for cmd in commands.poll():
                f = by_drone.get(cmd.get("droneId"))
                if f is not None:
                    f.apply_command(cmd)

    while not all(f.finished for f in flights):
        drain_commands()
        now = clock.now()
        for f in flights:
            f.tick(now, out)
        if tracker is not None:
            tracker.observe(flights)
        for state in ("WAITING", "ACTIVATING", "FLYING", "ENDING", "FINISHED", "ABORTED"):
            metrics.FLIGHTS.labels(state).set(sum(1 for f in flights if f.state == state))
        if max_wall_s is not None and time.monotonic() - started > max_wall_s:
            log.warning("stopping: max wall time %.0fs reached", max_wall_s)
            break
        next_tick += period_wall
        delay = next_tick - time.monotonic()
        if delay > 0:
            # Wait for the next tick in short slices, applying commands as they arrive: polling only once
            # per tick would add up to a full telemetry period (1 s) of command latency.
            while (remaining := next_tick - time.monotonic()) > 0:
                time.sleep(min(0.02, remaining))
                drain_commands()
        else:
            overruns += 1
            next_tick = time.monotonic()  # fell behind (overloaded): don't try to catch up in a burst
    if overruns:
        log.warning("tick loop overran its period %d time(s); telemetry rate fell below %.1f Hz", overruns, rate_hz)
    out.flush()
    return overruns


def flight_dict(f: Flight) -> dict:
    return {
        "drone_id": f.drone_id, "uss_id": f.uss_id, "intent_id": f.intent.id if f.intent else None,
        "managed": f.managed, "state": f.state, "published": f.published, "max_gap_s": round(f.max_gap_s, 3),
        "error": f.error,
        "activated_at": f.activated_at.isoformat() if f.activated_at else None,
        "ended_at": f.ended_at.isoformat() if f.ended_at else None,
        "commands": [{"type": t, "latency_ms": round(ms, 2)} for t, ms in f.commands],
    }


def summary(flights: list[Flight]) -> str:
    lines = [f"{'drone':<10} {'uss':<6} {'intent':<9} {'state':<9} {'reports':>7} {'max gap':>8} {'cmds':>4}  note"]
    for f in flights:
        lines.append(f"{f.drone_id:<10} {f.uss_id:<6} {f.label:<9} {f.state:<9} {f.published:>7} "
                     f"{f.max_gap_s:>7.1f}s {len(f.commands):>4}  {f.error or ''}")
    lat = [ms for f in flights for _, ms in f.commands if ms >= 0]
    if lat:
        lines.append(f"command latency (USS issue -> drone): median {sorted(lat)[len(lat) // 2]:.0f} ms, max {max(lat):.0f} ms")
    return "\n".join(lines)


class KafkaCommandSource:
    """Consumes utm.commands without blocking the tick loop."""

    def __init__(self, bootstrap: str = "localhost:9092", topic: str = "utm.commands"):
        import uuid

        from confluent_kafka import Consumer

        self.consumer = Consumer({
            "bootstrap.servers": bootstrap,
            "group.id": f"utm-gateway-{uuid.uuid4().hex[:8]}",  # every gateway sees every command
            "auto.offset.reset": "latest",
            "enable.auto.commit": False,
        })
        self.consumer.subscribe([topic])

    def wait_ready(self, timeout_s: float = 15.0) -> bool:
        """Block until partitions are assigned, so commands issued right after take-off are not missed."""
        deadline = time.monotonic() + timeout_s
        while time.monotonic() < deadline:
            self.consumer.poll(0.2)
            if self.consumer.assignment():
                return True
        return False

    def poll(self) -> list[dict]:
        out = []
        for m in self.consumer.consume(num_messages=100, timeout=0):
            if m.error():
                continue
            try:
                out.append(json.loads(m.value()))
            except ValueError:
                log.warning("skipping malformed command")
        return out

    def close(self) -> None:
        self.consumer.close()
