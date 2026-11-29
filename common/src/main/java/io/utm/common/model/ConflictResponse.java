package io.utm.common.model;

import java.util.List;

/** HTTP 409 body returned by the discovery service when a registration conflicts. */
public record ConflictResponse(String message, List<OperationalIntent> conflicts) {

    public ConflictResponse {
        conflicts = List.copyOf(conflicts);
    }
}
