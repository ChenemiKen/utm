"""
Executes RunSpecs against the live stack and writes one JSON record per run.

Per run:  topology up (restart + warm-up only when it changes or a node died)  ->  clean intent registry and
live state  ->  scrape every service + CPU  ->  start the Kafka recorder  ->  run the scenario (the gateway is
a separate process, as it would be in the field; a node is killed on cue for fault runs)  ->  scrape again
and subtract  ->  record.
"""
from __future__ import annotations

import json
import logging
import re
import subprocess
import sys
import threading
import time
from datetime import datetime, timezone
from pathlib import Path

from utm_gateway.model import Volume4D

from . import metrics, oracle
from .experiments import RunSpec
from .recorder import Recorder, summarise_alerts
from .services import ROOT, Stack

log = logging.getLogger(__name__)

ACTIVATED = re.compile(r"\]: activated at ")
# Telemetry is sent at 1 Hz. A longer gap means the whole host paused (sleep, scan, swap): every process froze,
# so latencies and separation from that run are not the system's. Seen once in smoke testing (80 s).
HOST_STALL_GAP_S = 3.0
WARMUP_ORIGIN = "51.4200,-0.3200"


def gateway_cmd(python: str, spec: RunSpec, uss_urls: list[str], prefix: str, result: Path | None,
                metrics_port: int = 9102) -> list[str]:
    cmd = [python, "-u", "-m", "utm_gateway", "scenario", "--layout", spec.layout, "--drones", str(spec.drones),
           "--duration", str(spec.duration_s), "--lead", str(spec.lead_s), "--fault-at", str(spec.fault_at_s),
           "--fault-for", str(spec.fault_for_s), "--noise", str(spec.noise_m), "--seed", str(1000 + spec.repeat),
           "--prefix", prefix, "--book-concurrency", str(spec.book_concurrency),
           "--max-alternatives", str(spec.max_alternatives),
           "--metrics-port", str(metrics_port)]
    for u in uss_urls:
        cmd += ["--uss", u]
    if spec.origin:
        cmd += ["--origin", spec.origin]
    if spec.book_only:
        cmd.append("--book-only")
    if result is not None:
        cmd += ["--result-json", str(result)]
    return cmd


class Runner:
    def __init__(self, stack: Stack, out: Path, python: str = sys.executable):
        self.stack = stack
        self.out = out.resolve()
        self.python = python
        (out / "runs").mkdir(parents=True, exist_ok=True)
        (out / "gateway-logs").mkdir(parents=True, exist_ok=True)
        self._warmups = 0

    # ---- warm-up -----------------------------------------------------------------------------------------

    def warm_up(self) -> None:
        """
        Exercise planning and the tactical path on the fresh JVMs before anything is measured (JIT, connection
        pools, Kafka metadata). Without it the first plan after a restart took ~6.8 s.
        """
        self._warmups += 1
        spec = RunSpec("warmup", "warmup", self.stack.topology, True, "grid", 2 * len(self.stack.node_specs), 0,
                       duration_s=45.0, lead_s=8.0, origin=WARMUP_ORIGIN, noise_m=0.0)
        prefix = f"warm{self._warmups}"
        log.info("warm-up flight (%s, %d drones)", self.stack.topology, spec.drones)
        with open(self.out / "gateway-logs" / f"{prefix}.log", "w", encoding="utf-8") as fh:
            subprocess.run(gateway_cmd(self.python, spec, self.stack.uss_urls, prefix, None, metrics_port=0),
                           cwd=ROOT, stdout=fh, stderr=subprocess.STDOUT, timeout=300)

    # ---- one run -----------------------------------------------------------------------------------------

    def execute(self, spec: RunSpec, index: int) -> dict:
        run_id = f"r{index:03d}"
        if self.stack.ensure(spec.topology, spec.avoidance):
            self.stack.clean_state()
            self.warm_up()
        self.stack.clean_state()
        time.sleep(2)  # ingester/USS caches see an empty registry; Redis TTLs need nothing

        endpoints = self.stack.metric_endpoints()
        before = {k: metrics.scrape(u) for k, u in endpoints.items()}
        cpu0 = self.stack.cpu()
        rec = Recorder(prefix=f"{run_id}-")
        rec.start()

        result_path = self.out / "runs" / f"{run_id}.gateway.json"
        cmd = gateway_cmd(self.python, spec, self.stack.uss_urls, run_id, result_path)
        log.info("%s %s (repeat %d): %s", run_id, spec.config, spec.repeat, " ".join(cmd[3:]))
        killed: dict | None = None
        started = time.monotonic()
        start_wall = datetime.now(timezone.utc)
        gw_log = open(self.out / "gateway-logs" / f"{run_id}.log", "w", encoding="utf-8")
        proc = subprocess.Popen(cmd, cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                                encoding="utf-8", errors="replace")
        timer: threading.Timer | None = None
        timeout_s = spec.lead_s + spec.duration_s + 240
        for line in proc.stdout:
            gw_log.write(line)
            if spec.kill and timer is None and ACTIVATED.search(line):
                victim = self._kill_target(spec)
                killed = {"uss_id": victim, "after_s": spec.kill_after_s}

                def fire(v=victim, k=killed):
                    k["at"] = datetime.now(timezone.utc).isoformat()
                    self.stack.kill(v)

                timer = threading.Timer(spec.kill_after_s, fire)
                timer.start()
            if time.monotonic() - started > timeout_s:
                log.error("%s: gateway exceeded %.0f s, terminating", run_id, timeout_s)
                proc.kill()
                break
        exit_code = proc.wait()
        gw_log.close()
        log.info("%s: gateway exited (%d) after %.0f s", run_id, exit_code, time.monotonic() - started)
        if timer:
            timer.join()
        t = time.monotonic()
        rec.stop()
        end_wall = datetime.now(timezone.utc)
        after = {k: metrics.scrape(u) for k, u in endpoints.items()}
        cpu1 = self.stack.cpu()
        log.info("%s: recorder stopped and services scraped in %.1f s", run_id, time.monotonic() - t)
        gateway = json.loads(result_path.read_text(encoding="utf-8")) if result_path.exists() else None

        record = {
            "id": run_id, "config": spec.config, "spec": spec.to_dict(),
            "nodes": [n.uss_id for n in self.stack.node_specs],
            "wall": {"start": start_wall.isoformat(), "end": end_wall.isoformat(),
                     "duration_s": (end_wall - start_wall).total_seconds()},
            "gateway_exit": exit_code, "gateway": gateway, "killed": killed,
            "tactical": summarise_alerts(rec.alerts, rec.commands),
            "alerts": rec.alerts, "commands": rec.commands,
            "services": service_metrics(before, after, [n.uss_id for n in self.stack.node_specs]),
            "cpu_s": {k: (None if cpu1.get(k) is None or cpu0.get(k) is None else round(cpu1[k] - cpu0[k], 3))
                      for k in cpu0},
            "rss_mb": self.stack.rss(),
        }
        if gateway:
            record["oracle"] = check_bookings(gateway.get("bookings", []))
            gap = max((f.get("max_gap_s", 0) for f in gateway.get("flights", [])), default=0)
            record["host_stall"] = gap > HOST_STALL_GAP_S
            if record["host_stall"]:
                log.warning("%s: %.0f s gap in telemetry: the host stalled; this run will be excluded", run_id, gap)
        (self.out / "runs" / f"{run_id}.json").write_text(json.dumps(record, indent=1), encoding="utf-8")
        if gateway is None:
            raise RuntimeError(f"{run_id}: the gateway wrote no result (exit {exit_code}); "
                               f"see gateway-logs/{run_id}.log")
        return record

    def _kill_target(self, spec: RunSpec) -> str:
        nodes = [n.uss_id for n in self.stack.node_specs]
        if spec.kill == "all" or len(nodes) == 1:
            return nodes[0]
        # bookings go round-robin: drone index 0 (the stray in "deviate") -> nodes[0], index 1 (victim) -> nodes[1]
        return nodes[0] if spec.kill == "stray-owner" else nodes[1 % len(nodes)]


