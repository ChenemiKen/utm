import math
from datetime import datetime, timedelta, timezone

import pytest
from utm_gateway import geo
from utm_gateway.geo import Position
from utm_gateway.model import Volume4D

from utm_eval import analyse, experiments, metrics, oracle
from utm_eval.recorder import exact_stats, summarise_alerts
from utm_eval.runner import service_metrics

T0 = datetime(2026, 12, 7, 12, 0, tzinfo=timezone.utc)
ORIGIN = Position(51.44, -0.25)


def square(east, north, side, alt=(50, 100), start=T0, minutes=10):
    ring = [geo.from_local(ORIGIN, east, north), geo.from_local(ORIGIN, east + side, north),
            geo.from_local(ORIGIN, east + side, north + side), geo.from_local(ORIGIN, east, north + side)]
    return Volume4D(ring, alt[0], alt[1], start, start + timedelta(minutes=minutes))


# ---- metrics ------------------------------------------------------------------------------------------------

EXPOSITION = """# HELP lat_ms latency
# TYPE lat_ms histogram
lat_ms_bucket{uss="a",le="10.0"} %d
lat_ms_bucket{uss="a",le="20.0"} %d
lat_ms_bucket{uss="a",le="+Inf"} %d
lat_ms_count{uss="a"} %d
lat_ms_sum{uss="a"} %f
# HELP sent_total sent
# TYPE sent_total counter
sent_total{outcome="ok"} %d
"""


def test_diff_isolates_the_run_and_quantile_interpolates_like_promql():
    before = metrics.parse(EXPOSITION % (100, 100, 100, 100, 500.0, 7))
    after = metrics.parse(EXPOSITION % (150, 200, 200, 200, 2000.0, 10))  # run added 50 <=10, 50 in (10,20]
    d = metrics.diff(after, before)
    assert metrics.total([d], "sent_total") == 3
    cum = metrics.buckets([d], "lat_ms", uss="a")
    assert cum == [(10.0, 50.0), (20.0, 100.0), (math.inf, 100.0)]
    assert metrics.quantile(cum, 0.5) == pytest.approx(10.0)
    assert metrics.quantile(cum, 0.75) == pytest.approx(15.0)  # halfway through (10, 20]
    s = metrics.summarise([d], "lat_ms")
    assert s["count"] == 100 and s["mean"] == pytest.approx(15.0)


def test_counter_reset_by_restart_counts_from_zero_and_empty_histogram_has_no_quantile():
    before = metrics.parse(EXPOSITION % (100, 100, 100, 100, 500.0, 50))
    after = metrics.parse(EXPOSITION % (100, 100, 100, 100, 500.0, 4))  # process restarted
    assert metrics.total([metrics.diff(after, before)], "sent_total") == 4
    assert metrics.quantile([(10.0, 0.0), (math.inf, 0.0)], 0.5) is None


def test_overflow_bucket_reports_the_last_finite_bound():
    assert metrics.quantile([(10.0, 1.0), (math.inf, 10.0)], 0.99) == 10.0


def test_service_metrics_tolerates_a_killed_node():
    snap = metrics.parse(EXPOSITION % (1, 1, 1, 1, 1.0, 1))
    out = service_metrics({"uss-a": snap, "uss-b": snap}, {"uss-a": snap, "uss-b": None}, ["uss-a", "uss-b"])
    assert out["scrape_failed"] == ["uss-b"]
    assert out["uss"]["uss-b"] is None and out["uss"]["uss-a"] is not None


# ---- oracle -------------------------------------------------------------------------------------------------

def test_oracle_matches_the_strategic_definition():
    a = square(0, 0, 150)
    assert oracle.conflicts(a, square(100, 100, 150))                      # overlapping
    assert oracle.conflicts(a, square(190, 0, 150))                        # 40 m apart < 50 m
    assert not oracle.conflicts(a, square(300, 0, 150))                    # 150 m apart
    assert not oracle.conflicts(a, square(0, 0, 150, alt=(120, 150)))      # 20 m above > 15 m
    assert oracle.conflicts(a, square(0, 0, 150, alt=(110, 150)))          # 10 m above
    later = T0 + timedelta(minutes=10, seconds=31)
    assert not oracle.conflicts(a, square(0, 0, 150, start=later))         # 31 s after > 30 s buffer
    assert oracle.conflicts(a, square(0, 0, 150, start=later - timedelta(seconds=2)))
    assert oracle.conflicts(a, square(50, 50, 20))                         # contained


def test_double_bookings_lists_only_conflicting_pairs():
    vols = {"x": square(0, 0, 150), "y": square(290, 0, 150), "z": square(100, 0, 150)}  # z-y 40 m, x-y 140 m
    assert oracle.double_bookings(vols) == [("x", "z"), ("y", "z")]


