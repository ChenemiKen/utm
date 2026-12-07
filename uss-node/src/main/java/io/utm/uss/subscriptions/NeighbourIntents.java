package io.utm.uss.subscriptions;

import io.utm.common.model.OperationalIntent;
import io.utm.common.model.OperationalIntentState;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Other USSs' intents near this USS's operations, as pushed to us through subscriptions. The tactical
 * layer uses it to learn that another USS has flagged its own drone NONCONFORMING, which telemetry alone
 * does not reveal.
 */
public class NeighbourIntents {

    private final Map<String, OperationalIntent> intents = new ConcurrentHashMap<>();

    /** Applies a notification, ignoring stale ones (a lower version than already known). */
    public void accept(OperationalIntent intent) {
        String id = intent.id().toString();
        if (!intent.state().isActive()) {
            intents.remove(id);
            return;
        }
        intents.merge(id, intent, (old, neu) -> neu.version() >= old.version() ? neu : old);
    }

    public boolean isNonconforming(String intentId) {
        if (intentId == null) {
            return false;
        }
        OperationalIntent i = intents.get(intentId);
        return i != null && i.state() == OperationalIntentState.NONCONFORMING;
    }

    public List<OperationalIntent> all() {
        return intents.values().stream().sorted(Comparator.comparing(i -> i.volume().timeStart())).toList();
    }
}
