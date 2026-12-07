import { useEffect, useRef } from "react";
import { CircleMarker, MapContainer, Polygon, Polyline, TileLayer, Tooltip, useMap } from "react-leaflet";
import { INTENT_STYLE, knownUss, ussColor } from "./colors.js";

const LONDON = [51.495, -0.13];
const M_PER_DEG_LAT = 111_320;

function ring(footprint) {
  return footprint.map((p) => [p.lat, p.lon]);
}

/** A short line ahead of the drone showing its direction of travel (~8 s at its speed, min 25 m). */
function headingLine(d) {
  if (d.trackDeg == null || !d.speedMs) return null;
  const len = Math.max(25, d.speedMs * 8);
  const t = (d.trackDeg * Math.PI) / 180;
  const dLat = (len * Math.cos(t)) / M_PER_DEG_LAT;
  const dLon = (len * Math.sin(t)) / (M_PER_DEG_LAT * Math.cos((d.lat * Math.PI) / 180));
  return [[d.lat, d.lon], [d.lat + dLat, d.lon + dLon]];
}

/** Fit the view once, to the first operations or zones we learn about. */
function FitOnce({ state }) {
  const map = useMap();
  const done = useRef(false);
  useEffect(() => {
    if (done.current) return;
    const pts = [
      ...Object.values(state.intents).flatMap((i) => ring(i.volume.footprint)),
      ...Object.values(state.drones).map((d) => [d.lat, d.lon]),
    ];
    if (pts.length) {
      map.fitBounds(pts, { padding: [40, 40], maxZoom: 17 });
      done.current = true;
    }
  }, [state, map]);
  return null;
}

function FocusOn({ drone }) {
  const map = useMap();
  const last = useRef(null);
  useEffect(() => {
    if (drone && last.current !== drone.droneId) {
      map.panTo([drone.lat, drone.lon]);
      last.current = drone.droneId;
    }
    if (!drone) last.current = null;
  }, [drone, map]);
  return null;
}

export default function MapView({ state, conflictByDrone, selected, onSelect }) {
  const drones = Object.values(state.drones);
  const selectedDrone = selected ? state.drones[selected] : null;

  return (
    <section className="map-wrap" aria-label="Live airspace map">
      <MapContainer center={LONDON} zoom={15} className="map" preferCanvas={false}>
        <TileLayer
          attribution='&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors'
          url="https://tile.openstreetmap.org/{z}/{x}/{y}.png"
          className="basemap"
        />
        <FitOnce state={state} />
        <FocusOn drone={selectedDrone} />

        {state.zones.map((z) => (
          <Polygon key={z.id} positions={ring(z.footprint)}
                   pathOptions={{ color: "var(--status-critical)", weight: 2, dashArray: "2 6", fillOpacity: 0.08 }}>
            <Tooltip sticky>{z.name} · restricted {z.altMinM}–{z.altMaxM} m</Tooltip>
          </Polygon>
        ))}

        {Object.values(state.intents).map((i) => {
          const s = INTENT_STYLE[i.state] ?? INTENT_STYLE.ACCEPTED;
          return (
            <Polygon key={i.id} positions={ring(i.volume.footprint)}
                     pathOptions={{ color: s.color, weight: i.state === "NONCONFORMING" ? 3 : 1.5,
                                    dashArray: s.dashArray, fillOpacity: i.state === "ACTIVATED" ? 0.06 : 0.03 }}>
              <Tooltip sticky>
                <strong>{i.ussId}</strong> · {s.label}<br />
                {i.volume.altMinM}–{i.volume.altMaxM} m · until {i.volume.timeEnd?.slice(11, 19)}Z
              </Tooltip>
            </Polygon>
          );
        })}

        {drones.map((d) => (
          <Polyline key={`trail-${d.droneId}`} positions={state.trails[d.droneId] || []}
                    pathOptions={{ color: ussColor(d.ussId), weight: 2, opacity: 0.35 }} interactive={false} />
        ))}

        {drones.map((d) => {
          const h = headingLine(d);
          return h ? (
            <Polyline key={`hdg-${d.droneId}`} positions={h}
                      pathOptions={{ color: ussColor(d.ussId), weight: 2 }} interactive={false} />
          ) : null;
        })}

        {drones.map((d) => {
          const conflict = conflictByDrone[d.droneId];
          const ringColor = conflict === "SEPARATION_LOSS" ? "var(--status-critical)"
            : conflict ? "var(--status-serious)" : null;
          return ringColor ? (
            <CircleMarker key={`ring-${d.droneId}`} center={[d.lat, d.lon]} radius={14}
                          pathOptions={{ color: ringColor, weight: 3, fill: false }} interactive={false} />
          ) : null;
        })}

        {drones.map((d) => (
          <CircleMarker key={d.droneId} center={[d.lat, d.lon]} radius={d.droneId === selected ? 8 : 6}
                        pathOptions={{ color: "var(--surface-1)", weight: 2, fillColor: ussColor(d.ussId), fillOpacity: 1 }}
                        eventHandlers={{ click: () => onSelect(d.droneId) }}>
            <Tooltip direction="top" offset={[0, -8]}>
              <strong>{d.droneId}</strong> · {d.ussId === "none" ? "unmanaged" : d.ussId}<br />
              {d.heightAglM?.toFixed(0)} m · {d.speedMs?.toFixed(1)} m/s · {d.phase}
              {conflictByDrone[d.droneId] && <><br />{conflictByDrone[d.droneId] === "SEPARATION_LOSS" ? "⛔ Separation loss" : "▲ Predicted conflict"}</>}
            </Tooltip>
          </CircleMarker>
        ))}
      </MapContainer>
      <Legend />
    </section>
  );
}

function Legend() {
  const uss = knownUss();
  return (
    <div className="legend" aria-label="Map legend">
      <div className="legend-group">
        {uss.map((u) => (
          <span key={u} className="legend-item"><span className="swatch dot" style={{ background: ussColor(u) }} />{u}</span>
        ))}
        <span className="legend-item"><span className="swatch dot" style={{ background: "var(--unmanaged)" }} />unmanaged</span>
      </div>
      <div className="legend-group">
        <span className="legend-item"><span className="swatch line" style={{ borderColor: "var(--intent-active)" }} />activated</span>
        <span className="legend-item"><span className="swatch line dashed" style={{ borderColor: "var(--intent-planned)" }} />accepted</span>
        <span className="legend-item"><span className="swatch line thick" style={{ borderColor: "var(--status-warning)" }} />nonconforming</span>
        <span className="legend-item"><span className="swatch line dotted" style={{ borderColor: "var(--status-critical)" }} />restricted</span>
      </div>
      <div className="legend-group">
        <span className="legend-item"><span className="swatch ring" style={{ borderColor: "var(--status-serious)" }} />predicted conflict</span>
        <span className="legend-item"><span className="swatch ring" style={{ borderColor: "var(--status-critical)" }} />separation loss</span>
      </div>
    </div>
  );
}
