package io.utm.common.model;

import java.util.List;

/** Outcome of an atomic "register if clear" operation. */
public sealed interface CreateIntentResult {

    record Created(OperationalIntent intent) implements CreateIntentResult {}

    record Conflict(List<OperationalIntent> conflicts) implements CreateIntentResult {
        public Conflict {
            conflicts = List.copyOf(conflicts);
        }
    }
}
