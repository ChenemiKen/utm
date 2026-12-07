"""
Generates infra/grafana/dashboards/utm.json (provisioned into Grafana by docker-compose).
Edit panels here and re-run:  python infra/grafana/generate_dashboard.py

Colour rules (from the project's data-viz method):
  - percentiles p50/p95/p99 take fixed categorical slots 1-3 (validated all-pairs, dark steps);
  - status colours are reserved for state (alert severity, thresholds) and always carry a label;
  - one unit per panel, never a second y-axis.
"""
import json
from pathlib import Path

# Dark-surface steps (Grafana's default theme is dark).
SLOT = ["#338ced", "#e76624", "#00a888", "#d28e05", "#e24d8b", "#0aac23", "#9887ef", "#eb6263"]
GOOD, WARNING, SERIOUS, CRITICAL = "#0aac23", "#fbb315", "#f18a59", "#dc3c3d"
NEUTRAL = "#9c9c9c"

_ids = iter(range(1, 1000))


def target(expr, legend, ref):
    return {"datasource": {"type": "prometheus", "uid": "prometheus"}, "expr": expr,
            "legendFormat": legend, "refId": ref, "range": True}


def fixed(name, color):
    return {"matcher": {"id": "byName", "options": name},
            "properties": [{"id": "color", "value": {"mode": "fixed", "fixedColor": color}}]}


def stat(title, expr, unit, x, y, w=6, h=4, thresholds=None, desc="", decimals=None, no_value="—"):
    steps = thresholds or [{"color": NEUTRAL, "value": None}]
    defaults = {"unit": unit, "noValue": no_value, "color": {"mode": "thresholds"},
                "thresholds": {"mode": "absolute", "steps": steps}}
    if decimals is not None:
        defaults["decimals"] = decimals
    return {"id": next(_ids), "type": "stat", "title": title, "description": desc,
            "gridPos": {"x": x, "y": y, "w": w, "h": h},
            "targets": [target(expr, title, "A")],
            "fieldConfig": {"defaults": defaults, "overrides": []},
            "options": {"reduceOptions": {"calcs": ["lastNotNull"], "fields": "", "values": False},
                        "colorMode": "value", "graphMode": "none", "textMode": "value", "justifyMode": "center"}}


def series(title, targets, unit, x, y, w=12, h=8, overrides=None, desc="", stack=False, bars=False, min0=True):
    custom = {"lineWidth": 2, "fillOpacity": 70 if bars else 0, "pointSize": 8, "showPoints": "never",
              "drawStyle": "bars" if bars else "line", "spanNulls": False, "axisSoftMin": 0 if min0 else None,
              "stacking": {"mode": "normal" if stack else "none"}, "gradientMode": "none"}
    return {"id": next(_ids), "type": "timeseries", "title": title, "description": desc,
            "gridPos": {"x": x, "y": y, "w": w, "h": h}, "targets": targets,
            "fieldConfig": {"defaults": {"unit": unit, "custom": custom, "color": {"mode": "palette-classic"}},
                            "overrides": overrides or []},
            "options": {"legend": {"displayMode": "list", "placement": "bottom", "showLegend": True},
                        "tooltip": {"mode": "multi", "sort": "desc"}}}


def percentiles(title, bucket_metric, unit, x, y, desc, by="", scale=""):
    """p50/p95/p99 from a Prometheus histogram, in fixed slots 1-3."""
    group = f"le{', ' + by if by else ''}"
    suffix = f" {{{{{by}}}}}" if by else ""
    tg = [target(f"histogram_quantile({q}, sum by ({group}) (rate({bucket_metric}[1m]))){scale}",
                 f"p{int(q * 100)}{suffix}", r)
          for q, r in ((0.5, "A"), (0.95, "B"), (0.99, "C"))]
    ov = [] if by else [fixed("p50", SLOT[0]), fixed("p95", SLOT[1]), fixed("p99", SLOT[2])]
    return series(title, tg, unit, x, y, overrides=ov, desc=desc)


def row(title, y):
    return {"id": next(_ids), "type": "row", "title": title, "collapsed": False,
            "gridPos": {"x": 0, "y": y, "w": 24, "h": 1}, "panels": []}


