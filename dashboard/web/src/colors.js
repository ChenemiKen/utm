// Colour roles. Values are CSS custom properties defined in styles.css (light + dark steps),
// so components refer to roles, never raw hex.

// USS identity: fixed categorical slots in order of first appearance, never cycled.
// Slots 1-3 are validated for all-pairs use (scatter-like map markers); beyond 3 USSs we fall back
// to neutral with the USS id in the label rather than generating a weaker hue.
const USS_SLOTS = ["var(--series-1)", "var(--series-2)", "var(--series-3)"];
const ussOrder = [];

export function ussColor(ussId) {
  if (!ussId || ussId === "none") return "var(--unmanaged)";
  let i = ussOrder.indexOf(ussId);
  if (i < 0) {
    ussOrder.push(ussId);
    i = ussOrder.length - 1;
  }
  return USS_SLOTS[i] ?? "var(--text-secondary)";
}

export function knownUss() {
  return [...ussOrder];
}

// Intent states: ACTIVATED/ACCEPTED are neutral-ish identity; NONCONFORMING/CONTINGENT are status.
export const INTENT_STYLE = {
  ACCEPTED: { color: "var(--intent-planned)", dashArray: "6 6", label: "Accepted (not yet flying)" },
  ACTIVATED: { color: "var(--intent-active)", dashArray: null, label: "Activated (in flight)" },
  NONCONFORMING: { color: "var(--status-warning)", dashArray: null, label: "Nonconforming" },
  CONTINGENT: { color: "var(--status-serious)", dashArray: null, label: "Contingent" },
};

// Alert severity -> status role + icon + label (status colour never stands alone).
export const ALERT_STYLE = {
  SEPARATION_LOSS: { status: "critical", icon: "⛔", label: "Separation loss" },
  PREDICTED_CONFLICT: { status: "serious", icon: "▲", label: "Predicted conflict" },
  NONCONFORMING: { status: "warning", icon: "!", label: "Nonconforming" },
  CONFLICT_CLEARED: { status: "good", icon: "✓", label: "Conflict cleared" },
  CONFORMANCE_RESTORED: { status: "good", icon: "✓", label: "Conformance restored" },
};

export const COMMAND_LABEL = {
  CHANGE_ALTITUDE: "Change altitude",
  HOLD: "Hold",
  RESUME: "Resume",
};
