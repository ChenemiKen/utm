from datetime import datetime, timedelta, timezone

import pytest

from utm_gateway import gateway, ingest, remote_id
from utm_gateway.gateway import Flight
from utm_gateway.geo import Position
from utm_gateway.model import DroneSample, GlobalPositionInt, OperationalIntent, Volume4D
from utm_gateway.publisher import ListTelemetryPublisher
from utm_gateway.scenario import grid_volumes, square
from utm_gateway.sim import KinematicDrone

T0 = datetime(2026, 11, 30, 10, 0, tzinfo=timezone.utc)


class FakeUss:
    def __init__(self, refuse_activate=False):
        self.calls: list[tuple[str, datetime | None]] = []
        self.refuse_activate = refuse_activate

    def activate(self, intent_id):
        if self.refuse_activate:
            raise RuntimeError("HTTP 409: CANCELLED")
        self.calls.append(("activate", intent_id))

    def end(self, intent_id):
        self.calls.append(("end", intent_id))


def make_flight(uss, minutes=2.0):
    v = Volume4D(square(Position(51.49, -0.14), 0, 0, 150), 50, 100, T0, T0 + timedelta(minutes=minutes))
    intent = OperationalIntent("11111111-2222-3333-4444-555555555555", "uss-a", "ACCEPTED", v, 1)
    return Flight("drone-01", "uss-a", intent, KinematicDrone(v), uss)


def tick_through(flight, out, start, end):
    t = start
    while t <= end and not flight.finished:
        flight.tick(t, out)
        t += timedelta(seconds=1)


def test_activates_at_window_start_reports_then_ends_after_landing():
    uss, out = FakeUss(), ListTelemetryPublisher()
    f = make_flight(uss)
    tick_through(f, out, T0 - timedelta(seconds=10), f.intent.volume.time_end)

    assert [c[0] for c in uss.calls] == ["activate", "end"]
    assert f.state == "FINISHED" and f.error is None
    assert f.activated_at == T0
    assert out.reports, "no telemetry published"
    assert all(r["timestamp"] >= "2026-11-30T10:00:00.000Z" for r in out.reports), "reported before activation"
    assert [r["seq"] for r in out.reports] == list(range(1, len(out.reports) + 1))
    assert out.reports[-1]["operationalStatus"] == "Ground"
    assert any(r["operationalStatus"] == "Airborne" for r in out.reports)


def test_refused_activation_means_no_takeoff_and_no_telemetry():
    uss, out = FakeUss(refuse_activate=True), ListTelemetryPublisher()
    f = make_flight(uss)
    tick_through(f, out, T0, T0 + timedelta(seconds=30))
    assert f.state == "ABORTED" and "activation refused" in f.error
    assert out.reports == []


def test_drone_waits_on_ground_while_activation_is_pending():
    from concurrent.futures import Future

    class SlowExecutor:
        def __init__(self):
            self.future = Future()

        def submit(self, fn, *a):
            self.call = (fn, a)
            return self.future

    ex, uss, out = SlowExecutor(), FakeUss(), ListTelemetryPublisher()
    f = make_flight(uss)
    f.executor = ex
    tick_through(f, out, T0, T0 + timedelta(seconds=20))  # USS has not answered for 20 s
    assert f.state == "ACTIVATING" and out.reports == [] and f.source.phase == "PREFLIGHT"
    ex.future.set_result(None)
    f.tick(T0 + timedelta(seconds=21), out)
    assert f.state == "FLYING" and f.activated_at == T0 + timedelta(seconds=21)
    assert out.reports[0]["heightAglM"] <= 3.0  # one second into the climb: it started from the ground


def test_failed_end_is_reported_but_flight_still_finishes():
    class EndFails(FakeUss):
        def end(self, intent_id):
            raise RuntimeError("HTTP 503: discovery down")

    f = make_flight(EndFails())
    tick_through(f, ListTelemetryPublisher(), T0, f.intent.volume.time_end + timedelta(seconds=5))
    assert f.state == "FINISHED" and "could not end intent" in f.error


def test_run_loop_finishes_all_flights_fast_forwarded():
    uss, out = FakeUss(), ListTelemetryPublisher()
    flights = [make_flight(uss, minutes=1.0), make_flight(uss, minutes=1.5)]
    pool = gateway.lifecycle_pool(len(flights))
    for f in flights:
        f.executor = pool
    clock = gateway.SimClock(start=T0, scale=500.0)
    gateway.run(flights, out, clock, rate_hz=1.0, max_wall_s=10)
    pool.shutdown()
    assert all(f.state == "FINISHED" for f in flights)


def test_remote_id_encoding_converts_units_and_direction():
    msg = GlobalPositionInt(time_boot_ms=1000, lat=514900000, lon=-1400000, alt=80_000, relative_alt=75_000,
                            vx=0, vy=500, vz=-150, hdg=65535)
    r = remote_id.encode(DroneSample(T0, msg, True, "CRUISE"), drone_id="d", uss_id="u", intent_id="i",
                         seq=1, source="kinematic")
    assert r["lat"] == pytest.approx(51.49) and r["lon"] == pytest.approx(-0.14)
    assert r["heightAglM"] == 75.0 and r["altMslM"] == 80.0
    assert r["speedMs"] == 5.0 and r["trackDeg"] == 90.0  # moving due east, heading unknown -> from velocity
    assert r["verticalSpeedMs"] == 1.5  # climbing: positive up in F3411
    assert r["timestamp"] == "2026-11-30T10:00:00.000Z"


def test_hovering_with_unknown_heading_has_unknown_track():
    msg = GlobalPositionInt(0, 514900000, -1400000, 0, 0, 0, 0, 0, 65535)
    r = remote_id.encode(DroneSample(T0, msg, False, "PREFLIGHT"), drone_id="d", uss_id="u", intent_id=None,
                         seq=1, source="kinematic")
    assert r["trackDeg"] is None and r["operationalStatus"] == "Ground"


def test_ingest_builds_redis_writes_and_latency():
    report = {"droneId": "drone-07", "lat": 51.49, "lon": -0.14, "publishedAt": "2026-11-30T10:00:00.000Z",
              "trackDeg": None}
    ops, latency = ingest.to_redis_ops(report, T0 + timedelta(milliseconds=42), ttl_s=10)
    assert latency == pytest.approx(42.0)
    by_op = {op: (key, arg) for op, key, arg in ops}
    assert by_op["geoadd"] == (ingest.GEO_KEY, (-0.14, 51.49, "drone-07"))  # Redis wants lon, lat
    assert by_op["expire"] == ("utm:live:drone:drone-07", 10)
    assert by_op["hset"][1]["trackDeg"] == "" and by_op["hset"][1]["ingestLatencyMs"] == "42.0"


def test_grid_volumes_are_separated_beyond_minima():
    vols = grid_volumes(20, T0, timedelta(minutes=3))
    from utm_gateway import geo
    o = vols[0].footprint[0]
    a = [geo.to_local(o, p) for p in vols[0].footprint]
    b = [geo.to_local(o, p) for p in vols[1].footprint]
    gap = min(bx for bx, _ in b) - max(ax for ax, _ in a)
    assert gap > 50  # horizontal separation minimum in SeparationMinima.DEFAULT
