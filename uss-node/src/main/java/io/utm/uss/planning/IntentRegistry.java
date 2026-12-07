package io.utm.uss.planning;

import io.utm.common.model.CreateIntentResult;
import io.utm.common.model.OperationalIntent;
import io.utm.common.model.OperationalIntentState;
import io.utm.common.model.Volume4D;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The USS's view of the shared discovery service. */
public interface IntentRegistry {

    /** Atomically reserves the volume if nothing conflicts. */
    CreateIntentResult register(String ussId, Volume4D volume);

    /** Read-only probe: which active intents would conflict with this volume? */
    List<OperationalIntent> findConflicts(Volume4D volume);

    void cancel(UUID intentId);

    /** The intent as the discovery service currently holds it, or empty if unknown. */
    Optional<OperationalIntent> get(UUID intentId);

    /**
     * Moves an intent through its lifecycle.
     *
     * @throws IllegalStateTransitionException if the discovery service refuses the transition
     */
    OperationalIntent updateState(UUID intentId, OperationalIntentState state);
}
