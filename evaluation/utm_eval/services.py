"""
Owns the processes under test: discovery service, the USS nodes of the current topology, and the live-state
ingester. Infrastructure (Kafka, Redis, PostGIS) stays in Docker Compose and is shared by every topology.

Every process is started by the harness so it can be (re)configured per topology, killed for fault injection,
and measured (CPU seconds via psutil, which also works on Windows where prometheus_client exposes no process
metrics).
"""
from __future__ import annotations

import logging
import socket
import subprocess
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, field
from pathlib import Path

import httpx
import psutil

log = logging.getLogger(__name__)

ROOT = Path(__file__).resolve().parents[2]
DISCOVERY_JAR = ROOT / "discovery-service" / "target" / "discovery-service-0.1.0-SNAPSHOT.jar"
USS_JAR = ROOT / "uss-node" / "target" / "uss-node-0.1.0-SNAPSHOT.jar"
DISCOVERY_PORT, INGEST_METRICS_PORT = 8081, 9101


@dataclass(frozen=True)
class Node:
    uss_id: str
    port: int

    @property
    def url(self) -> str:
        return f"http://localhost:{self.port}"


# The architectures compared. "central" is the baseline: one USS serves every operator, so all planning and
# all tactical monitoring happen in one process and no USS-to-USS coordination exists. The distributed
# topologies run the same code split across autonomous nodes, drones assigned round-robin.
TOPOLOGIES: dict[str, tuple[Node, ...]] = {
    "central": (Node("central", 8082),),
    "dist2": (Node("uss-a", 8082), Node("uss-b", 8083)),
    "dist4": (Node("uss-a", 8082), Node("uss-b", 8083), Node("uss-c", 8084), Node("uss-d", 8085)),
}


def port_open(port: int) -> bool:
    with socket.socket() as s:
        s.settimeout(0.3)
        return s.connect_ex(("127.0.0.1", port)) == 0


def _docker(*args: str, check: bool = True) -> str:
    r = subprocess.run(["docker", *args], capture_output=True, text=True)
    if check and r.returncode != 0:
        raise RuntimeError(f"docker {' '.join(args[:3])}...: {r.stderr.strip() or r.stdout.strip()}")
    return r.stdout


def reset_consumer_group(group: str, topic: str = "utm.telemetry") -> None:
    """
    Move a stopped consumer group to the end of the topic. A restarted USS node otherwise resumes from its
    last commit and replays everything published while it was down (e.g. during another topology's runs).
    """
    _docker("exec", "utm-kafka", "/opt/kafka/bin/kafka-consumer-groups.sh", "--bootstrap-server", "localhost:9092",
            "--group", group, "--topic", topic, "--reset-offsets", "--to-latest", "--execute", check=False)


@dataclass
class Service:
    name: str
    cmd: list[str]
    port: int
    health_url: str
    log_path: Path
    popen: subprocess.Popen | None = None
    _log: object | None = field(default=None, repr=False)

    def start(self) -> None:
        if port_open(self.port):
            raise RuntimeError(f"{self.name}: port {self.port} is already in use; stop the existing process first")
        self._log = open(self.log_path, "a", encoding="utf-8")
        self._log.write(f"\n===== start {time.strftime('%Y-%m-%d %H:%M:%S')}: {' '.join(self.cmd)}\n")
        self._log.flush()
        flags = subprocess.CREATE_NEW_PROCESS_GROUP if sys.platform == "win32" else 0
        self.popen = subprocess.Popen(self.cmd, cwd=ROOT, stdout=self._log, stderr=subprocess.STDOUT,
                                      creationflags=flags)

    @property
    def alive(self) -> bool:
        return self.popen is not None and self.popen.poll() is None

    def wait_healthy(self, timeout_s: float = 180.0) -> None:
        deadline = time.monotonic() + timeout_s
        while time.monotonic() < deadline:
            if not self.alive:
                raise RuntimeError(f"{self.name} exited during start-up; see {self.log_path}")
            try:
                r = httpx.get(self.health_url, timeout=2)
                if r.status_code == 200 and ("UP" in r.text or "# HELP" in r.text):
                    return
            except httpx.HTTPError:
                pass
            time.sleep(1)
        raise RuntimeError(f"{self.name} not healthy after {timeout_s:.0f} s; see {self.log_path}")

    def _procs(self) -> list[psutil.Process]:
        if not self.alive:
            return []
        try:
            p = psutil.Process(self.popen.pid)
            return [p, *p.children(recursive=True)]  # a venv python.exe on Windows is a launcher + child
        except psutil.Error:
            return []

    def cpu_seconds(self) -> float | None:
        total = 0.0
        procs = self._procs()
        for p in procs:
            try:
                t = p.cpu_times()
                total += t.user + t.system
            except psutil.Error:
                pass
        return total if procs else None

    def rss_mb(self) -> float | None:
        procs = self._procs()
        if not procs:
            return None
        total = 0
        for p in procs:
            try:
                total += p.memory_info().rss
            except psutil.Error:
                pass
        return total / 2 ** 20

    def stop(self, kill: bool = False) -> None:
        if self.popen is None:
            return
        if self.alive:
            for p in reversed(self._procs()):
                try:
                    p.kill() if kill else p.terminate()
                except psutil.Error:
                    pass
            try:
                self.popen.wait(timeout=20)
            except subprocess.TimeoutExpired:
                self.popen.kill()
        if self._log:
            self._log.close()
            self._log = None
        # wait for the port so an immediate restart does not collide with the dying process
        deadline = time.monotonic() + 20
        while port_open(self.port) and time.monotonic() < deadline:
            time.sleep(0.25)


