import { test } from "node:test";
import assert from "node:assert/strict";
import { droneConflictStatus, emptyState, reduce } from "./live.js";

const drone = (id, lat = 51.49) => ({ droneId: id, ussId: "uss-a", lat, lon: -0.14, heightAglM: 75 });
const delta = (over) => ({
  type: "delta", drones: [], removedDrones: [], intents: [], removedIntents: [], alerts: [], commands: [], ...over,
});

test("snapshot replaces state and builds the event feed newest first", () => {
  const s = reduce(emptyState(), {
    type: "snapshot", drones: [drone("d1")], trails: { d1: [[51.49, -0.14]] }, intents: [{ id: "i1", state: "ACTIVATED" }],
    zones: [{ id: "z" }], alerts: [{ id: "a2", type: "NONCONFORMING", detectedAt: "2026-11-30T10:00:02Z" }],
    commands: [{ id: "c1", type: "HOLD", issuedAt: "2026-11-30T10:00:03Z" }],
  });
  assert.equal(Object.keys(s.drones).length, 1);
  assert.deepEqual(s.events.map((e) => e.kind), ["command", "alert"]);
});

test("delta moves drones, extends trails and removes landed drones", () => {
  let s = reduce(emptyState(), delta({ drones: [drone("d1", 51.49)] }));
  s = reduce(s, delta({ drones: [drone("d1", 51.491)] }));
  assert.equal(s.trails.d1.length, 2);
  assert.equal(s.drones.d1.lat, 51.491);
  s = reduce(s, delta({ removedDrones: ["d1"] }));
  assert.equal(s.drones.d1, undefined);
  assert.equal(s.trails.d1, undefined);
});

test("conflicts open on prediction, escalate to loss, close on clear", () => {
  let s = reduce(emptyState(), delta({ alerts: [{ id: "1", type: "PREDICTED_CONFLICT", droneId: "a", otherDroneId: "b" }] }));
  assert.deepEqual(droneConflictStatus(s.conflicts), { a: "PREDICTED_CONFLICT", b: "PREDICTED_CONFLICT" });
  s = reduce(s, delta({ alerts: [{ id: "2", type: "SEPARATION_LOSS", droneId: "b", otherDroneId: "a" }] }));
  s = reduce(s, delta({ alerts: [{ id: "3", type: "PREDICTED_CONFLICT", droneId: "a", otherDroneId: "b" }] }));
  assert.equal(droneConflictStatus(s.conflicts).a, "SEPARATION_LOSS", "a prediction must not downgrade a loss");
  s = reduce(s, delta({ alerts: [{ id: "4", type: "CONFLICT_CLEARED", droneId: "a", otherDroneId: "b" }] }));
  assert.deepEqual(s.conflicts, {});
});

test("intents follow the deltas", () => {
  let s = reduce(emptyState(), delta({ intents: [{ id: "i1", state: "ACCEPTED" }] }));
  s = reduce(s, delta({ intents: [{ id: "i1", state: "NONCONFORMING" }] }));
  assert.equal(s.intents.i1.state, "NONCONFORMING");
  s = reduce(s, delta({ removedIntents: ["i1"] }));
  assert.deepEqual(s.intents, {});
});
