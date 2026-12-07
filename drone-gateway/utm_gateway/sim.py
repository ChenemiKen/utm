"""
Lightweight kinematic drone simulator: the fallback for PX4 SITL when running 10-20+ drones.

The drone flies its accepted Volume4D as a mission: once the gateway calls start() (after the USS
has activated the intent, as F3548 requires) it takes off from the footprint centroid, climbs to the middle of the altitude band, circuit waypoints inset from the
footprint vertices, and leave enough reserve to fly home and land before the window closes.
Output is MAVLink GLOBAL_POSITION_INT-shaped, so the gateway cannot tell it apart from PX4.

Point-mass model: constant cruise speed, constant climb/descent rates, instant turns. That is
deliberately simple; the simulator exists to load the UTM pipeline, not to study flight dynamics.
"""
from __future__ import annotations

import math
import random
from dataclasses import dataclass
from datetime import datetime

from . import geo
from .geo import Position
from .model import DroneSample, GlobalPositionInt, Volume4D


@dataclass(frozen=True)
class SimParams:
    cruise_speed_ms: float = 10.0
    climb_rate_ms: float = 3.0
    descent_rate_ms: float = 2.0
    inset: float = 0.25  # fraction by which waypoints are pulled from the vertices toward the centroid
    landing_margin_s: float = 15.0
    ground_msl_m: float = 0.0  # terrain height; altitudes in the plan are treated as AGL
    pos_noise_m: float = 0.0  # 1-sigma GNSS noise added to reported (not true) position


PREFLIGHT, CLIMB, CRUISE, RETURN, DESCEND, LANDED = "PREFLIGHT", "CLIMB", "CRUISE", "RETURN", "DESCEND", "LANDED"


class KinematicDrone:
    def __init__(self, volume: Volume4D, params: SimParams = SimParams(), seed: int | None = None):
        self.volume = volume
        self.p = params
        self.rng = random.Random(seed)
        self.origin = volume.footprint[0]
        ring = [geo.to_local(self.origin, v) for v in volume.footprint]
        self.ring = ring
        self.home = geo.centroid(ring)
        k = 1.0 - params.inset
        wps = [(self.home[0] + (x - self.home[0]) * k, self.home[1] + (y - self.home[1]) * k) for x, y in ring]
        # A concave footprint can push an inset vertex outside; keep only waypoints that stay inside.
        self.waypoints = [w for w in wps if geo.contains(ring, *w)] or [self.home]
        self.cruise_alt = (volume.alt_min_m + volume.alt_max_m) / 2.0

        self.x, self.y = self.home
        self.z = 0.0
        self.vx = self.vy = self.vz = 0.0  # east, north, up (m/s)
        self.heading: float | None = None
        self.phase = PREFLIGHT
        self.wp_index = 0
        self.boot = volume.time_start
        self.last: datetime | None = None
        self.started = False

        # Tactical commands from the USS, and scripted faults
        self.target_alt = self.cruise_alt
        self.holding = False
        self.deviation: tuple[tuple[float, float], datetime] | None = None  # (local target, until)
        self.commands_applied: list[str] = []

    # ---- public --------------------------------------------------------------------------------

    @property
    def done(self) -> bool:
        return self.phase == LANDED

    def start(self) -> None:
        """Begin the mission (the MAVLink equivalent is arm + MISSION_START). Ignored once flying."""
        self.started = True

    def command(self, kind: str, target_alt_m: float | None = None) -> None:
        """Apply a tactical command from utm.commands (CHANGE_ALTITUDE / HOLD / RESUME)."""
        if kind == "CHANGE_ALTITUDE" and target_alt_m is not None:
            self.target_alt = float(target_alt_m)
            self.holding = False
        elif kind == "HOLD":
            self.holding = True
        elif kind == "RESUME":
            self.target_alt = self.cruise_alt
            self.holding = False
        else:
            return
        self.commands_applied.append(kind)

    def deviate(self, target: Position, until: datetime) -> None:
        """Fault injection: ignore the mission, fly to `target` and loiter there until `until`."""
        self.deviation = (geo.to_local(self.origin, target), until)

    def step(self, now: datetime) -> DroneSample:
        """Advance the simulation to `now` (sim time) and return the drone's state at that instant."""
        dt = 0.0 if self.last is None else max(0.0, (now - self.last).total_seconds())
        self.last = now
        self.vx = self.vy = self.vz = 0.0

        if self.phase == PREFLIGHT and self.started:
            self.phase = CLIMB
        if self.phase == CLIMB:
            if self._must_return(now):
                self.phase = RETURN  # window too short to finish climbing: abort and land
            else:
                self._climb(dt)
        elif self.phase == CRUISE:
            if self._must_return(now):
                self.phase = RETURN
            else:
                self._cruise(dt, now)
        if self.phase == RETURN:
            if self._move_to(self.home, dt):
                self.phase = DESCEND
        elif self.phase == DESCEND:
            self._descend(dt)
        return self._sample(now)

    # ---- phases --------------------------------------------------------------------------------

    def _climb(self, dt: float) -> None:
        rise = self.p.climb_rate_ms * dt
        if self.z + rise >= self.target_alt:
            self.vz = (self.target_alt - self.z) / dt if dt else 0.0
            self.z = self.target_alt
            self.phase = CRUISE
        else:
            self.z += rise
            self.vz = self.p.climb_rate_ms

    def _descend(self, dt: float) -> None:
        fall = self.p.descent_rate_ms * dt
        if self.z - fall <= 0.0:
            self.vz = -self.z / dt if dt else 0.0
            self.z = 0.0
            self.phase = LANDED
        else:
            self.z -= fall
            self.vz = -self.p.descent_rate_ms

    def _cruise(self, dt: float, now: datetime) -> None:
        self._approach_altitude(dt)
        if self.deviation is not None and now >= self.deviation[1]:
            self.deviation = None  # fault over: rejoin the mission
        if self.holding:
            return
        if self.deviation is not None:
            self._move_to(self.deviation[0], dt)
        elif self._move_to(self.waypoints[self.wp_index], dt):
            self.wp_index = (self.wp_index + 1) % len(self.waypoints)

    def _approach_altitude(self, dt: float) -> None:
        dz = self.target_alt - self.z
        if abs(dz) < 1e-6 or dt == 0:
            return
        rate = self.p.climb_rate_ms if dz > 0 else self.p.descent_rate_ms
        step = min(abs(dz), rate * dt)
        self.z += step if dz > 0 else -step
        self.vz = (step if dz > 0 else -step) / dt

    def _must_return(self, now: datetime) -> bool:
        dist_home = math.hypot(self.home[0] - self.x, self.home[1] - self.y)
        reserve = dist_home / self.p.cruise_speed_ms + self.z / self.p.descent_rate_ms + self.p.landing_margin_s
        return (self.volume.time_end - now).total_seconds() <= reserve

    def _move_to(self, target: tuple[float, float], dt: float) -> bool:
        """Fly toward target at cruise speed; True once there."""
        dx, dy = target[0] - self.x, target[1] - self.y
        dist = math.hypot(dx, dy)
        if dist < 1e-6:
            return True
        travel = self.p.cruise_speed_ms * dt
        self.heading = math.degrees(math.atan2(dx, dy)) % 360.0
        if travel >= dist:
            self.x, self.y = target
            if dt:
                self.vx, self.vy = dx / dt, dy / dt
            return True
        self.x += dx / dist * travel
        self.y += dy / dist * travel
        self.vx, self.vy = dx / dist * self.p.cruise_speed_ms, dy / dist * self.p.cruise_speed_ms
        return False

    # ---- output --------------------------------------------------------------------------------

    def true_position(self) -> tuple[Position, float]:
        return geo.from_local(self.origin, self.x, self.y), self.z

    def _sample(self, now: datetime) -> DroneSample:
        x, y = self.x, self.y
        if self.p.pos_noise_m > 0:
            x += self.rng.gauss(0, self.p.pos_noise_m)
            y += self.rng.gauss(0, self.p.pos_noise_m)
        pos = geo.from_local(self.origin, x, y)
        msg = GlobalPositionInt(
            time_boot_ms=max(0, int((now - self.boot).total_seconds() * 1000)),
            lat=round(pos.lat * 1e7),
            lon=round(pos.lon * 1e7),
            alt=round((self.p.ground_msl_m + self.z) * 1000),
            relative_alt=round(self.z * 1000),
            vx=round(self.vy * 100),  # MAVLink vx is NORTH
            vy=round(self.vx * 100),  # MAVLink vy is EAST
            vz=round(-self.vz * 100),  # MAVLink vz is DOWN
            hdg=65535 if self.heading is None else round(self.heading * 100) % 36000,
        )
        airborne = self.phase in (CLIMB, CRUISE, RETURN, DESCEND) and self.z > 0.0
        return DroneSample(at=now, msg=msg, airborne=airborne, phase=self.phase)


