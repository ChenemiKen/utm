package io.utm.common.model;

public record UpdateStateRequest(OperationalIntentState state) {

    public UpdateStateRequest {
        if (state == null) {
            throw new IllegalArgumentException("state must not be null");
        }
    }
}
