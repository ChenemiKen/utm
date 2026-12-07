"""Phase 4 gateway behaviour: commands, fault injection, unmanaged traffic, ground-truth separation."""
from datetime import timedelta

from utm_gateway import geo
from utm_gateway.gateway import Flight, SeparationTracker
from utm_gateway.geo import Position
from utm_gateway.publisher import ListTelemetryPublisher
from utm_gateway.scenario import corridor_volume, deviation_target, grid_volumes, head_on_intruder
from utm_gateway.sim import CRUISE, KinematicDrone, StraightLineDrone

from test_gateway import T0, FakeUss, make_flight, tick_through


def cruising_drone(minutes=5):
    v = grid_volumes(1, T0, timedelta(minutes=minutes))[0]
    d = KinematicDrone(v)
    d.start()
    t = T0 - timedelta(seconds=1)
    while d.phase != CRUISE:
        t += timedelta(seconds=1)
        d.step(t)
    return d, t  # t = the instant of the last step


def test_change_altitude_climbs_at_climb_rate_and_resume_returns():
    d, t = cruising_drone()
    d.command("CHANGE_ALTITUDE", 97.0)
    s = d.step(t + timedelta(seconds=2))
    assert s.msg.vz == -300 and d.z == 81.0  # climbing 3 m/s from 75
    for i in range(3, 12):
        d.step(t + timedelta(seconds=i))
    assert d.z == 97.0
    d.command("RESUME")
    for i in range(12, 30):
        d.step(t + timedelta(seconds=i))
    assert d.z == 75.0
    assert d.commands_applied == ["CHANGE_ALTITUDE", "RESUME"]


def test_hold_stops_horizontal_motion():
    d, t = cruising_drone()
    d.command("HOLD")
    before = (d.x, d.y)
    s = d.step(t + timedelta(seconds=5))
    assert (d.x, d.y) == before and s.msg.vx == 0 and s.msg.vy == 0


def test_deviation_leaves_the_footprint_then_rejoins():
    vols = grid_volumes(2, T0, timedelta(minutes=5))
    d, t = cruising_drone()
    target = deviation_target(vols[1])
    d.deviate(target, t + timedelta(seconds=60))
    for i in range(1, 60):
        d.step(t + timedelta(seconds=i))
    pos, _ = d.true_position()
    assert geo.haversine_m(pos, target) < 1.0, "loitering at the victim's waypoint"
    assert not geo.contains(d.ring, d.x, d.y)
    for i in range(60, 120):
        d.step(t + timedelta(seconds=i))
    assert geo.contains(d.ring, d.x, d.y), "back on its own mission"


def test_intruder_flies_straight_then_vanishes():
    v = corridor_volume(T0, timedelta(minutes=5))
    i = head_on_intruder(v)
    d = StraightLineDrone(i.start, i.bearing_deg, i.speed_ms, i.alt_m, duration_s=10)
    d.start()
    s0 = d.step(T0)
    s5 = d.step(T0 + timedelta(seconds=5))
    moved = geo.haversine_m(Position(s0.msg.lat / 1e7, s0.msg.lon / 1e7), Position(s5.msg.lat / 1e7, s5.msg.lon / 1e7))
    assert abs(moved - 50) < 0.5 and s5.msg.vy < 0  # 10 m/s due west
    assert s5.airborne and not d.done
    assert not d.step(T0 + timedelta(seconds=11)).airborne and d.done


def test_unmanaged_flight_needs_no_uss_and_reports_no_intent():
    v = corridor_volume(T0, timedelta(minutes=5))
    i = head_on_intruder(v)
    out = ListTelemetryPublisher()
    f = Flight("intruder-01", "none", None, StraightLineDrone(i.start, 270, 10, 75, 5), None,
               start_at=T0 + timedelta(seconds=3))
    tick_through(f, out, T0, T0 + timedelta(seconds=20))
    assert f.state == "FINISHED"
    assert out.reports and all(r["intentId"] is None and r["ussId"] == "none" for r in out.reports)
    assert out.reports[0]["timestamp"] == "2026-11-30T10:00:03.000Z"


def test_commands_apply_only_while_flying_and_record_latency():
    uss = FakeUss()
    f = make_flight(uss)
    f.apply_command({"type": "HOLD", "droneId": "drone-01"})
    assert f.commands == [], "ignored before take-off"
    tick_through(f, ListTelemetryPublisher(), T0, T0 + timedelta(seconds=30))
    f.apply_command({"type": "CHANGE_ALTITUDE", "targetAltM": 97.0, "issuedAt": "2026-11-30T09:59:59.000Z"})
    assert f.commands[0][0] == "CHANGE_ALTITUDE" and f.source.target_alt == 97.0


def test_separation_tracker_counts_only_pairs_inside_both_minima():
    out = ListTelemetryPublisher()
    a = make_flight(FakeUss())
    b = make_flight(FakeUss())
    b.drone_id = "drone-02"
    for f in (a, b):
        tick_through(f, out, T0, T0 + timedelta(seconds=40))  # same volume, same mission: co-located
    tracker = SeparationTracker()
    tracker.observe([a, b])
    assert tracker.violation_ticks == {("drone-01", "drone-02"): 1}
    b.source.z += 20  # now vertically separated
    b.last_sample = b.source.step(T0 + timedelta(seconds=41))
    a.last_sample = a.source.step(T0 + timedelta(seconds=41))
    tracker.observe([a, b])
    assert tracker.violation_ticks[("drone-01", "drone-02")] == 1
