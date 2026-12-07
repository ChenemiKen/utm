from utm_dashboard.view import TRAIL_POINTS, LiveView


def report(drone, lat=51.49, lon=-0.14, status="Airborne", phase="CRUISE"):
    return {"droneId": drone, "ussId": "uss-a", "intentId": "i-1", "timestamp": "2026-11-30T10:00:00Z",
            "lat": lat, "lon": lon, "heightAglM": 75.0, "speedMs": 10.0, "trackDeg": 90.0, "verticalSpeedMs": 0.0,
            "operationalStatus": status, "phase": phase, "schema": "utm.telemetry.v1", "altMslM": 75.0}


def intent(iid, state, version):
    return {"id": iid, "ussId": "uss-a", "state": state, "version": version,
            "volume": {"footprint": [], "altMinM": 50, "altMaxM": 100}}


def test_telemetry_goes_into_drones_trails_and_the_next_delta_only():
    v = LiveView()
    v.apply("utm.telemetry", report("d1"), now=0)
    v.apply("utm.telemetry", report("d1", lat=51.4901), now=1)
    d = v.drain()
    assert [x["droneId"] for x in d["drones"]] == ["d1"], "one entry per drone per delta: the latest"
    assert d["drones"][0]["lat"] == 51.4901
    assert "schema" not in d["drones"][0], "only the fields the map needs are forwarded"
    assert len(v.trails["d1"]) == 2
    assert v.drain() is None, "nothing changed since"


def test_trail_is_bounded():
    v = LiveView()
    for i in range(TRAIL_POINTS + 10):
        v.apply("utm.telemetry", report("d1", lat=51.49 + i * 1e-5), now=i)
    assert len(v.trails["d1"]) == TRAIL_POINTS


def test_landed_drone_leaves_the_map():
    v = LiveView()
    v.apply("utm.telemetry", report("d1"), now=0)
    v.drain()
    v.apply("utm.telemetry", report("d1", status="Ground", phase="LANDED"), now=1)
    d = v.drain()
    assert d["removedDrones"] == ["d1"] and "d1" not in v.drones and "d1" not in v.trails


def test_silent_drone_expires():
    v = LiveView(drone_ttl_s=10)
    v.apply("utm.telemetry", report("d1"), now=0)
    v.drain()
    v.expire(now=5)
    assert "d1" in v.drones
    v.expire(now=11)
    assert v.drain()["removedDrones"] == ["d1"]


def test_intents_follow_their_lifecycle_and_ignore_stale_events():
    v = LiveView()
    v.apply("utm.intents", {"type": "CREATED", "intent": intent("i-1", "ACCEPTED", 1)})
    v.apply("utm.intents", {"type": "STATE_CHANGED", "intent": intent("i-1", "NONCONFORMING", 3)})
    v.apply("utm.intents", {"type": "STATE_CHANGED", "intent": intent("i-1", "ACTIVATED", 2)})  # late
    assert v.intents["i-1"]["state"] == "NONCONFORMING"
    v.drain()
    v.apply("utm.intents", {"type": "STATE_CHANGED", "intent": intent("i-1", "ENDED", 4)})
    d = v.drain()
    assert d["removedIntents"] == ["i-1"] and not v.intents


def test_alerts_are_newest_first_and_capped():
    v = LiveView(max_alerts=3)
    for i in range(5):
        v.apply("utm.alerts", {"id": str(i), "type": "PREDICTED_CONFLICT"})
    assert [a["id"] for a in v.alerts] == ["4", "3", "2"]
    assert len(v.drain()["alerts"]) == 5, "the delta still carries every new alert"


def test_snapshot_has_everything_a_new_client_needs():
    v = LiveView()
    v.zones = [{"id": "NFZ"}]
    v.apply("utm.telemetry", report("d1"), now=0)
    v.apply("utm.intents", {"intent": intent("i-1", "ACTIVATED", 2)})
    v.apply("utm.commands", {"type": "HOLD", "droneId": "d1"})
    s = v.snapshot()
    assert s["type"] == "snapshot" and len(s["drones"]) == 1 and len(s["intents"]) == 1
    assert s["trails"]["d1"] and s["zones"] == [{"id": "NFZ"}] and s["commands"][0]["type"] == "HOLD"
