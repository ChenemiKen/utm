package io.utm.uss.planning;

import java.util.UUID;

/** No intent with this id exists, or it belongs to another USS. */
public class OperationNotFoundException extends RuntimeException {
    public OperationNotFoundException(UUID intentId) {
        super("No operation " + intentId + " is managed by this USS");
    }
}
