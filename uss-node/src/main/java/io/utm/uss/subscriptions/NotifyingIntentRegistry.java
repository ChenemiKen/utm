package io.utm.uss.subscriptions;

import io.utm.common.geo.GeoMath;
import io.utm.common.geo.Position;
import io.utm.common.model.CreateIntentResult;
import io.utm.common.model.OperationalIntent;
import io.utm.common.model.OperationalIntentState;
import io.utm.common.model.Subscription;
import io.utm.common.model.Volume4D;
import io.utm.uss.planning.IntentRegistry;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Adds F3548-style subscriptions to the discovery-service registry, in one place for every caller
 * (planner, lifecycle API, tactical layer):
 *
 * <ul>
 *   <li>when this USS's intent is accepted, it subscribes to the surrounding area (footprint bounding box
 *       grown by {@code marginM}) so it hears about changes to nearby operations;</li>
 *   <li>after every successful create or state change it asks the discovery service which other USSs
 *       subscribe near the intent and pushes the new intent to each of them, USS to USS;</li>
 *   <li>when the intent ends or is cancelled, it drops the subscription.</li>
 * </ul>
 *
 * Subscription and notification failures are logged and never fail the intent operation itself:
 * notifications are an awareness aid, the discovery service stays the source of truth.
 */
public class NotifyingIntentRegistry implements IntentRegistry {

    private static final Logger log = LoggerFactory.getLogger(NotifyingIntentRegistry.class);

    private final IntentRegistry delegate;
    private final SubscriptionDirectory directory;
    private final String ussId;
    private final String callbackUrl;
    private final double marginM;
    private final Executor notifier;
    private final Map<UUID, UUID> subscriptionByIntent = new ConcurrentHashMap<>();

    public NotifyingIntentRegistry(IntentRegistry delegate, SubscriptionDirectory directory, String ussId,
                                   String callbackUrl, double marginM, Executor notifier) {
        this.delegate = delegate;
        this.directory = directory;
        this.ussId = ussId;
        this.callbackUrl = callbackUrl;
        this.marginM = marginM;
        this.notifier = notifier;
    }

    @Override
    public CreateIntentResult register(String ussId, Volume4D volume) {
        CreateIntentResult result = delegate.register(ussId, volume);
        if (result instanceof CreateIntentResult.Created created) {
            subscribeAround(created.intent());
            announce(created.intent());
        }
        return result;
    }

    @Override
    public OperationalIntent updateState(UUID intentId, OperationalIntentState state) {
        OperationalIntent updated = delegate.updateState(intentId, state);
        announce(updated);
        if (!updated.state().isActive()) {
            unsubscribe(intentId);
        }
        return updated;
    }

    @Override
    public void cancel(UUID intentId) {
        delegate.cancel(intentId);
        try {
            delegate.get(intentId).ifPresent(this::announce);
        } catch (RuntimeException e) {
            log.warn("could not announce cancellation of {}: {}", intentId, e.getMessage());
        }
        unsubscribe(intentId);
    }

    @Override
    public List<OperationalIntent> findConflicts(Volume4D volume) {
        return delegate.findConflicts(volume);
    }

    @Override
    public Optional<OperationalIntent> get(UUID intentId) {
        return delegate.get(intentId);
    }

    // ---- subscriptions ---------------------------------------------------------------------------

    private void subscribeAround(OperationalIntent intent) {
        try {
            Volume4D v = intent.volume();
            Subscription sub = directory.subscribe(new Subscription(null, ussId, grownBox(v.footprint(), marginM),
                    v.timeStart(), v.timeEnd(), callbackUrl));
            subscriptionByIntent.put(intent.id(), sub.id());
        } catch (RuntimeException e) {
            log.warn("could not subscribe around intent {}: {}", intent.id(), e.getMessage());
        }
    }

    private void unsubscribe(UUID intentId) {
        UUID sub = subscriptionByIntent.remove(intentId);
        if (sub != null) {
            try {
                directory.unsubscribe(sub);
            } catch (RuntimeException e) {
                log.warn("could not delete subscription {}: {}", sub, e.getMessage());
            }
        }
    }

    /** Pushes the intent to every other USS subscribed near it. Runs off the caller's thread. */
    private void announce(OperationalIntent intent) {
        notifier.execute(() -> {
            try {
                List<Subscription> subs = directory.affected(intent.volume(), ussId);
                subs.stream().map(Subscription::callbackUrl).distinct().forEach(url -> {
                    try {
                        directory.notify(url, intent);
                    } catch (RuntimeException e) {
                        log.warn("notification of {} to {} failed: {}", intent.id(), url, e.getMessage());
                    }
                });
                if (!subs.isEmpty()) {
                    log.info("notified {} subscriber(s) of intent {} -> {}", subs.size(), intent.id(), intent.state());
                }
            } catch (RuntimeException e) {
                log.warn("could not look up subscribers for {}: {}", intent.id(), e.getMessage());
            }
        });
    }

    /** Axis-aligned bounding box of the footprint, grown by margin metres on every side. */
    static List<Position> grownBox(List<Position> footprint, double marginM) {
        Position origin = footprint.get(0);
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        for (Position p : footprint) {
            double[] xy = GeoMath.toLocalMetres(origin, p);
            minX = Math.min(minX, xy[0]);
            minY = Math.min(minY, xy[1]);
            maxX = Math.max(maxX, xy[0]);
            maxY = Math.max(maxY, xy[1]);
        }
        minX -= marginM;
        minY -= marginM;
        maxX += marginM;
        maxY += marginM;
        return List.of(GeoMath.fromLocalMetres(origin, minX, minY), GeoMath.fromLocalMetres(origin, maxX, minY),
                GeoMath.fromLocalMetres(origin, maxX, maxY), GeoMath.fromLocalMetres(origin, minX, maxY));
    }
}
