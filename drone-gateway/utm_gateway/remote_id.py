"""
Encode drone state as an ASTM F3411-style Remote ID position report, the message every other
node consumes from Kafka topic utm.telemetry. Only the schema is borrowed from F3411; there is no
broadcast radio layer. Field names follow F3411's Position Vector / Location message.
"""
from __future__ import annotations

import math
from datetime import datetime, timezone

from .model import DroneSample, format_instant

SCHEMA = "utm.telemetry.v1"


def encode(sample: DroneSample, *, drone_id: str, uss_id: str, intent_id: str | None,
           seq: int, source: str) -> dict:
    m = sample.msg
    vn, ve = m.vx / 100.0, m.vy / 100.0
    speed = math.hypot(vn, ve)
    if m.hdg != 65535:
        track = m.hdg / 100.0
    elif speed > 0.1:
        track = math.degrees(math.atan2(ve, vn)) % 360.0
    else:
        track = None  # F3411 "unknown" direction when hovering with no heading
    return {
        "schema": SCHEMA,
        "droneId": drone_id,
        "ussId": uss_id,
        "intentId": intent_id,
        "seq": seq,
        "source": source,
        "timestamp": format_instant(sample.at),
        "lat": m.lat / 1e7,
        "lon": m.lon / 1e7,
        "altMslM": m.alt / 1000.0,
        "heightAglM": m.relative_alt / 1000.0,
        "speedMs": round(speed, 2),
        "trackDeg": None if track is None else round(track, 1),
        "verticalSpeedMs": round(-m.vz / 100.0, 2),  # F3411 is positive up; MAVLink NED is positive down
        "operationalStatus": "Airborne" if sample.airborne else "Ground",
        "phase": sample.phase,
        # Wall-clock send time, so consumers can measure end-to-end latency independently of sim time.
        "publishedAt": format_instant(datetime.now(timezone.utc)),
    }
