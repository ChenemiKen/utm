"""
Command line.

    python -m utm_gateway scenario --drones 5 --uss http://localhost:8082 --uss http://localhost:8083
    python -m utm_gateway fly --uss http://localhost:8082 --intent <id> --drone drone-01
    python -m utm_gateway ingest
"""
from __future__ import annotations

import argparse
import json
import logging
import sys
import time
from datetime import datetime, timedelta, timezone

from . import gateway, ingest, scenario
from .geo import Position
from .gateway import Flight, SimClock
from .publisher import KafkaTelemetryPublisher, ListTelemetryPublisher
from .sim import KinematicDrone, SimParams, StraightLineDrone
from .uss_client import UssClient

log = logging.getLogger("utm_gateway")


def _publisher(args):
    return ListTelemetryPublisher() if args.dry_run else KafkaTelemetryPublisher(args.kafka)


def _clock(args, flights: list[Flight]) -> SimClock:
    if args.fast_forward and flights:
        # Start sim time at the earliest window so nobody waits; only sensible with --time-scale > 1.
        return SimClock(start=min(f.intent.volume.time_start for f in flights), scale=args.time_scale)
    return SimClock(scale=args.time_scale)


def _sim_params(args) -> SimParams:
    return SimParams(cruise_speed_ms=args.speed, pos_noise_m=args.noise)


def cmd_fly(args) -> int:
    uss = UssClient(args.uss)
    intent = uss.get(args.intent)
    pool = gateway.lifecycle_pool(1)
    flight = Flight(args.drone, intent.uss_id, intent, KinematicDrone(intent.volume, _sim_params(args), args.seed), uss,
                    executor=pool)
    out = _publisher(args)
    gateway.run([flight], out, _clock(args, [flight]), args.rate)
    pool.shutdown()
    print(gateway.summary([flight]))
    return 0 if flight.state == "FINISHED" and not flight.error else 1


def _origin(text: str | None) -> Position:
    if not text:
        return scenario.DEFAULT_ORIGIN
    lat, lon = (float(x) for x in text.split(","))
    return Position(lat, lon)


def _booking_dict(b: scenario.Booking) -> dict:
    return {"drone_id": b.drone_id, "uss_url": b.uss.base_url, "uss_id": b.uss_id, "outcome": b.outcome,
            "plan_ms": [round(ms, 2) for ms in b.plan_ms],
            "intent": None if b.intent is None else {"id": b.intent.id, "state": b.intent.state,
                                                     "volume": b.intent.volume.to_json()}}


def _write_result(path: str | None, result: dict) -> None:
    if path:
        with open(path, "w", encoding="utf-8") as fh:
            json.dump(result, fh, indent=1)
        print(f"result written to {path}")


def cmd_scenario(args) -> int:
    start = scenario.default_start(timedelta(seconds=args.lead))
    duration = timedelta(seconds=args.duration)
    origin = _origin(args.origin)
    if args.layout == "head-on":
        volumes = [scenario.corridor_volume(start, duration, origin)]
    elif args.layout == "deviate":
        volumes = scenario.grid_volumes(2, start, duration, origin)
    elif args.layout == "shared":
        volumes = scenario.shared_volumes(args.drones, start, duration, origin)
    else:
        volumes = scenario.grid_volumes(args.drones, start, duration, origin)
    result = {"args": {k: v for k, v in vars(args).items() if k != "func"},
              "started_at": datetime.now(timezone.utc).isoformat()}
    t0 = time.perf_counter()
    bookings = scenario.book(volumes, args.uss, accept_alternatives=not args.no_alternatives, prefix=args.prefix,
                             concurrency=args.book_concurrency, max_alternatives=args.max_alternatives)
    result["booking_wall_s"] = round(time.perf_counter() - t0, 3)
    result["bookings"] = [_booking_dict(b) for b in bookings]
    if args.book_only:
        accepted = sum(1 for b in bookings if b.intent is not None)
        print(f"{accepted}/{len(bookings)} plans accepted in {result['booking_wall_s']:.1f} s (book only)")
        _write_result(args.result_json, result)
        return 0
    pool = gateway.lifecycle_pool(len(bookings))
    flights = [Flight(b.drone_id, b.uss_id, b.intent,
                      KinematicDrone(b.intent.volume, _sim_params(args), None if args.seed is None else args.seed + i), b.uss,
                      executor=pool)
               for i, b in enumerate(bookings) if b.intent is not None]
    print(f"{len(flights)}/{len(bookings)} plans accepted; flying them (time scale x{args.time_scale})")
    if not flights:
        _write_result(args.result_json, result)
        return 1

    if args.layout == "head-on":
        i = scenario.head_on_intruder(flights[0].intent.volume, delay_s=args.fault_at)
        flights.append(Flight(f"{args.prefix}-intruder", "none", None,
                              StraightLineDrone(i.start, i.bearing_deg, i.speed_ms, i.alt_m, i.duration_s), None,
                              start_at=flights[0].intent.volume.time_start + timedelta(seconds=i.delay_s)))
        print(f"{flights[-1].drone_id} (unmanaged) enters head-on {i.delay_s:.0f} s after take-off")
    if args.layout == "deviate" and len(flights) == 2:
        v = flights[0].intent.volume
        target = scenario.deviation_target(flights[1].intent.volume)
        when = v.time_start + timedelta(seconds=args.fault_at)
        print(f"{flights[0].drone_id} will stray into {flights[1].drone_id}'s volume "
              f"{args.fault_at:.0f}-{args.fault_at + args.fault_for:.0f} s after take-off")
        _arm_deviation(flights[0], target, when, when + timedelta(seconds=args.fault_for))

    if args.metrics_port:
        from . import metrics
        metrics.serve(args.metrics_port)
    commands = None
    if not args.dry_run:
        commands = gateway.KafkaCommandSource(args.kafka)
        if not commands.wait_ready():
            print("warning: utm.commands not assigned yet; early commands may be missed")
    tracker = gateway.SeparationTracker()
    out = _publisher(args)
    overruns = gateway.run(flights, out, _clock(args, flights), args.rate, commands=commands, tracker=tracker)
    pool.shutdown()
    if commands:
        commands.close()
    print(gateway.summary(flights))
    print(tracker.report())
    result.update(finished_at=datetime.now(timezone.utc).isoformat(), tick_overruns=overruns,
                  flights=[gateway.flight_dict(f) for f in flights], separation=tracker.to_dict())
    if isinstance(out, KafkaTelemetryPublisher):
        print(f"kafka: {out.delivered} delivered, {out.failed} failed")
        result["kafka"] = {"delivered": out.delivered, "failed": out.failed}
    _write_result(args.result_json, result)
    return 0 if all(f.state == "FINISHED" and not f.error for f in flights) else 1


