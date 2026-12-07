"""
The experiment suites. Each expands to a list of RunSpecs; the runner executes them grouped by topology
(a topology change costs a restart plus warm-up), repeats interleaved within a group.

    safety      Does tactical deconfliction keep drones separated, with and without avoidance, and does
                the architecture change that? Head-on with unmanaged traffic; a drone straying into
                another operator's volume (crossing USSs in the distributed topologies).
    scale       Load: N drones on separate volumes (no conflicts) per topology. Latency, per-node work,
                total CPU, coordination traffic.
    contention  Strategic deconfliction under concurrent writers: N plans for the SAME volume submitted at
                once through every node. Safety invariant (no double booking, checked by an independent
                oracle) and plan latency.
    fault       A node crashes 20 s after take-off, before the stray drone's deviation at 40 s. Who is
                still protected? Centralised: the only node. Distributed: the victim's or the stray's USS.
"""
from __future__ import annotations

from dataclasses import asdict, dataclass, replace

# Far from the illustrative restricted zone, room for a 10 x 10 grid (2.85 km square).
SCALE_ORIGIN = "51.4400,-0.2500"


@dataclass(frozen=True)
class RunSpec:
    suite: str
    variant: str          # human label of the configuration (repeats share it)
    topology: str         # central | dist2 | dist4
    avoidance: bool
    layout: str           # grid | shared | head-on | deviate
    drones: int
    repeat: int
    duration_s: float = 150.0
    lead_s: float = 20.0
    fault_at_s: float = 40.0
    fault_for_s: float = 60.0
    noise_m: float = 1.0  # GNSS noise sigma, seeded by repeat: repeats differ, reruns reproduce
    origin: str | None = None
    book_concurrency: int = 1
    max_alternatives: int = 1
    book_only: bool = False
    kill: str | None = None   # "all" (central) | "stray-owner" | "victim-owner"
    kill_after_s: float = 20.0

    @property
    def config(self) -> str:
        """Identifies the configuration across repeats."""
        return f"{self.suite}/{self.variant}"

    def to_dict(self) -> dict:
        return asdict(self)


def _repeat(specs: list[RunSpec], repeats: int) -> list[RunSpec]:
    return [replace(s, repeat=r) for r in range(repeats) for s in specs]


def safety(repeats: int, quick: bool = False) -> list[RunSpec]:
    base = []
    for avoid in (True, False):
        tag = "avoid" if avoid else "detect-only"
        # head-on: one managed drone and unmanaged traffic; topology is irrelevant (one USS involved)
        base.append(RunSpec("safety", f"head-on/dist2/{tag}", "dist2", avoid, "head-on", 1, 0))
        for topo in ("central", "dist2"):
            base.append(RunSpec("safety", f"deviate/{topo}/{tag}", topo, avoid, "deviate", 2, 0))
    return _repeat(base, repeats)


def scale(repeats: int, quick: bool = False) -> list[RunSpec]:
    sizes = (10, 40) if quick else (10, 25, 50, 100)
    topologies = ("central", "dist2") if quick else ("central", "dist2", "dist4")
    base = [RunSpec("scale", f"grid{n}/{t}", t, True, "grid", n, 0, duration_s=90.0 if quick else 120.0,
                    lead_s=30.0, origin=SCALE_ORIGIN, book_concurrency=4)
            for t in topologies for n in sizes]
    return _repeat(base, min(repeats, 2))  # long runs with low run-to-run variance: 2 repeats suffice


def contention(repeats: int, quick: bool = False) -> list[RunSpec]:
    n = 16 if quick else 30
    topologies = ("central", "dist2") if quick else ("central", "dist2", "dist4")
    base = [RunSpec("contention", f"shared{n}/{t}", t, True, "shared", n, 0, lead_s=60.0, book_only=True,
                    book_concurrency=10, max_alternatives=5, duration_s=300.0)
            for t in topologies]
    return _repeat(base, repeats)


def fault(repeats: int, quick: bool = False) -> list[RunSpec]:
    base = [
        RunSpec("fault", "central/no-fault", "central", True, "deviate", 2, 0),
        RunSpec("fault", "central/kill-central", "central", True, "deviate", 2, 0, kill="all"),
        RunSpec("fault", "dist2/no-fault", "dist2", True, "deviate", 2, 0),
        RunSpec("fault", "dist2/kill-victim-uss", "dist2", True, "deviate", 2, 0, kill="victim-owner"),
        RunSpec("fault", "dist2/kill-stray-uss", "dist2", True, "deviate", 2, 0, kill="stray-owner"),
    ]
    return _repeat(base, repeats)


SUITES = {"safety": safety, "scale": scale, "contention": contention, "fault": fault}


def plan(suites: list[str], repeats: int, quick: bool = False) -> list[RunSpec]:
    """All runs, grouped by (topology, avoidance) to minimise restarts; suite order kept within a group."""
    specs = [s for name in suites for s in SUITES[name](repeats, quick)]
    order = {(s.topology, s.avoidance): i for i, s in reversed(list(enumerate(specs)))}
    return sorted(specs, key=lambda s: order[(s.topology, s.avoidance)])  # stable: keeps repeat interleaving
