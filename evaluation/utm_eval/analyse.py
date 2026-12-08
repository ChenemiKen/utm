"""
Turns a results directory (runs/*.json) into summary.csv (one row per run), report.md (tables per suite,
mean and [min-max] across repeats) and figures/*.png.

Figures follow the project's data-viz rules: topologies take fixed categorical slots (central 1, dist2 2,
dist4 3 - all-pairs CVD-validated), every line also has its own marker and a direct label (slots 2-3 sit below
3:1 contrast on white), one unit per chart, recessive grid.
"""
from __future__ import annotations

import csv
import json
import math
import statistics
from collections import defaultdict
from pathlib import Path

# Longer gaps than this mean the whole host paused (sleep, scan); shorter ones with overruns are rig load.
HOST_PAUSE_GAP_S = 10.0

TOPO_COLOR = {"central": "#257de0", "dist2": "#f47230", "dist4": "#00b894"}
TOPO_MARKER = {"central": "o", "dist2": "s", "dist4": "^"}
TOPO_LABEL = {"central": "centralised (1 USS)", "dist2": "distributed (2 USS)", "dist4": "distributed (4 USS)"}
MODE_COLOR = {True: "#257de0", False: "#f47230"}  # avoidance on / detect-only
TEXT, MUTED, GRID = "#1f1f1f", "#6b6b6b", "#e6e6e6"
CRITICAL = "#dc3c3d"


# ---- loading and flattening -------------------------------------------------------------------------------

def load(results: Path) -> list[dict]:
    return [json.loads(p.read_text(encoding="utf-8")) for p in sorted((results / "runs").glob("r*.json"))
            if not p.name.endswith(".gateway.json")]


def _get(d, *path, default=None):
    for k in path:
        if not isinstance(d, dict) or k not in d or d[k] is None:
            return default
        d = d[k]
    return d


def _pct(values: list[float], q: float) -> float | None:
    v = sorted(values)
    return v[min(len(v) - 1, max(0, math.ceil(q * len(v)) - 1))] if v else None