def check_bookings(bookings: list[dict]) -> dict:
    vols = {b["intent"]["id"]: Volume4D.from_json(b["intent"]["volume"]) for b in bookings if b.get("intent")}
    bad = oracle.double_bookings(vols)
    return {"accepted": len(vols), "double_bookings": bad}


def service_metrics(before: dict, after: dict, uss_ids: list[str]) -> dict:
    """Per-run deltas, summarised. A service whose 'after' scrape failed (killed) is reported as such."""
    d = {k: (metrics.diff(after[k], before.get(k)) if after.get(k) is not None else None) for k in after}
    uss = [d[u] for u in uss_ids if d.get(u) is not None]
    ms = 1000.0

    def node(s):
        return {
            "consume_latency_ms": metrics.summarise([s], "utm_telemetry_consume_latency_milliseconds"),
            "tactical_processing_ms": metrics.summarise([s], "utm_tactical_processing_seconds", ms),
            "detection_latency_ms": metrics.summarise([s], "utm_alert_detection_latency_milliseconds"),
            "plan_ms": metrics.summarise([s], "utm_plan_duration_seconds", ms),
            "telemetry_consumed": metrics.total([s], "utm_telemetry_consumed_total"),
            "telemetry_consumed_own": metrics.total([s], "utm_telemetry_consumed_total", own="true"),
            "notifications_sent": metrics.total([s], "utm_notifications_sent_total"),
            "notifications_failed": metrics.total([s], "utm_notifications_sent_total", outcome="failed"),
            "subscription_calls": metrics.total([s], "utm_subscriptions_calls_total"),
            "http_requests": metrics.total([s], "http_server_requests_seconds_count"),
            "notifications_received": metrics.total([s], "http_server_requests_seconds_count",
                                                     uri="/uss/v1/notifications/intents"),
        }

    out: dict = {"scrape_failed": sorted(k for k, v in d.items() if v is None)}
    out["uss"] = {u: (node(d[u]) if d.get(u) is not None else None) for u in uss_ids}
    out["uss_all"] = {
        "consume_latency_ms": metrics.summarise(uss, "utm_telemetry_consume_latency_milliseconds"),
        "tactical_processing_ms": metrics.summarise(uss, "utm_tactical_processing_seconds", ms),
        "plan_ms": metrics.summarise(uss, "utm_plan_duration_seconds", ms),
        "telemetry_consumed": metrics.total(uss, "utm_telemetry_consumed_total"),
        "telemetry_consumed_own": metrics.total(uss, "utm_telemetry_consumed_total", own="true"),
        "notifications_sent": metrics.total(uss, "utm_notifications_sent_total"),
        "subscription_calls": metrics.total(uss, "utm_subscriptions_calls_total"),
    }
    if d.get("discovery") is not None:
        dsc = [d["discovery"]]
        out["discovery"] = {
            "register_ms": metrics.summarise(dsc, "utm_intents_register_duration_seconds", ms),
            "http_requests": metrics.total(dsc, "http_server_requests_seconds_count"),
        }
    if d.get("ingester") is not None:
        ing = [d["ingester"]]
        out["ingester"] = {"ingest_latency_ms": metrics.summarise(ing, "utm_ingest_latency_ms"),
                           "reports": metrics.total(ing, "utm_ingest_reports_total")}
    return out
