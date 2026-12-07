package io.utm.uss.planning;

import io.utm.common.model.OperationalIntent;
import io.utm.common.model.OperationalIntentState;
import java.util.UUID;

/**
 * Flight-time lifecycle of this USS's own operations: the drone gateway reads the accepted plan,
 * activates it at take-off and ends it after landing. A USS only acts on intents it owns, so one
 * node cannot activate or end another node's flight.
 */
public class OperationLifecycleService {

    private final String ussId;
    private final IntentRegistry registry;

    public OperationLifecycleService(String ussId, IntentRegistry registry) {
        this.ussId = ussId;
        this.registry = registry;
    }

    public OperationalIntent get(UUID intentId) {
        return registry.get(intentId)
                .filter(i -> i.ussId().equals(ussId))
                .orElseThrow(() -> new OperationNotFoundException(intentId));
    }

    /** ACCEPTED -> ACTIVATED, called when the drone takes off. */
    public OperationalIntent activate(UUID intentId) {
        return transition(intentId, OperationalIntentState.ACTIVATED);
    }

    /** ACTIVATED / NONCONFORMING / CONTINGENT -> ENDED, called once the drone has landed. */
    public OperationalIntent end(UUID intentId) {
        return transition(intentId, OperationalIntentState.ENDED);
    }

    private OperationalIntent transition(UUID intentId, OperationalIntentState next) {
        OperationalIntent current = get(intentId);
        if (current.state() == next) {
            return current; // idempotent: a retried request from the gateway is harmless
        }
        if (!current.state().canTransitionTo(next)) {
            throw new IllegalStateTransitionException(
                    "Operation " + intentId + " is " + current.state() + " and cannot become " + next);
        }
        return registry.updateState(intentId, next);
    }
}
