"""Local planar geometry. Mirrors io.utm.common.geo.GeoMath so Python and Java agree on distances."""
from __future__ import annotations

import math
from dataclasses import dataclass

EARTH_RADIUS_M = 6_371_008.8  # mean Earth radius (IUGG), same constant as GeoMath.java


@dataclass(frozen=True)
class Position:
    lat: float
    lon: float


def to_local(origin: Position, p: Position) -> tuple[float, float]:
    """Equirectangular projection to (east, north) metres around origin."""
    x = math.radians(p.lon - origin.lon) * math.cos(math.radians(origin.lat)) * EARTH_RADIUS_M
    y = math.radians(p.lat - origin.lat) * EARTH_RADIUS_M
    return x, y


def from_local(origin: Position, east_m: float, north_m: float) -> Position:
    lat = origin.lat + math.degrees(north_m / EARTH_RADIUS_M)
    lon = origin.lon + math.degrees(east_m / (EARTH_RADIUS_M * math.cos(math.radians(origin.lat))))
    return Position(lat, lon)


def haversine_m(a: Position, b: Position) -> float:
    p1, p2 = math.radians(a.lat), math.radians(b.lat)
    dp, dl = p2 - p1, math.radians(b.lon - a.lon)
    h = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * EARTH_RADIUS_M * math.asin(min(1.0, math.sqrt(h)))


def centroid(ring: list[tuple[float, float]]) -> tuple[float, float]:
    """Area centroid of a simple polygon given as planar (x, y) vertices (open ring)."""
    a = cx = cy = 0.0
    n = len(ring)
    for i in range(n):
        x0, y0 = ring[i]
        x1, y1 = ring[(i + 1) % n]
        cross = x0 * y1 - x1 * y0
        a += cross
        cx += (x0 + x1) * cross
        cy += (y0 + y1) * cross
    if abs(a) < 1e-9:  # degenerate: fall back to the vertex mean
        return sum(p[0] for p in ring) / n, sum(p[1] for p in ring) / n
    return cx / (3 * a), cy / (3 * a)


def contains(ring: list[tuple[float, float]], x: float, y: float) -> bool:
    """Ray-casting point-in-polygon test (boundary counts as inside within floating-point limits)."""
    inside = False
    n = len(ring)
    for i in range(n):
        x0, y0 = ring[i]
        x1, y1 = ring[(i + 1) % n]
        if (y0 > y) != (y1 > y):
            x_cross = x0 + (y - y0) * (x1 - x0) / (y1 - y0)
            if x < x_cross:
                inside = not inside
    return inside
