package io.utm.uss.subscriptions;

import io.utm.common.model.OperationalIntent;
import io.utm.common.model.Subscription;
import io.utm.common.model.Volume4D;
import java.util.List;
import java.util.UUID;

/** The two outbound sides of subscriptions: the discovery service's registry, and other USSs' callbacks. */
public interface SubscriptionDirectory {

    Subscription subscribe(Subscription subscription);

    void unsubscribe(UUID subscriptionId);

    /** Other USSs' subscriptions near a volume (the caller's own are excluded). */
    List<Subscription> affected(Volume4D volume, String excludeUss);

    /** USS-to-USS push: tell a subscriber an intent changed. */
    void notify(String callbackUrl, OperationalIntent intent);
}
