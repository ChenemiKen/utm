import { useEffect, useMemo, useReducer, useState } from "react";
import { droneConflictStatus, emptyState, reduce } from "./live.js";
import MapView from "./MapView.jsx";
import Sidebar from "./Sidebar.jsx";

function useLiveFeed() {
  const [state, dispatch] = useReducer(reduce, undefined, emptyState);
  const [connected, setConnected] = useState(false);

  useEffect(() => {
    let ws;
    let retry;
    let closed = false;
    const connect = () => {
      const proto = location.protocol === "https:" ? "wss" : "ws";
      ws = new WebSocket(`${proto}://${location.host}/ws`);
      ws.onopen = () => setConnected(true);
      ws.onmessage = (e) => dispatch(JSON.parse(e.data)); // snapshot first, then deltas
      ws.onclose = () => {
        setConnected(false);
        if (!closed) retry = setTimeout(connect, 2000); // the API restarted: reconnect and resnapshot
      };
    };
    connect();
    return () => {
      closed = true;
      clearTimeout(retry);
      ws?.close();
    };
  }, []);

  return { state, connected };
}

export default function App() {
  const { state, connected } = useLiveFeed();
  const [selected, setSelected] = useState(null);
  const conflictByDrone = useMemo(() => droneConflictStatus(state.conflicts), [state.conflicts]);

  const drones = Object.values(state.drones);
  const intents = Object.values(state.intents);
  const airborne = drones.filter((d) => d.operationalStatus === "Airborne").length;
  const nonconforming = intents.filter((i) => i.state === "NONCONFORMING").length;
  const conflicts = Object.keys(state.conflicts).length;

  return (
    <div className="app">
      <header className="topbar">
        <h1>UTM Live</h1>
        <div className="kpis" role="list">
          <Kpi label="Airborne" value={airborne} />
          <Kpi label="Active intents" value={intents.length} />
          <Kpi label="Nonconforming" value={nonconforming} status={nonconforming ? "warning" : null} />
          <Kpi label="Open conflicts" value={conflicts} status={conflicts ? "serious" : null} />
        </div>
        <span className={`conn ${connected ? "ok" : "down"}`} role="status">
          {connected ? "● Live" : "○ Reconnecting…"}
        </span>
      </header>
      <main className="body">
        <MapView state={state} conflictByDrone={conflictByDrone} selected={selected} onSelect={setSelected} />
        <Sidebar state={state} conflictByDrone={conflictByDrone} selected={selected} onSelect={setSelected} />
      </main>
    </div>
  );
}

function Kpi({ label, value, status }) {
  return (
    <div className="kpi" role="listitem">
      <span className="kpi-value">{value}</span>
      <span className="kpi-label">
        {status && <span className={`dot status-${status}`} aria-hidden="true" />}
        {label}
      </span>
    </div>
  );
}
