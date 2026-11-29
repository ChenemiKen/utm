package io.utm.uss.planning;

import io.utm.common.model.CreateIntentResult;
import io.utm.common.model.OperationalIntent;
import io.utm.common.model.Volume4D;
import java.util.List;
import java.util.UUID;

/** The USS's view of the shared discovery service. */
public interface IntentRegistry {

    /** Atomically reserves the volume if nothing conflicts. */
    CreateIntentResult register(String ussId, Volume4D volume);

    /** Read-only probe: which active intents would conflict with this volume? */
    List<OperationalIntent> findConflicts(Volume4D volume);

    void cancel(UUID intentId);
}
