"""Data shared across the gateway: the accepted plan it flies and the raw drone state it reads."""
from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timezone

from .geo import Position


def parse_instant(s: str) -> datetime:
    return datetime.fromisoformat(s.replace("Z", "+00:00")).astimezone(timezone.utc)


def format_instant(t: datetime) -> str:
    return t.astimezone(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


@dataclass(frozen=True)
class Volume4D:
    """Same shape as the Java record io.utm.common.model.Volume4D."""

    footprint: list[Position]
    alt_min_m: float
    alt_max_m: float
    time_start: datetime
    time_end: datetime

    @staticmethod
    def from_json(d: dict) -> "Volume4D":
        return Volume4D(
            footprint=[Position(p["lat"], p["lon"]) for p in d["footprint"]],
            alt_min_m=float(d["altMinM"]),
            alt_max_m=float(d["altMaxM"]),
            time_start=parse_instant(d["timeStart"]),
            time_end=parse_instant(d["timeEnd"]),
        )

    def to_json(self) -> dict:
        return {
            "footprint": [{"lat": p.lat, "lon": p.lon} for p in self.footprint],
            "altMinM": self.alt_min_m,
            "altMaxM": self.alt_max_m,
            "timeStart": format_instant(self.time_start),
            "timeEnd": format_instant(self.time_end),
        }


@dataclass(frozen=True)
class OperationalIntent:
    id: str
    uss_id: str
    state: str
    volume: Volume4D
    version: int

    @staticmethod
    def from_json(d: dict) -> "OperationalIntent":
        return OperationalIntent(d["id"], d["ussId"], d["state"], Volume4D.from_json(d["volume"]), int(d["version"]))


@dataclass(frozen=True)
class GlobalPositionInt:
    """
    Field-for-field the MAVLink GLOBAL_POSITION_INT message (#33), so the kinematic simulator and a
    real PX4 link feed the gateway the same thing. Units are MAVLink's: degE7, mm, cm/s, cdeg.
    vz is NED, i.e. positive DOWN. hdg is 65535 when unknown.
    """

    time_boot_ms: int
    lat: int
    lon: int
    alt: int
    relative_alt: int
    vx: int
    vy: int
    vz: int
    hdg: int


@dataclass(frozen=True)
class DroneSample:
    """One reading from a drone source: the MAVLink-shaped state plus when it was valid and flight status."""

    at: datetime
    msg: GlobalPositionInt
    airborne: bool
    phase: str  # simulator detail (CLIMB, CRUISE, RETURN, DESCEND, LANDED); "UNKNOWN" for real links
