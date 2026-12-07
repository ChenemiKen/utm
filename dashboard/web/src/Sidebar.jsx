import { useState } from "react";
import { ALERT_STYLE, COMMAND_LABEL, ussColor } from "./colors.js";

const FILTERS = [
  { id: "all", label: "All" },
  { id: "alert", label: "Alerts" },
  { id: "command", label: "Commands" },
];

export default function Sidebar({ state, conflictByDrone, selected, onSelect }) {
  const [filter, setFilter] = useState("all");
  const events = state.events.filter((e) => filter === "all" || e.kind === filter);
  const drones = Object.values(state.drones).sort((a, b) => a.droneId.localeCompare(b.droneId));

  return (
    <aside className="sidebar">
      <section className="panel events" aria-label="Events">
        <div className="panel-head">
          <h2>Events</h2>
          <div className="chips" role="tablist">
            {FILTERS.map((f) => (
              <button key={f.id} role="tab" aria-selected={filter === f.id}
                      className={filter === f.id ? "chip on" : "chip"} onClick={() => setFilter(f.id)}>
                {f.label}
              </button>
            ))}
          </div>
        </div>
        <ol className="feed">
          {events.length === 0 && <li className="empty">No alerts or commands yet.</li>}
          {events.map((e) => (
            <li key={e.key} className={e.droneId === selected ? "sel" : ""}>
              <button className="event" onClick={() => e.droneId && onSelect(e.droneId)}>
                {e.kind === "alert" ? <AlertRow a={e} /> : <CommandRow c={e} />}
              </button>
            </li>
          ))}
        </ol>
      </section>

      <section className="panel drones" aria-label="Drones">
        <div className="panel-head"><h2>Drones <span className="count">{drones.length}</span></h2></div>
        <div className="table-wrap">
          <table>
            <thead>
              <tr><th>Drone</th><th>USS</th><th className="num">Alt m</th><th className="num">m/s</th><th>Phase</th></tr>
            </thead>
            <tbody>
              {drones.length === 0 && <tr><td colSpan={5} className="empty">No drones airborne.</td></tr>}
              {drones.map((d) => {
                const c = conflictByDrone[d.droneId];
                return (
                  <tr key={d.droneId} className={d.droneId === selected ? "sel" : ""} onClick={() => onSelect(d.droneId)}>
                    <td>
                      <span className="dot" style={{ background: ussColor(d.ussId) }} aria-hidden="true" />
                      {d.droneId}
                      {c && <span className={`tag status-${c === "SEPARATION_LOSS" ? "critical" : "serious"}`}>
                        {c === "SEPARATION_LOSS" ? "⛔ loss" : "▲ conflict"}</span>}
                    </td>
                    <td>{d.ussId === "none" ? "unmanaged" : d.ussId}</td>
                    <td className="num">{d.heightAglM?.toFixed(0)}</td>
                    <td className="num">{d.speedMs?.toFixed(1)}</td>
                    <td className="muted">{d.phase}</td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      </section>
    </aside>
  );
}

function time(iso) {
  return iso ? iso.slice(11, 19) : "";
}

function AlertRow({ a }) {
  const s = ALERT_STYLE[a.type] ?? { status: "warning", icon: "•", label: a.type };
  return (
    <>
      <span className={`badge status-${s.status}`} aria-hidden="true">{s.icon}</span>
      <span className="ev-body">
        <span className="ev-title">{s.label}</span>
        <span className="ev-detail">
          {a.droneId}{a.otherDroneId ? ` ↔ ${a.otherDroneId}` : ""}{a.detail ? ` · ${a.detail}` : ""}
        </span>
        <span className="ev-meta">
          {time(a.detectedAt)} · {a.ussId}
          {a.detectionLatencyMs >= 0 ? ` · detected in ${Math.round(a.detectionLatencyMs)} ms` : ""}
        </span>
      </span>
    </>
  );
}

function CommandRow({ c }) {
  return (
    <>
      <span className="badge command" aria-hidden="true">⇅</span>
      <span className="ev-body">
        <span className="ev-title">
          {COMMAND_LABEL[c.type] ?? c.type}{c.targetAltM != null ? ` to ${Math.round(c.targetAltM)} m` : ""} → {c.droneId}
        </span>
        <span className="ev-detail">{c.reason}</span>
        <span className="ev-meta">{time(c.issuedAt)} · {c.ussId}</span>
      </span>
    </>
  );
}
