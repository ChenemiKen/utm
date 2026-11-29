package io.utm.uss.planning;

public enum PlanStatus {
    /** Registered with the discovery service; the airspace is reserved. */
    ACCEPTED,
    /** The requested volume conflicts, but a nearby alternative is free. Nothing is reserved yet. */
    ALTERNATIVE_OFFERED,
    REJECTED_CONFLICT,
    REJECTED_INVALID,
    REJECTED_AIRSPACE,
    REJECTED_WEATHER
}