panels = [
    row("Safety (ground truth from the scenario runner, alerts from the USS nodes)", 0),
    stat("Separation violations", "sum(utm_separation_violation_ticks_total)", "none", 0, 1,
         thresholds=[{"color": GOOD, "value": None}, {"color": CRITICAL, "value": 1}],
         desc="Drone-pair ticks inside BOTH minima (50 m horizontal, 15 m vertical), measured by the scenario "
              "runner independently of the USS nodes. Target: 0. Resets with each scenario run.", no_value="no run"),
    # ">= 0" drops the NaN the gauge holds before any pair has been observed, so the tile says "no run".
    stat("Closest approach within 15 m vertical", "min(utm_separation_min_horizontal_m >= 0)", "lengthm", 6, 1,
         thresholds=[{"color": CRITICAL, "value": None}, {"color": WARNING, "value": 50},
                     {"color": GOOD, "value": 75}], decimals=0,
         desc="Smallest horizontal distance between any two airborne drones while vertically closer than 15 m. "
              "Below 50 m is a loss of separation.", no_value="no run"),
    stat("Live drones", "max(utm_live_drones)", "none", 12, 1, desc="Drones in Redis live state (ingester)."),
    stat("Separation-loss alerts (1 h)",
         'sum(increase(utm_alerts_total{type="SEPARATION_LOSS"}[1h])) or vector(0)', "none",
         18, 1, thresholds=[{"color": GOOD, "value": None}, {"color": CRITICAL, "value": 1}], decimals=0,
         desc="SEPARATION_LOSS alerts raised by the USS nodes in the last hour (both sides of a pair report)."),
    series("Alerts by type (per minute)",
           [target("sum by (type) (rate(utm_alerts_total[1m])) * 60", "{{type}}", "A")], "none", 0, 5,
           overrides=[fixed("SEPARATION_LOSS", CRITICAL), fixed("PREDICTED_CONFLICT", SERIOUS),
                      fixed("NONCONFORMING", WARNING), fixed("CONFLICT_CLEARED", GOOD),
                      fixed("CONFORMANCE_RESTORED", NEUTRAL)],
           desc="Status colours: critical = loss, serious = predicted conflict, warning = nonconforming."),
    series("Avoidance commands (per minute)",
           [target("sum by (type) (rate(utm_commands_total[1m])) * 60", "{{type}}", "A")], "none", 12, 5,
           overrides=[fixed("CHANGE_ALTITUDE", SLOT[0]), fixed("HOLD", SLOT[1]), fixed("RESUME", SLOT[2])]),

    row("Latency", 13),
    percentiles("Conflict detection latency (gateway send -> alert)", "utm_alert_detection_latency_milliseconds_bucket",
                "ms", 0, 14, "End-to-end: report leaves the gateway, crosses Kafka, USS assesses it and raises the alert."),
    percentiles("Command latency (USS decision -> drone)", "utm_gateway_command_latency_ms_bucket", "ms", 12, 14,
                "From the USS issuing a command on utm.commands to the gateway applying it to the drone."),
    percentiles("Telemetry consume latency at the USS nodes", "utm_telemetry_consume_latency_milliseconds_bucket",
                "ms", 0, 22, "Gateway send -> USS node consumes the report from Kafka."),
    percentiles("Live-state latency (gateway send -> Redis)", "utm_ingest_latency_ms_bucket", "ms", 12, 22,
                "Gateway send -> report written to Redis by the ingester."),
    percentiles("Plan acceptance time", "utm_plan_duration_seconds_bucket", "s", 0, 30,
                "POST /v1/operations end to end: validation, airspace, weather, atomic registration, alternatives."),
    percentiles("Atomic registration (incl. advisory-lock wait)", "utm_intents_register_duration_seconds_bucket", "s",
                12, 30, "Discovery service register-if-clear. Lock wait grows with concurrent writers: the scaling limit."),

    row("Throughput and health", 38),
    series("Telemetry throughput (reports/s)",
           [target("sum(rate(utm_gateway_reports_total[1m]))", "published by gateway", "A"),
            target("sum(rate(utm_ingest_reports_total[1m]))", "ingested to Redis", "B")], "reqps", 0, 39, w=8,
           overrides=[fixed("published by gateway", SLOT[0]), fixed("ingested to Redis", SLOT[1])]),
    series("Plans by outcome (per 5 min)",
           [target("sum by (status) (increase(utm_plans_total[5m]))", "{{status}}", "A")], "none", 8, 39, w=8,
           bars=True, stack=True,
           overrides=[fixed(s, c) for s, c in zip(
               ["ACCEPTED", "ALTERNATIVE_OFFERED", "REJECTED_CONFLICT", "REJECTED_AIRSPACE", "REJECTED_WEATHER",
                "REJECTED_INVALID"], SLOT)]),
    percentiles("Tactical processing per report", "utm_tactical_processing_seconds_bucket", "s", 16, 39,
                "Conformance + Redis neighbour search + prediction + avoidance for one report, per USS.", by="uss")
    | {"gridPos": {"x": 16, "y": 39, "w": 8, "h": 8}},
    series("Scrape targets up", [target("up", "{{job}} {{instance}}", "A")], "none", 0, 47, w=24, h=6,
           desc="1 = Prometheus can scrape it. The gateway is only up while a scenario runs."),
]

dashboard = {
    "uid": "utm-overview", "title": "UTM overview", "tags": ["utm"], "timezone": "browser",
    "schemaVersion": 39, "version": 1, "refresh": "5s", "time": {"from": "now-15m", "to": "now"},
    "panels": panels, "templating": {"list": []}, "annotations": {"list": []},
}

out = Path(__file__).parent / "dashboards" / "utm.json"
out.write_text(json.dumps(dashboard, indent=2) + "\n", encoding="utf-8")
print(f"wrote {out} ({len(panels)} panels)")