def flatten(r: dict) -> dict:
    s, g = r["spec"], r.get("gateway") or {}
    flights = g.get("flights", [])
    bookings = g.get("bookings", [])
    cmd_lat = [c["latency_ms"] for f in flights for c in f.get("commands", []) if c["latency_ms"] >= 0]
    first_plan = [b["plan_ms"][0] for b in bookings if b.get("plan_ms")]
    published = sum(f.get("published", 0) for f in flights)
    consumed = _get(r, "services", "uss_all", "telemetry_consumed", default=0) or 0
    cpu = r.get("cpu_s", {})
    cpu_uss = sum(v for k, v in cpu.items() if k not in ("discovery", "ingester") and v is not None)
    cpu_all = sum(v for v in cpu.values() if v is not None)
    wall_min = (_get(r, "wall", "duration_s", default=0) or 0) / 60
    commanded = set(_get(r, "tactical", "commanded_drones", default=[]) or [])
    prefix = r["id"]
    outcomes: dict[str, int] = defaultdict(int)
    for b in bookings:
        outcomes[b["outcome"]] += 1
    row = {
        "id": r["id"], "suite": s["suite"], "config": r["config"], "variant": s["variant"],
        "topology": s["topology"], "avoidance": s["avoidance"], "layout": s["layout"], "drones": s["drones"],
        "repeat": s["repeat"], "kill": s.get("kill") or "", "killed_uss": _get(r, "killed", "uss_id", default=""),
        "gateway_exit": r.get("gateway_exit"),
        "booked": len(bookings), "accepted": sum(1 for b in bookings if b.get("intent")),
        "outcomes": ";".join(f"{k}={v}" for k, v in sorted(outcomes.items())),
        "booking_wall_s": g.get("booking_wall_s"),
        "plan_client_p50_ms": _pct(first_plan, 0.5), "plan_client_p95_ms": _pct(first_plan, 0.95),
        "plan_server_p95_ms": _get(r, "services", "uss_all", "plan_ms", "p95"),
        "register_p95_ms": _get(r, "services", "discovery", "register_ms", "p95"),
        "double_bookings": len(_get(r, "oracle", "double_bookings", default=[]) or []),
        "violation_ticks": _get(g, "separation", "violation_ticks"),
        "pairs_violated": _get(g, "separation", "pairs_violated"),
        "min_sep_m": _get(g, "separation", "min_horizontal_m"),
        "alerts_predicted": _get(r, "tactical", "alerts_by_type", "PREDICTED_CONFLICT", default=0),
        "alerts_loss": _get(r, "tactical", "alerts_by_type", "SEPARATION_LOSS", default=0),
        "alerts_nonconforming": _get(r, "tactical", "alerts_by_type", "NONCONFORMING", default=0),
        "commands": len(r.get("commands", [])),
        "stray_commanded": f"{prefix}-01" in commanded,
        "victim_commanded": f"{prefix}-02" in commanded,
        "detection_p50_ms": _get(r, "tactical", "detection_latency_ms", "p50"),
        "detection_p95_ms": _get(r, "tactical", "detection_latency_ms", "p95"),
        "command_latency_p50_ms": _pct(cmd_lat, 0.5), "command_latency_max_ms": max(cmd_lat) if cmd_lat else None,
        "consume_p50_ms": _get(r, "services", "uss_all", "consume_latency_ms", "p50"),
        "consume_p95_ms": _get(r, "services", "uss_all", "consume_latency_ms", "p95"),
        "consume_p99_ms": _get(r, "services", "uss_all", "consume_latency_ms", "p99"),
        "tactical_p95_ms": _get(r, "services", "uss_all", "tactical_processing_ms", "p95"),
        "ingest_p95_ms": _get(r, "services", "ingester", "ingest_latency_ms", "p95"),
        "published": published,
        "consumed_per_report": (consumed / published) if published else None,
        "own_fraction": ((_get(r, "services", "uss_all", "telemetry_consumed_own", default=0) or 0) / consumed)
        if consumed else None,
        "notifications": _get(r, "services", "uss_all", "notifications_sent", default=0),
        "subscription_calls": _get(r, "services", "uss_all", "subscription_calls", default=0),
        "dss_requests": _get(r, "services", "discovery", "http_requests"),
        "cpu_uss_s": cpu_uss, "cpu_all_s": cpu_all,
        "cpu_all_s_per_min": cpu_all / wall_min if wall_min else None,
        "cpu_max_node_s": max((v for k, v in cpu.items() if k not in ("discovery", "ingester") and v is not None),
                              default=None),
        "tick_overruns": g.get("tick_overruns"),
        "max_gap_s": max((f.get("max_gap_s", 0) for f in flights), default=None),
        "flight_errors": sum(1 for f in flights if f.get("error")),
        # A host pause freezes everything for a long time (80 s seen); a gap of a few seconds with tick overruns is
        # the scenario runner itself falling behind under load: a rig-capacity result, kept and flagged, not excluded.
        "host_stall": max((f.get("max_gap_s", 0) for f in flights), default=0) > HOST_PAUSE_GAP_S,
        "rig_overloaded": 3.0 < max((f.get("max_gap_s", 0) for f in flights), default=0) <= HOST_PAUSE_GAP_S,
        "scrape_failed": ",".join(_get(r, "services", "scrape_failed", default=[]) or []),
    }
    return row


# ---- aggregation --------------------------------------------------------------------------------------------

def aggregate(rows: list[dict]) -> dict[str, dict]:
    groups: dict[str, list[dict]] = defaultdict(list)
    for row in rows:
        groups[row["config"]].append(row)
    out = {}
    for cfg, rs in groups.items():
        agg = {"n": len(rs), "rows": rs, **{k: rs[0][k] for k in ("suite", "variant", "topology", "avoidance",
                                                                  "layout", "drones", "kill")}}
        for k in rs[0]:
            if k in agg:  # identity fields (drones, topology...) stay as they are
                continue
            vals = [x[k] for x in rs if isinstance(x[k], (int, float)) and not isinstance(x[k], bool)
                    and x[k] is not None and not (isinstance(x[k], float) and math.isnan(x[k]))]
            if vals:
                agg[k] = {"mean": statistics.fmean(vals), "min": min(vals), "max": max(vals),
                          "sd": statistics.stdev(vals) if len(vals) > 1 else 0.0, "n": len(vals)}
        out[cfg] = agg
    return out


def fmt(stat: dict | None, digits: int = 0, unit: str = "") -> str:
    if not stat:
        return "–"
    m, lo, hi = stat["mean"], stat["min"], stat["max"]
    if stat["n"] == 1 or math.isclose(lo, hi):
        return f"{m:.{digits}f}{unit}"
    return f"{m:.{digits}f}{unit} [{lo:.{digits}f}–{hi:.{digits}f}]"


def _count_true(rows: list[dict], key: str) -> str:
    return f"{sum(1 for r in rows if r[key])}/{len(rows)}"


# ---- report -------------------------------------------------------------------------------------------------

def _table(header: list[str], lines: list[list[str]]) -> str:
    out = ["| " + " | ".join(header) + " |", "|" + "|".join("---" for _ in header) + "|"]
    out += ["| " + " | ".join(l) + " |" for l in lines]
    return "\n".join(out)