class StraightLineDrone:
    """
    Unmanaged traffic: a drone with no operational intent (an "intruder"), flying a straight line at
    constant altitude and speed. It appears already airborne when started and vanishes after
    `duration_s`, so it tests the tactical layer without involving strategic deconfliction.
    """

    def __init__(self, start: Position, bearing_deg: float, speed_ms: float, alt_m: float, duration_s: float):
        self.origin = start
        self.bearing = bearing_deg % 360.0
        self.speed = speed_ms
        self.alt = alt_m
        self.duration = duration_s
        self.started_at: datetime | None = None
        self.started = False
        self.phase = PREFLIGHT
        self.commands_applied: list[str] = []

    @property
    def done(self) -> bool:
        return self.phase == LANDED

    def start(self) -> None:
        self.started = True

    def command(self, kind: str, target_alt_m: float | None = None) -> None:
        pass  # unmanaged: nobody commands it

    def step(self, now: datetime) -> DroneSample:
        if self.started and self.started_at is None:
            self.started_at = now
        elapsed = 0.0 if self.started_at is None else (now - self.started_at).total_seconds()
        if self.started_at is not None:
            self.phase = LANDED if elapsed >= self.duration else CRUISE
        flying = self.phase == CRUISE
        d = self.speed * min(elapsed, self.duration)
        b = math.radians(self.bearing)
        pos = geo.from_local(self.origin, d * math.sin(b), d * math.cos(b))
        v = self.speed if flying else 0.0
        msg = GlobalPositionInt(
            time_boot_ms=int(elapsed * 1000),
            lat=round(pos.lat * 1e7), lon=round(pos.lon * 1e7),
            alt=round(self.alt * 1000), relative_alt=round(self.alt * 1000),
            vx=round(v * math.cos(b) * 100), vy=round(v * math.sin(b) * 100), vz=0,
            hdg=round(self.bearing * 100) % 36000,
        )
        return DroneSample(at=now, msg=msg, airborne=flying, phase=self.phase)
