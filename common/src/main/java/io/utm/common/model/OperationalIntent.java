package io.utm.common.model;

import java.util.Objects;
import java.util.UUID;

/** A USS's declared plan to occupy a 4D volume, as registered with the discovery service. */
public record OperationalIntent(
        UUID id,
        String ussId,
        OperationalIntentState state,
        Volume4D volume,
        int version) {

    public OperationalIntent {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(ussId, "ussId");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(volume, "volume");
    }
}