def report(agg: dict[str, dict], figures: list[str]) -> str:
    by_suite: dict[str, list[dict]] = defaultdict(list)
    for a in agg.values():
        by_suite[a["suite"]].append(a)
    parts = ["# Evaluation results", "",
             "Mean over repeats, [min–max] where repeats differ. Ground-truth separation comes from the scenario "
             "runner (every drone pair, every tick, 50 m / 15 m minima), independent of the USS nodes. Detection "
             "latency is exact per alert (gateway send → alert raised); service latencies are interpolated from "
             "histogram deltas scraped immediately before and after each run.", ""]

    if "safety" in by_suite:
        rows = []
        for a in sorted(by_suite["safety"], key=lambda a: a["variant"]):
            rs = a["rows"]
            rows.append([a["variant"], str(a["n"]), fmt(a.get("violation_ticks")),
                         _count_true(rs, "violation_ticks"), fmt(a.get("min_sep_m"), 0, " m"),
                         fmt(a.get("alerts_predicted")), fmt(a.get("commands")),
                         _count_true(rs, "victim_commanded") if a["layout"] == "deviate" else "–",
                         fmt(a.get("detection_p95_ms"), 0, " ms"), fmt(a.get("command_latency_p50_ms"), 0, " ms")])
        parts += ["## Safety: tactical deconfliction", "",
                  _table(["configuration", "runs", "violation ticks", "runs with violation", "closest approach",
                          "predicted-conflict alerts", "commands", "victim moved", "detection p95",
                          "command latency p50"], rows), "",
                  "*Victim moved*: runs in which the conforming drone (drone 02) received any command. Right of way "
                  "says only the stray should manoeuvre unless escalation kicks in.", ""]

    if "fault" in by_suite:
        rows = []
        for a in sorted(by_suite["fault"], key=lambda a: a["variant"]):
            rs = a["rows"]
            rows.append([a["variant"], str(a["n"]), fmt(a.get("violation_ticks")),
                         _count_true(rs, "violation_ticks"), fmt(a.get("min_sep_m"), 0, " m"),
                         _count_true(rs, "stray_commanded"), _count_true(rs, "victim_commanded"),
                         fmt(a.get("alerts_predicted")), fmt(a.get("flight_errors"))])
        parts += ["## Fault tolerance: a USS crashes mid-flight", "",
                  "The node is killed 20 s after take-off; drone 01 strays into drone 02's volume at 40 s.", "",
                  _table(["configuration", "runs", "violation ticks", "runs with violation", "closest approach",
                          "stray moved", "victim moved", "predicted-conflict alerts", "flights that could not end"],
                         rows), ""]

    if "scale" in by_suite:
        rows = []
        for a in sorted(by_suite["scale"], key=lambda a: (a["topology"], a["drones"])):
            rows.append([TOPO_LABEL.get(a["topology"], a["topology"]), str(a["drones"]), str(a["n"]),
                         fmt(a.get("consume_p95_ms"), 0, " ms"), fmt(a.get("consume_p99_ms"), 0, " ms"),
                         fmt(a.get("tactical_p95_ms"), 1, " ms"), fmt(a.get("ingest_p95_ms"), 0, " ms"),
                         fmt(a.get("plan_client_p95_ms"), 0, " ms"), fmt(a.get("cpu_all_s_per_min"), 1, " s"),
                         fmt(a.get("cpu_max_node_s"), 1, " s"), fmt(a.get("consumed_per_report"), 1),
                         fmt(a.get("notifications")), fmt(a.get("violation_ticks")), fmt(a.get("tick_overruns"))])
        parts += ["## Scalability: N drones, no conflicts", "",
                  _table(["topology", "drones", "runs", "consume p95", "consume p99", "tactical p95", "ingest p95",
                          "plan p95 (client)", "CPU s / min (all services)", "CPU s (busiest USS)",
                          "reports consumed per report sent", "USS→USS notifications", "violation ticks",
                          "gateway overruns"], rows), ""]

    if "contention" in by_suite:
        rows = []
        for a in sorted(by_suite["contention"], key=lambda a: a["topology"]):
            rs = a["rows"]
            rows.append([TOPO_LABEL.get(a["topology"], a["topology"]), str(a["drones"]), str(a["n"]),
                         fmt(a.get("accepted"), 1), str(sum(r["double_bookings"] for r in rs)),
                         fmt(a.get("plan_client_p50_ms"), 0, " ms"), fmt(a.get("plan_client_p95_ms"), 0, " ms"),
                         fmt(a.get("register_p95_ms"), 0, " ms"), fmt(a.get("booking_wall_s"), 1, " s"),
                         rs[0]["outcomes"]])
        parts += ["## Strategic deconfliction under contention", "",
                  "Every drone asks for the same volume; 10 submissions in flight at once, spread over the nodes. "
                  "Offered alternatives are taken up to 5 times in a row (suggestions are not reserved, so a "
                  "concurrent request can take one first). *Double bookings* is the independent oracle's count of "
                  "accepted pairs that conflict (must be 0).", "",
                  _table(["topology", "plans", "runs", "accepted", "double bookings", "plan p50", "plan p95",
                          "registration p95 (DSS)", "booking wall time", "outcomes (first run)"], rows), ""]

    if figures:
        parts += ["## Figures", ""] + [f"![{Path(f).stem}](figures/{Path(f).name})" for f in figures] + [""]
    parts += ["## Threats to validity", "",
              "- All processes share one machine: distributed nodes compete for the same CPU, so the distributed "
              "topologies cannot show horizontal speed-up; per-node work and total CPU are the fair comparison.",
              "- The centralised baseline is the same USS software with every operator on one node: the comparison "
              "isolates the architectural variable but is not a different product's implementation.",
              "- The discovery service (DSS) is shared by every topology and is a single instance here; in "
              "ASTM F3548 it is a replicated pool. Its failure is out of scope for the fault experiment.",
              "- Simulated drones with seeded GNSS noise; real vehicles add control lag the simulator lacks.", ""]
    return "\n".join(parts)


