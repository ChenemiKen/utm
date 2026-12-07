import math
from datetime import datetime, timedelta, timezone

import pytest

from utm_gateway import geo
from utm_gateway.geo import Position
from utm_gateway.model import Volume4D
from utm_gateway.scenario import square
from utm_gateway.sim import CRUISE, LANDED, PREFLIGHT, KinematicDrone, SimParams

T0 = datetime(2026, 11, 30, 10, 0, tzinfo=timezone.utc)
ORIGIN = Position(51.49, -0.14)


def volume(minutes=3.0, footprint=None, alt=(50.0, 100.0)):
    return Volume4D(footprint or square(ORIGIN, 0, 0, 150), alt[0], alt[1], T0, T0 + timedelta(minutes=minutes))


def fly(drone, until, dt=1.0, start=None):
    """Step the drone, giving the start command when the window opens (as the gateway does)."""
    t = start or T0 - timedelta(seconds=5)
    samples = []
    while t <= until:
        if t >= T0:
            drone.start()
        samples.append(drone.step(t))
        t += timedelta(seconds=dt)
    return samples


def test_geo_round_trip_matches_java_projection():
    p = geo.from_local(ORIGIN, 120.0, -75.0)
    x, y = geo.to_local(ORIGIN, p)
    assert x == pytest.approx(120.0, abs=1e-6) and y == pytest.approx(-75.0, abs=1e-6)
    # the planar and great-circle distances agree at this scale
    assert math.hypot(x, y) == pytest.approx(geo.haversine_m(ORIGIN, p), rel=1e-3)


def test_stays_on_ground_until_started():
    d = KinematicDrone(volume())
    d.step(T0 - timedelta(seconds=30))
    s = d.step(T0 + timedelta(seconds=30))  # window open, but no start command yet
    assert d.phase == PREFLIGHT and not s.airborne and s.msg.relative_alt == 0


def test_flies_the_whole_mission_inside_footprint_and_lands_in_time():
    v = volume(minutes=3)
    d = KinematicDrone(v)
    samples = fly(d, v.time_end)
    assert d.done, "drone must have landed by the end of its window"
    landed_at = next(s.at for s in samples if s.phase == LANDED)
    assert landed_at <= v.time_end

    ring = [geo.to_local(v.footprint[0], p) for p in v.footprint]
    for s in samples:
        x, y = geo.to_local(v.footprint[0], Position(s.msg.lat / 1e7, s.msg.lon / 1e7))
        assert geo.contains(ring, x, y), f"left footprint at {s.at} ({s.phase})"
        if s.phase == CRUISE:
            assert v.alt_min_m <= s.msg.relative_alt / 1000 <= v.alt_max_m
    assert any(s.phase == CRUISE for s in samples)


def test_mavlink_units_and_axes():
    v = volume()
    d = KinematicDrone(v, SimParams(cruise_speed_ms=10.0))
    fly(d, T0 + timedelta(seconds=40))  # past the climb, now cruising
    s = d.step(T0 + timedelta(seconds=41))
    assert s.phase == CRUISE
    m = s.msg
    assert math.hypot(m.vx, m.vy) == pytest.approx(1000, abs=2)  # 10 m/s in cm/s
    assert m.vz == 0 and m.relative_alt == 75_000  # mid-band 75 m in mm
    # heading points the way the drone moves (vx is north, vy is east)
    assert math.degrees(math.atan2(m.vy, m.vx)) % 360 == pytest.approx(m.hdg / 100, abs=0.5)


def test_climb_reports_upward_motion_as_negative_vz():
    d = KinematicDrone(volume())
    d.start()
    d.step(T0)
    s = d.step(T0 + timedelta(seconds=2))
    assert s.msg.vz == -300  # NED: climbing at 3 m/s is vz = -300 cm/s


def test_short_window_aborts_climb_and_still_lands_in_time():
    v = volume(minutes=0.75)  # 45 s: not enough to climb 75 m, cruise and come back down
    d = KinematicDrone(v)
    samples = fly(d, v.time_end)
    assert d.done
    assert not any(s.phase == CRUISE for s in samples)


def test_concave_footprint_drops_waypoints_outside():
    # L-shape: the inset of the inner corner falls outside
    o = ORIGIN
    l_shape = [geo.from_local(o, x, y) for x, y in [(0, 0), (200, 0), (200, 40), (40, 40), (40, 200), (0, 200)]]
    d = KinematicDrone(volume(footprint=l_shape))
    for w in d.waypoints:
        assert geo.contains(d.ring, *w)


def test_noise_is_reproducible_with_seed():
    a = fly(KinematicDrone(volume(), SimParams(pos_noise_m=2.0), seed=7), T0 + timedelta(seconds=30))
    b = fly(KinematicDrone(volume(), SimParams(pos_noise_m=2.0), seed=7), T0 + timedelta(seconds=30))
    assert [s.msg.lat for s in a] == [s.msg.lat for s in b]
