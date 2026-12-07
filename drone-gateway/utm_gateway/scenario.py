"""
Multi-drone scenarios: generate plans, submit them to the USS nodes, fly the accepted ones.

Layouts
    grid    N separate volumes on a grid (300 m pitch, 150 m squares): all should be ACCEPTED.
    shared  every drone asks for the SAME volume: the first gets it, the rest are offered later
            slots, which this runner accepts. Exercises strategic deconfliction under contention.

The default origin sits south-west of the illustrative DEMO-NFZ-1 zone so grids of up to ~25
drones stay clear of it.
"""
from __future__ import annotations

import logging
import math
import time
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone

from . import geo
from .geo import Position
from .model import OperationalIntent, Volume4D
from .uss_client import UssClient

log = logging.getLogger(__name__)

DEFAULT_ORIGIN = Position(51.4900, -0.1400)


def square(origin: Position, east_m: float, north_m: float, side_m: float) -> list[Position]:
    return [geo.from_local(origin, east_m, north_m), geo.from_local(origin, east_m + side_m, north_m),
            geo.from_local(origin, east_m + side_m, north_m + side_m), geo.from_local(origin, east_m, north_m + side_m)]


def grid_volumes(n: int, start: datetime, duration: timedelta, origin: Position = DEFAULT_ORIGIN,
                 pitch_m: float = 300.0, side_m: float = 150.0, alt=(50.0, 100.0)) -> list[Volume4D]:
    cols = math.ceil(math.sqrt(n))
    return [Volume4D(square(origin, (i % cols) * pitch_m, (i // cols) * pitch_m, side_m),
                     alt[0], alt[1], start, start + duration) for i in range(n)]


def shared_volumes(n: int, start: datetime, duration: timedelta, origin: Position = DEFAULT_ORIGIN,
                   side_m: float = 150.0, alt=(50.0, 100.0)) -> list[Volume4D]:
    v = Volume4D(square(origin, 0, 0, side_m), alt[0], alt[1], start, start + duration)
    return [v] * n


@dataclass
class Booking:
    drone_id: str
    uss: UssClient
    uss_id: str
    intent: OperationalIntent | None
    outcome: str
    plan_ms: list[float] = field(default_factory=list)  # client-side round trip of each submission


def book(volumes: list[Volume4D], uss_urls: list[str], accept_alternatives: bool = True,
         prefix: str = "drone", concurrency: int = 1, max_alternatives: int = 1) -> list[Booking]:
    """
    Submit each volume to a USS (round-robin). Takes offered alternatives, up to max_alternatives in a row
    (suggestions are not reserved, so under contention a concurrent request can take one first).
    concurrency > 1 submits that many plans at once (contention experiments); results keep input order.
    """
    clients = [UssClient(u) for u in uss_urls]

    def one(i: int, vol: Volume4D) -> Booking:
        uss = clients[i % len(clients)]
        drone = f"{prefix}-{i + 1:02d}"
        times: list[float] = []

        def submit(v: Volume4D):
            t0 = time.perf_counter()
            try:
                return uss.submit(drone, v)
            finally:
                times.append((time.perf_counter() - t0) * 1000)

        try:
            res = submit(vol)
            outcome = res.status
            taken = 0
            while (res.status == "ALTERNATIVE_OFFERED" and accept_alternatives and res.suggestion
                   and taken < max_alternatives):
                res = submit(res.suggestion)  # may race with another plan; then a new one may be offered
                taken += 1
                outcome = f"ALTERNATIVE->{res.status}" if taken == 1 else f"ALTERNATIVEx{taken}->{res.status}"
        except Exception as e:  # USS down or timing out: a result, not a crash
            log.warning("%s via %s: %s", drone, uss.base_url, e)
            return Booking(drone, uss, "?", None, f"ERROR: {type(e).__name__}", times)
        log.info("%s via %s: %s %s", drone, uss.base_url, outcome, "; ".join(res.notes))
        return Booking(drone, uss, res.intent.uss_id if res.intent else "?", res.intent, outcome, times)

    if concurrency <= 1:
        return [one(i, v) for i, v in enumerate(volumes)]
    with ThreadPoolExecutor(max_workers=concurrency, thread_name_prefix="book") as pool:
        return list(pool.map(lambda iv: one(*iv), enumerate(volumes)))


def default_start(lead: timedelta = timedelta(seconds=20)) -> datetime:
    """A start time just ahead of now, rounded up to the whole second."""
    t = datetime.now(timezone.utc) + lead
    return t.replace(microsecond=0) + timedelta(seconds=1)


def corridor_volume(start: datetime, duration: timedelta, origin: Position = DEFAULT_ORIGIN,
                    length_m: float = 400.0, width_m: float = 60.0, alt=(50.0, 100.0)) -> Volume4D:
    """An east-west corridor; the simulator flies laps along it."""
    ring = [geo.from_local(origin, 0, 0), geo.from_local(origin, length_m, 0),
            geo.from_local(origin, length_m, width_m), geo.from_local(origin, 0, width_m)]
    return Volume4D(ring, alt[0], alt[1], start, start + duration)


@dataclass(frozen=True)
class Intruder:
    """Unmanaged traffic for the head-on scenario: enters from the corridor's far end, flying west along it."""

    start: Position
    bearing_deg: float
    speed_ms: float
    alt_m: float
    duration_s: float
    delay_s: float  # after the managed window opens (lets the managed drone finish climbing)


def head_on_intruder(volume: Volume4D, alt_m: float = 75.0, speed_ms: float = 10.0,
                     delay_s: float = 40.0, overshoot_m: float = 300.0) -> Intruder:
    origin = volume.footprint[0]
    pts = [geo.to_local(origin, p) for p in volume.footprint]
    max_x = max(x for x, _ in pts)
    mid_y = sum(y for _, y in pts) / len(pts)
    start = geo.from_local(origin, max_x + overshoot_m, mid_y)
    length = max_x + 2 * overshoot_m
    return Intruder(start, 270.0, speed_ms, alt_m, length / speed_ms, delay_s)


def deviation_target(victim: Volume4D, inset: float = 0.25) -> Position:
    """The first circuit waypoint of the victim's mission: the victim passes it every lap."""
    origin = victim.footprint[0]
    ring = [geo.to_local(origin, p) for p in victim.footprint]
    cx, cy = geo.centroid(ring)
    x, y = ring[0]
    return geo.from_local(origin, cx + (x - cx) * (1 - inset), cy + (y - cy) * (1 - inset))
