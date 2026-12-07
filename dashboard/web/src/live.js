// Pure state handling for the live feed: snapshot + deltas -> what the UI renders.
// No React here so it can be unit-tested with `node --test`.

export const MAX_EVENTS = 200;

export function emptyState() {
  return { drones: {}, trails: {}, intents: {}, zones: [], events: [], conflicts: {} };
}

const TRAIL_POINTS = 60;

function eventTime(e) {
  return e.detectedAt || e.issuedAt || "";
}

function toEvent(kind, m) {
  return { kind, key: `${kind}:${m.id ?? Math.random()}`, at: eventTime(m), ...m };
}

/** Pairs currently in conflict, keyed "a|b" (sorted), from the alert stream. */
function updateConflicts(conflicts, alerts) {
  const next = { ...conflicts };
  for (const a of alerts) {
    if (!a.otherDroneId) continue;
    const key = [a.droneId, a.otherDroneId].sort().join("|");
    if (a.type === "PREDICTED_CONFLICT" || a.type === "SEPARATION_LOSS") {
      // a loss outranks a prediction; don't downgrade an active loss to "predicted"
      if (!(next[key] === "SEPARATION_LOSS" && a.type === "PREDICTED_CONFLICT")) next[key] = a.type;
    } else if (a.type === "CONFLICT_CLEARED") {
      delete next[key];
    }
  }
  return next;
}

function mergeEvents(existing, alerts, commands) {
  const incoming = [...alerts.map((a) => toEvent("alert", a)), ...commands.map((c) => toEvent("command", c))];
  incoming.sort((x, y) => (x.at < y.at ? 1 : -1));
  return [...incoming, ...existing].slice(0, MAX_EVENTS);
}

export function reduce(state, msg) {
  if (msg.type === "snapshot") {
    const drones = Object.fromEntries(msg.drones.map((d) => [d.droneId, d]));
    const intents = Object.fromEntries(msg.intents.map((i) => [i.id, i]));
    const alertsOldestFirst = [...msg.alerts].reverse();
    return {
      drones,
      trails: msg.trails || {},
      intents,
      zones: msg.zones || [],
      events: mergeEvents([], msg.alerts, msg.commands),
      conflicts: updateConflicts({}, alertsOldestFirst),
    };
  }
  if (msg.type !== "delta") return state;

  const drones = { ...state.drones };
  const trails = { ...state.trails };
  for (const d of msg.drones) {
    drones[d.droneId] = d;
    const t = trails[d.droneId] ? [...trails[d.droneId], [d.lat, d.lon]] : [[d.lat, d.lon]];
    trails[d.droneId] = t.length > TRAIL_POINTS ? t.slice(t.length - TRAIL_POINTS) : t;
  }
  let conflicts = state.conflicts;
  for (const id of msg.removedDrones) {
    delete drones[id];
    delete trails[id];
    conflicts = Object.fromEntries(Object.entries(conflicts).filter(([k]) => !k.split("|").includes(id)));
  }
  const intents = { ...state.intents };
  for (const i of msg.intents) intents[i.id] = i;
  for (const id of msg.removedIntents) delete intents[id];

  return {
    ...state,
    drones,
    trails,
    intents,
    events: msg.alerts.length || msg.commands.length ? mergeEvents(state.events, msg.alerts, msg.commands) : state.events,
    conflicts: updateConflicts(conflicts, msg.alerts),
  };
}

/** Worst conflict status per drone: "SEPARATION_LOSS" > "PREDICTED_CONFLICT". */
export function droneConflictStatus(conflicts) {
  const out = {};
  for (const [key, type] of Object.entries(conflicts)) {
    for (const id of key.split("|")) {
      if (out[id] !== "SEPARATION_LOSS") out[id] = type;
    }
  }
  return out;
}