# ---- figures ------------------------------------------------------------------------------------------------

def _axes(ax, xlabel: str, ylabel: str, title: str) -> None:
    ax.set_title(title, loc="left", color=TEXT, fontsize=12, pad=10)
    ax.set_xlabel(xlabel, color=MUTED)
    ax.set_ylabel(ylabel, color=MUTED)
    ax.grid(True, color=GRID, linewidth=0.8)
    ax.set_axisbelow(True)
    for side in ("top", "right"):
        ax.spines[side].set_visible(False)
    for side in ("left", "bottom"):
        ax.spines[side].set_color(GRID)
    ax.tick_params(colors=MUTED)


def _scale_figure(agg: dict, key: str, ylabel: str, title: str, path: Path) -> bool:
    import matplotlib.pyplot as plt

    series: dict[str, list[tuple[int, dict]]] = defaultdict(list)
    for a in agg.values():
        if a["suite"] == "scale" and a.get(key):
            series[a["topology"]].append((a["drones"], a[key]))
    if not series:
        return False
    fig, ax = plt.subplots(figsize=(7.5, 4.2), dpi=150)
    for topo in ("central", "dist2", "dist4"):
        pts = sorted(series.get(topo, []))
        if not pts:
            continue
        xs = [p[0] for p in pts]
        ys = [p[1]["mean"] for p in pts]
        err = [[p[1]["mean"] - p[1]["min"] for p in pts], [p[1]["max"] - p[1]["mean"] for p in pts]]
        ax.errorbar(xs, ys, yerr=err, color=TOPO_COLOR[topo], marker=TOPO_MARKER[topo], markersize=7,
                    linewidth=2, capsize=3, elinewidth=1, label=TOPO_LABEL[topo],
                    markeredgecolor="white", markeredgewidth=1.5)
        ax.annotate(TOPO_LABEL[topo], (xs[-1], ys[-1]), xytext=(8, 0), textcoords="offset points",
                    va="center", color=TEXT, fontsize=8)
    _axes(ax, "drones", ylabel, title)
    ax.set_ylim(bottom=0)
    ax.set_xlim(right=max(x for pts in series.values() for x, _ in pts) * 1.3)
    ax.legend(frameon=False, loc="upper left", fontsize=8, labelcolor=TEXT)
    fig.tight_layout()
    fig.savefig(path, facecolor="white")
    plt.close(fig)
    return True


