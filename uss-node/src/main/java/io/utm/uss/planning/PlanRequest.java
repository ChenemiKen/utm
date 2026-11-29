package io.utm.uss.planning;

import io.utm.common.model.Volume4D;

/** An operator's request to fly {@code droneId} through {@code volume}. */
public record PlanRequest(String droneId, Volume4D volume) {

    public PlanRequest {
        if (droneId == null || droneId.isBlank()) {
            throw new IllegalArgumentException("droneId must not be blank");
        }
        if (volume == null) {
            throw new IllegalArgumentException("volume must not be null");
        }
    }
}