class Stack:
    """The services under test for the current topology."""

    def __init__(self, logs: Path, heap: str = "512m", python: str = sys.executable):
        self.logs = logs
        self.heap = heap
        self.python = python
        self.discovery: Service | None = None
        self.ingester: Service | None = None
        self.nodes: dict[str, Service] = {}
        self.topology: str | None = None
        self.avoidance: bool | None = None
        self.node_specs: tuple[Node, ...] = ()

    # ---- lifecycle ---------------------------------------------------------------------------------------

    def _java(self, name: str, jar: Path, port: int, *args: str) -> Service:
        if not jar.exists():
            raise RuntimeError(f"{jar} missing: run `mvn -q package -DskipTests` first")
        return Service(name, ["java", f"-Xmx{self.heap}", "-jar", str(jar), *args], port,
                       f"http://localhost:{port}/actuator/health", self.logs / f"{name}.log")

    def start_base(self) -> None:
        """Discovery service and ingester: shared by every topology, started once."""
        self.discovery = self._java("discovery", DISCOVERY_JAR, DISCOVERY_PORT)
        reset_consumer_group("utm-live-state")
        self.ingester = Service("ingester", [self.python, "-m", "utm_gateway", "ingest",
                                             "--metrics-port", str(INGEST_METRICS_PORT)],
                                INGEST_METRICS_PORT, f"http://localhost:{INGEST_METRICS_PORT}/metrics",
                                self.logs / "ingester.log")
        for s in (self.discovery, self.ingester):
            s.start()
        for s in (self.discovery, self.ingester):
            s.wait_healthy()
        log.info("base services up: discovery :%d, ingester :%d", DISCOVERY_PORT, INGEST_METRICS_PORT)

    def ensure(self, topology: str, avoidance: bool) -> bool:
        """Bring the USS nodes to the requested topology; restarts dead nodes. True if anything (re)started."""
        specs = TOPOLOGIES[topology]
        same = topology == self.topology and avoidance == self.avoidance
        if same and all(self.nodes[n.uss_id].alive for n in specs):
            return False
        if not same:
            self.stop_nodes()
            self.nodes = {}
        self.topology, self.avoidance, self.node_specs = topology, avoidance, specs
        to_start = [n for n in specs if n.uss_id not in self.nodes or not self.nodes[n.uss_id].alive]
        for n in to_start:
            if n.uss_id in self.nodes:
                self.nodes[n.uss_id].stop()
            reset_consumer_group(f"uss-{n.uss_id}-tactical")
            svc = self._java(f"uss-{n.uss_id}", USS_JAR, n.port,
                             f"--server.port={n.port}", f"--utm.uss.id={n.uss_id}",
                             "--utm.weather.mode=stub",  # repeatable: no live forecast in the loop
                             f"--utm.tactical.avoidance={str(avoidance).lower()}")
            svc.start()
            self.nodes[n.uss_id] = svc
        with ThreadPoolExecutor(len(to_start)) as pool:
            list(pool.map(lambda n: self.nodes[n.uss_id].wait_healthy(), to_start))
        log.info("topology %s (avoidance %s): started %s", topology, avoidance, [n.uss_id for n in to_start])
        return True

    def kill(self, uss_id: str) -> None:
        """Crash a node (hard kill, no graceful shutdown): the fault-injection experiments."""
        log.warning("FAULT: killing %s", uss_id)
        self.nodes[uss_id].stop(kill=True)

    def stop_nodes(self) -> None:
        for s in self.nodes.values():
            s.stop()

    def stop_all(self) -> None:
        self.stop_nodes()
        for s in (self.ingester, self.discovery):
            if s:
                s.stop()

    # ---- measurement -------------------------------------------------------------------------------------

    @property
    def uss_urls(self) -> list[str]:
        return [n.url for n in self.node_specs]

    def metric_endpoints(self) -> dict[str, str]:
        eps = {"discovery": f"http://localhost:{DISCOVERY_PORT}/actuator/prometheus",
               "ingester": f"http://localhost:{INGEST_METRICS_PORT}/metrics"}
        eps.update({n.uss_id: f"{n.url}/actuator/prometheus" for n in self.node_specs})
        return eps

    def services(self) -> dict[str, Service]:
        out = {"discovery": self.discovery, "ingester": self.ingester}
        out.update({n.uss_id: self.nodes[n.uss_id] for n in self.node_specs if n.uss_id in self.nodes})
        return {k: v for k, v in out.items() if v is not None}

    def cpu(self) -> dict[str, float | None]:
        return {k: s.cpu_seconds() for k, s in self.services().items()}

    def rss(self) -> dict[str, float | None]:
        return {k: s.rss_mb() for k, s in self.services().items()}

    # ---- state between runs ------------------------------------------------------------------------------

    @staticmethod
    def clean_state() -> None:
        """
        Empty the intent registry and live state between runs. Without it, a killed node's intents stay
        ACTIVATED until their window ends, and contention runs book slots up to 30 min ahead: both would
        turn later runs' plans into conflicts.
        """
        _docker("exec", "utm-postgres", "psql", "-q", "-U", "utm", "-d", "utm", "-c",
                "TRUNCATE operational_intents, subscriptions")
        _docker("exec", "utm-redis", "redis-cli", "FLUSHDB")
