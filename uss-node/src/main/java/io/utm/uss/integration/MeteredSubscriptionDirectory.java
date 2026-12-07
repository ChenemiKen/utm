package io.utm.uss.integration;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.utm.common.model.OperationalIntent;
import io.utm.common.model.Subscription;
import io.utm.common.model.Volume4D;
import io.utm.uss.subscriptions.SubscriptionDirectory;
import java.util.List;
import java.util.UUID;

/**
 * Counts the coordination traffic subscriptions cost: calls to the discovery service
 * ({@code utm.subscriptions.calls{op}}) and USS-to-USS notifications ({@code utm.notifications.sent{outcome}}).
 * The evaluation compares these against a single centralised USS, which needs none of them.
 */
public class MeteredSubscriptionDirectory implements SubscriptionDirectory {

    private final SubscriptionDirectory delegate;
    private final Counter subscribe, unsubscribe, affected, sentOk, sentFailed;

    public MeteredSubscriptionDirectory(SubscriptionDirectory delegate, MeterRegistry metrics) {
        this.delegate = delegate;
        this.subscribe = calls(metrics, "subscribe");
        this.unsubscribe = calls(metrics, "unsubscribe");
        this.affected = calls(metrics, "affected");
        this.sentOk = sent(metrics, "ok");
        this.sentFailed = sent(metrics, "failed");
    }

    private static Counter calls(MeterRegistry metrics, String op) {
        return Counter.builder("utm.subscriptions.calls").description("Subscription calls to the discovery service")
                .tag("op", op).register(metrics);
    }

    private static Counter sent(MeterRegistry metrics, String outcome) {
        return Counter.builder("utm.notifications.sent").description("USS-to-USS intent notifications pushed")
                .tag("outcome", outcome).register(metrics);
    }

    @Override
    public Subscription subscribe(Subscription subscription) {
        subscribe.increment();
        return delegate.subscribe(subscription);
    }

    @Override
    public void unsubscribe(UUID subscriptionId) {
        unsubscribe.increment();
        delegate.unsubscribe(subscriptionId);
    }

    @Override
    public List<Subscription> affected(Volume4D volume, String excludeUss) {
        affected.increment();
        return delegate.affected(volume, excludeUss);
    }

    @Override
    public void notify(String callbackUrl, OperationalIntent intent) {
        try {
            delegate.notify(callbackUrl, intent);
            sentOk.increment();
        } catch (RuntimeException e) {
            sentFailed.increment();
            throw e;
        }
    }
}
