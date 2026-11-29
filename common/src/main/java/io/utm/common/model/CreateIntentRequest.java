package io.utm.common.model;

/** Request to register a new operational intent. Separation minima are set by the discovery service's policy. */
public record CreateIntentRequest(String ussId, Volume4D volume) {

    public CreateIntentRequest {
        if (ussId == null || ussId.isBlank()) {
            throw new IllegalArgumentException("ussId must not be blank");
        }
        if (volume == null) {
            throw new IllegalArgumentException("volume must not be null");
        }
    }
}