def _separation_figure(agg: dict, suite: str, title: str, path: Path) -> bool:
    import matplotlib.pyplot as plt

    configs = sorted((a for a in agg.values() if a["suite"] == suite), key=lambda a: a["variant"])
    if not configs:
        return False
    fig, ax = plt.subplots(figsize=(7.5, 0.55 * len(configs) + 1.4), dpi=150)
    for i, a in enumerate(configs):
        vals = [r["min_sep_m"] for r in a["rows"] if r["min_sep_m"] is not None]
        color = MODE_COLOR[bool(a["avoidance"])] if suite == "safety" else TOPO_COLOR.get(a["topology"], MUTED)
        ax.scatter(vals, [i] * len(vals), s=55, color=color, edgecolors="white", linewidths=1.5, zorder=3)
    ax.axvline(50, color=CRITICAL, linewidth=1.5, zorder=2)
    ax.annotate("50 m separation minimum", (50, len(configs) - 0.5), xytext=(4, 0), textcoords="offset points",
                color=TEXT, fontsize=8, va="center")
    ax.set_yticks(range(len(configs)), [a["variant"] for a in configs])
    ax.set_ylim(-0.6, len(configs) - 0.2)
    _axes(ax, "closest horizontal approach within 15 m vertical (m), one dot per run", "", title)
    ax.set_xlim(left=0)
    if suite == "safety":
        from matplotlib.lines import Line2D
        ax.legend(handles=[Line2D([], [], marker="o", linestyle="", color=MODE_COLOR[True], label="avoidance on"),
                           Line2D([], [], marker="o", linestyle="", color=MODE_COLOR[False], label="detect only")],
                  frameon=False, fontsize=8, loc="lower right", labelcolor=TEXT)
    fig.tight_layout()
    fig.savefig(path, facecolor="white")
    plt.close(fig)
    return True


def figures(agg: dict, out: Path) -> list[str]:
    import matplotlib

    matplotlib.use("Agg")  # files only: never a GUI backend (Tk fails in headless or repeated runs)
    out.mkdir(exist_ok=True)
    made = []
    specs = [
        ("consume_p95_ms", "ms", "Telemetry consume latency p95 (gateway send → USS)", "scale_consume_p95.png"),
        ("tactical_p95_ms", "ms", "Tactical processing per report, p95", "scale_tactical_p95.png"),
        ("cpu_all_s_per_min", "CPU seconds per minute", "CPU used by all UTM services", "scale_cpu.png"),
        ("plan_client_p95_ms", "ms", "Plan acceptance time p95 (client)", "scale_plan_p95.png"),
    ]
    for key, unit, title, name in specs:
        if _scale_figure(agg, key, unit, title, out / name):
            made.append(name)
    for suite, title, name in (("safety", "Closest approach per run: tactical scenarios", "safety_separation.png"),
                               ("fault", "Closest approach per run: a USS crashes mid-flight", "fault_separation.png")):
        if _separation_figure(agg, suite, title, out / name):
            made.append(name)
    return made


def analyse(results: Path) -> Path:
    runs = load(results)
    if not runs:
        raise SystemExit(f"no runs in {results / 'runs'}")
    rows = [flatten(r) for r in runs]
    # A retried run supersedes the earlier attempt at the same (config, repeat): the latest id wins, so a
    # configuration never gains an extra repeat.
    latest: dict[tuple, str] = {}
    for r in rows:
        latest[(r["config"], r["repeat"])] = max(latest.get((r["config"], r["repeat"]), ""), r["id"])
    for r in rows:
        r["superseded"] = r["id"] != latest[(r["config"], r["repeat"])]
    excluded = [r for r in rows if r["host_stall"] or r["superseded"]]
    with open(results / "summary.csv", "w", newline="", encoding="utf-8") as fh:
        w = csv.DictWriter(fh, fieldnames=list(rows[0]))
        w.writeheader()
        w.writerows(rows)
    agg = aggregate([r for r in rows if r not in excluded])
    made = figures(agg, results / "figures")
    path = results / "report.md"
    text = report(agg, made)
    overloaded = [r for r in rows if r["rig_overloaded"] and r not in excluded]
    if overloaded:
        lines = [f"- {r['id']} {r['config']} (repeat {r['repeat']}): longest telemetry gap {r['max_gap_s']:.1f} s, "
                 f"{r['tick_overruns']} overrun ticks" for r in overloaded]
        text += ("\n## Test rig at capacity\n\nIn these runs the scenario runner (one loop simulating every drone) "
                 "fell behind its 1 Hz schedule because the services and the simulator share one machine's CPU. "
                 "They are kept in the tables: the system still ran, but its latencies there include rig "
                 "saturation.\n\n" + "\n".join(lines) + "\n")
    if excluded:
        def why(r):
            return (f"host paused ({r['max_gap_s']:.0f} s gap)" if r["host_stall"]
                    else "superseded by a later retry of the same repeat")
        lines = [f"- {r['id']} {r['config']} (repeat {r['repeat']}): {why(r)}" for r in excluded]
        text += ("\n## Excluded runs\n\nNot in the tables. A host pause freezes every process, so its "
                 "measurements are not the system's.\n\n" + "\n".join(lines) + "\n")
    path.write_text(text, encoding="utf-8")
    return path
