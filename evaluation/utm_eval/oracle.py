"""
Independent check of the strategic safety invariant: no two accepted operational intents conflict.

Re-implemented here from the definition (time windows padded by the temporal buffer overlap, altitude
bands padded by the vertical minimum overlap, footprints closer than the horizontal minimum), with
its own planar geometry, rather than by calling the system's SQL or Java predicate, so a bug shared
by those two cannot hide a double booking.
"""
from __future__ import annotations

import itertools
import math
from dataclasses import dataclass
from datetime import timedelta

from utm_gateway import geo
from utm_gateway.model import Volume4D

Point = tuple[float, float]


@dataclass(frozen=True)
class Minima:
    horizontal_m: float = 50.0
    vertical_m: float = 15.0
    temporal_s: float = 30.0


def _seg_point_dist(p: Point, a: Point, b: Point) -> float:
    ax, ay = a
    bx, by = b
    dx, dy = bx - ax, by - ay
    L2 = dx * dx + dy * dy
    t = 0.0 if L2 == 0 else max(0.0, min(1.0, ((p[0] - ax) * dx + (p[1] - ay) * dy) / L2))
    return math.hypot(p[0] - (ax + t * dx), p[1] - (ay + t * dy))


def _orient(a: Point, b: Point, c: Point) -> float:
    return (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0])


def _segments_cross(a: Point, b: Point, c: Point, d: Point) -> bool:
    o1, o2, o3, o4 = _orient(a, b, c), _orient(a, b, d), _orient(c, d, a), _orient(c, d, b)
    return (o1 * o2 <= 0) and (o3 * o4 <= 0) and not (o1 == o2 == o3 == o4 == 0)


def _inside(p: Point, poly: list[Point]) -> bool:
    inside = False
    for (x1, y1), (x2, y2) in zip(poly, poly[1:] + poly[:1]):
        if (y1 > p[1]) != (y2 > p[1]) and p[0] < x1 + (p[1] - y1) * (x2 - x1) / (y2 - y1):
            inside = not inside
    return inside


def polygon_distance_m(a: list[Point], b: list[Point]) -> float:
    """0 if the polygons touch or overlap, otherwise the smallest edge-to-edge distance."""
    ea, eb = list(zip(a, a[1:] + a[:1])), list(zip(b, b[1:] + b[:1]))
    if any(_segments_cross(p, q, r, s) for p, q in ea for r, s in eb) or _inside(a[0], b) or _inside(b[0], a):
        return 0.0
    return min(min(_seg_point_dist(p, r, s) for p in a for r, s in eb),
               min(_seg_point_dist(p, r, s) for p in b for r, s in ea))


def conflicts(v: Volume4D, w: Volume4D, m: Minima = Minima()) -> bool:
    pad = timedelta(seconds=m.temporal_s)
    if v.time_start - pad > w.time_end or v.time_end + pad < w.time_start:
        return False
    if v.alt_min_m - m.vertical_m > w.alt_max_m or v.alt_max_m + m.vertical_m < w.alt_min_m:
        return False
    origin = v.footprint[0]
    pa = [geo.to_local(origin, p) for p in v.footprint]
    pb = [geo.to_local(origin, p) for p in w.footprint]
    return polygon_distance_m(pa, pb) <= m.horizontal_m


def double_bookings(volumes: dict[str, Volume4D], m: Minima = Minima()) -> list[tuple[str, str]]:
    """Every pair of accepted intents (id -> volume) that conflict. Must be empty."""
    return [(a, b) for (a, va), (b, vb) in itertools.combinations(sorted(volumes.items()), 2) if conflicts(va, vb, m)]