# ---- experiments --------------------------------------------------------------------------------------------

def test_plan_groups_runs_by_topology_and_keeps_every_run():
    specs = experiments.plan(["safety", "fault"], repeats=2)
    assert len(specs) == len(experiments.safety(2)) + len(experiments.fault(2))
    keys = [(s.topology, s.avoidance) for s in specs]
    changes = sum(1 for a, b in zip(keys, keys[1:]) if a != b)
    assert changes == len(set(keys)) - 1, "each topology appears as one contiguous block"


def test_fault_targets_are_defined_for_every_kill_run():
    assert {s.kill for s in experiments.fault(1)} == {None, "all", "victim-owner", "stray-owner"}


# ---- recorder and analysis ----------------------------------------------------------------------------------

def test_exact_stats_nearest_rank():
    s = exact_stats(list(range(1, 101)))
    assert (s["p50"], s["p95"], s["p99"], s["max"]) == (50, 95, 99, 100)


def test_alert_summary_counts_and_latency():
    alerts = [{"type": "PREDICTED_CONFLICT", "detectionLatencyMs": 40.0},
              {"type": "CONFLICT_CLEARED", "detectionLatencyMs": 999.0},
              {"type": "SEPARATION_LOSS", "detectionLatencyMs": 60.0}]
    s = summarise_alerts(alerts, [{"type": "HOLD", "droneId": "r001-01"}])
    assert s["alerts_by_type"]["PREDICTED_CONFLICT"] == 1
    assert s["detection_latency_ms"]["count"] == 2  # CONFLICT_CLEARED is not a detection
    assert s["commanded_drones"] == ["r001-01"]


def _record(run_id, variant, topology, min_sep, ticks, commanded, repeat=0, gap=1.0):
    spec = experiments.RunSpec("safety", variant, topology, True, "deviate", 2, repeat).to_dict()
    return {"id": run_id, "config": f"safety/{variant}", "spec": spec, "wall": {"duration_s": 120},
            "gateway_exit": 0, "killed": None, "commands": [{"droneId": d} for d in commanded],
            "gateway": {"bookings": [], "flights": [{"published": 100, "max_gap_s": gap, "commands": [{"type": "HOLD", "latency_ms": 30}]}],
                        "separation": {"violation_ticks": ticks, "pairs_violated": int(ticks > 0),
                                       "min_horizontal_m": min_sep}, "tick_overruns": 0},
            "tactical": {"alerts_by_type": {"PREDICTED_CONFLICT": 1}, "commanded_drones": commanded,
                         "detection_latency_ms": {"p50": 30, "p95": 50}},
            "services": {"uss_all": {"telemetry_consumed": 200}}, "cpu_s": {"uss-a": 3.0, "discovery": 1.0}}


def test_analysis_aggregates_repeats_and_writes_report(tmp_path):
    import json

    (tmp_path / "runs").mkdir()
    recs = [_record("r001", "deviate/dist2/avoid", "dist2", 250.0, 0, ["r001-01"]),
            _record("r002", "deviate/dist2/avoid", "dist2", 150.0, 0, ["r002-01", "r002-02"], repeat=1)]
    for r in recs:
        (tmp_path / "runs" / f"{r['id']}.json").write_text(json.dumps(r))
    path = analyse.analyse(tmp_path)
    text = path.read_text(encoding="utf-8")
    assert "200 m [150–250]" in text
    assert "| deviate/dist2/avoid | 2 |" in text
    assert "1/2" in text  # victim moved in one of two runs
    assert (tmp_path / "summary.csv").read_text().count("\n") == 3
    assert (tmp_path / "figures" / "safety_separation.png").exists()


def test_retry_supersedes_and_only_long_gaps_are_excluded(tmp_path):
    import json

    (tmp_path / "runs").mkdir()
    recs = [_record("r001", "deviate/dist2/avoid", "dist2", 100.0, 0, [], repeat=0, gap=80.0),  # host pause
            _record("r002", "deviate/dist2/avoid", "dist2", 300.0, 0, [], repeat=0, gap=4.0),   # its retry: overloaded
            _record("r003", "deviate/dist2/avoid", "dist2", 200.0, 0, [], repeat=1)]
    for r in recs:
        (tmp_path / "runs" / f"{r['id']}.json").write_text(json.dumps(r))
    text = analyse.analyse(tmp_path).read_text(encoding="utf-8")
    assert "| deviate/dist2/avoid | 2 |" in text, "retry counts once, the paused attempt not at all"
    assert "250 m [200–300]" in text
    assert "r001 safety/deviate/dist2/avoid (repeat 0): host paused (80 s gap)" in text
    assert "## Test rig at capacity" in text and "r002" in text.split("## Test rig at capacity")[1]