def _arm_deviation(flight: Flight, target, when, until) -> None:
    """Wrap the drone's step so the deviation fault starts at `when` (sim time)."""
    drone = flight.source
    original = drone.step

    def step(now):
        if when <= now < until and drone.deviation is None and not getattr(drone, "_deviated", False):
            drone.deviate(target, until)
            drone._deviated = True
            log.info("%s: FAULT injected, straying off its plan", flight.drone_id)
        return original(now)

    drone.step = step


def main(argv=None) -> int:
    p = argparse.ArgumentParser(prog="utm_gateway")
    p.add_argument("-v", "--verbose", action="store_true")
    sub = p.add_subparsers(dest="cmd", required=True)

    def flying(sp):
        sp.add_argument("--kafka", default="localhost:9092")
        sp.add_argument("--rate", type=float, default=1.0, help="telemetry rate in Hz of sim time (F3411 needs >= 1)")
        sp.add_argument("--time-scale", type=float, default=1.0, help="sim speed-up; keep 1 for experiments")
        sp.add_argument("--fast-forward", action="store_true", help="start sim time at the plan window (no waiting)")
        sp.add_argument("--speed", type=float, default=10.0, help="cruise speed m/s")
        sp.add_argument("--noise", type=float, default=0.0, help="GNSS noise sigma in metres")
        sp.add_argument("--seed", type=int, default=None)
        sp.add_argument("--dry-run", action="store_true", help="do not publish to Kafka")
        sp.add_argument("--metrics-port", type=int, default=9102, help="Prometheus port (0 = off)")

    f = sub.add_parser("fly", help="fly one accepted operation")
    f.add_argument("--uss", required=True)
    f.add_argument("--intent", required=True)
    f.add_argument("--drone", required=True)
    flying(f)
    f.set_defaults(func=cmd_fly)

    s = sub.add_parser("scenario", help="plan and fly N simulated drones")
    s.add_argument("--drones", type=int, default=5)
    s.add_argument("--uss", action="append", default=None, help="USS base URL (repeat for several)")
    s.add_argument("--layout", choices=["grid", "shared", "head-on", "deviate"], default="grid")
    s.add_argument("--fault-at", type=float, default=40, help="head-on/deviate: seconds after take-off")
    s.add_argument("--fault-for", type=float, default=60, help="deviate: how long the drone strays")
    s.add_argument("--duration", type=float, default=180, help="plan window length, seconds")
    s.add_argument("--lead", type=float, default=20, help="seconds from now until the window opens")
    s.add_argument("--no-alternatives", action="store_true", help="do not accept offered later slots")
    s.add_argument("--origin", default=None, help="lat,lon of the layout's south-west corner")
    s.add_argument("--prefix", default="drone", help="drone id prefix (make it unique per evaluation run)")
    s.add_argument("--book-concurrency", type=int, default=1, help="plans submitted at once")
    s.add_argument("--max-alternatives", type=int, default=1, help="offered alternatives to try in a row")
    s.add_argument("--book-only", action="store_true", help="submit the plans, do not fly (contention runs)")
    s.add_argument("--result-json", default=None, help="write a machine-readable result here")
    flying(s)
    s.set_defaults(func=cmd_scenario)

    i = sub.add_parser("ingest", help="consume utm.telemetry into Redis live state")
    i.add_argument("--kafka", default="localhost:9092")
    i.add_argument("--redis", default="redis://localhost:6379/0")
    i.add_argument("--ttl", type=int, default=10)
    i.add_argument("--metrics-port", type=int, default=9101, help="Prometheus port (0 = off)")
    i.set_defaults(func=lambda a: ingest.run(a.kafka, a.redis, ttl_s=a.ttl, metrics_port=a.metrics_port) or 0)

    args = p.parse_args(argv)
    if getattr(args, "uss", "") is None:
        args.uss = ["http://localhost:8082", "http://localhost:8083"]
    logging.basicConfig(level=logging.DEBUG if args.verbose else logging.INFO,
                        format="%(asctime)s %(levelname)-5s %(name)s: %(message)s", datefmt="%H:%M:%S")
    return args.func(args)


if __name__ == "__main__":
    sys.exit(main())
