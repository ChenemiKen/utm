"""
The dashboard's picture of the airspace, built from the Kafka streams. Pure and synchronous so it can
be unit-tested; the server wraps it in a lock and feeds it from a consumer thread.

Clients get one snapshot on connect, then small deltas (only what changed since the last broadcast),
so 20+ drones at 1 Hz cost a few kB/s per browser rather than re-sending the world.
"""
from __future__ import annotations

import time
from collections import deque
from dataclasses import dataclass, field

TRAIL_POINTS = 60  # ~1 minute of track per drone at 1 Hz
ACTIVE_STATES = {"ACCEPTED", "ACTIVATED", "NONCONFORMING", "CONTINGENT"}

TELEMETRY_FIELDS = ("droneId", "ussId", "intentId", "timestamp", "lat", "lon", "heightAglM", "speedMs",
                    "trackDeg", "verticalSpeedMs", "operationalStatus", "phase")


@dataclass
class LiveView:
    drone_ttl_s: float = 10.0
    max_alerts: int = 200
    max_commands: int = 100

    drones: dict[str, dict] = field(default_factory=dict)
    trails: dict[str, deque] = field(default_factory=dict)
    intents: dict[str, dict] = field(default_factory=dict)
    alerts: deque = field(default_factory=deque)
    commands: deque = field(default_factory=deque)
    zones: list[dict] = field(default_factory=list)

    _seen: dict[str, float] = field(default_factory=dict)
    _d_drones: dict[str, dict] = field(default_factory=dict)
    _d_removed: set[str] = field(default_factory=set)
    _d_intents: dict[str, dict] = field(default_factory=dict)
    _d_intents_removed: set[str] = field(default_factory=set)
    _d_alerts: list[dict] = field(default_factory=list)
    _d_commands: list[dict] = field(default_factory=list)

    # ---- inputs ----------------------------------------------------------------------------------

    def apply(self, topic: str, msg: dict, now: float | None = None) -> None:
        now = time.time() if now is None else now
        if topic == "utm.telemetry":
            self._telemetry(msg, now)
        elif topic == "utm.intents":
            intent = msg.get("intent") or {}
            if intent.get("id"):
                self.upsert_intent(intent)
        elif topic == "utm.alerts":
            self._push(self.alerts, self._d_alerts, msg, self.max_alerts)
        elif topic == "utm.commands":
            self._push(self.commands, self._d_commands, msg, self.max_commands)

    def upsert_intent(self, intent: dict) -> None:
        iid = intent["id"]
        known = self.intents.get(iid)
        if known and known.get("version", 0) > intent.get("version", 0):
            return  # out-of-order event: keep the newer one
        if intent.get("state") in ACTIVE_STATES:
            self.intents[iid] = intent
            self._d_intents[iid] = intent
            self._d_intents_removed.discard(iid)
        elif iid in self.intents:
            del self.intents[iid]
            self._d_intents.pop(iid, None)
            self._d_intents_removed.add(iid)

    def _telemetry(self, r: dict, now: float) -> None:
        drone = r.get("droneId")
        if not drone or r.get("lat") is None:
            return
        slim = {k: r.get(k) for k in TELEMETRY_FIELDS}
        if slim["operationalStatus"] != "Airborne" and slim["phase"] in ("LANDED",):
            self._remove_drone(drone)  # landed or left the area: off the map
            return
        self.drones[drone] = slim
        self._seen[drone] = now
        trail = self.trails.setdefault(drone, deque(maxlen=TRAIL_POINTS))
        trail.append([round(r["lat"], 6), round(r["lon"], 6)])
        self._d_drones[drone] = slim
        self._d_removed.discard(drone)

    @staticmethod
    def _push(buf: deque, delta: list, msg: dict, cap: int) -> None:
        buf.appendleft(msg)
        while len(buf) > cap:
            buf.pop()
        delta.append(msg)

    def _remove_drone(self, drone: str) -> None:
        if drone in self.drones:
            del self.drones[drone]
            self._d_removed.add(drone)
        self.trails.pop(drone, None)
        self._seen.pop(drone, None)
        self._d_drones.pop(drone, None)

    def expire(self, now: float | None = None) -> None:
        """Drop drones that stopped reporting (gateway stopped, link lost)."""
        now = time.time() if now is None else now
        for drone, seen in list(self._seen.items()):
            if now - seen > self.drone_ttl_s:
                self._remove_drone(drone)

    # ---- outputs ---------------------------------------------------------------------------------

    def snapshot(self) -> dict:
        return {
            "type": "snapshot",
            "drones": list(self.drones.values()),
            "trails": {d: list(t) for d, t in self.trails.items()},
            "intents": list(self.intents.values()),
            "alerts": list(self.alerts),
            "commands": list(self.commands),
            "zones": self.zones,
        }

    def drain(self) -> dict | None:
        """Everything that changed since the last drain, or None if nothing did."""
        if not (self._d_drones or self._d_removed or self._d_intents or self._d_intents_removed
                or self._d_alerts or self._d_commands):
            return None
        delta = {
            "type": "delta",
            "drones": list(self._d_drones.values()),
            "removedDrones": sorted(self._d_removed),
            "intents": list(self._d_intents.values()),
            "removedIntents": sorted(self._d_intents_removed),
            "alerts": self._d_alerts,
            "commands": self._d_commands,
        }
        self._d_drones, self._d_removed = {}, set()
        self._d_intents, self._d_intents_removed = {}, set()
        self._d_alerts, self._d_commands = [], []
        return delta
