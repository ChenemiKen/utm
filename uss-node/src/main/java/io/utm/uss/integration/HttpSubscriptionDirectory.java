package io.utm.uss.integration;

import io.utm.common.model.OperationalIntent;
import io.utm.common.model.Subscription;
import io.utm.common.model.Volume4D;
import io.utm.uss.subscriptions.SubscriptionDirectory;
import java.util.List;
import java.util.UUID;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/** Subscriptions via the discovery service; notifications straight to the other USS's callback. */
public class HttpSubscriptionDirectory implements SubscriptionDirectory {

    /** Path every USS node serves for incoming intent notifications. */
    public static final String NOTIFY_PATH = "/uss/v1/notifications/intents";

    private final RestClient discovery;
    private final RestClient peers;

    public HttpSubscriptionDirectory(RestClient discovery, RestClient peers) {
        this.discovery = discovery;
        this.peers = peers;
    }

    @Override
    public Subscription subscribe(Subscription subscription) {
        return discovery.post().uri("/v1/subscriptions").contentType(MediaType.APPLICATION_JSON)
                .body(subscription).retrieve().body(Subscription.class);
    }

    @Override
    public void unsubscribe(UUID subscriptionId) {
        discovery.delete().uri("/v1/subscriptions/{id}", subscriptionId).retrieve().toBodilessEntity();
    }

    @Override
    public List<Subscription> affected(Volume4D volume, String excludeUss) {
        List<Subscription> subs = discovery.post().uri(b -> b.path("/v1/subscriptions/query")
                        .queryParam("excludeUss", excludeUss).build())
                .contentType(MediaType.APPLICATION_JSON).body(volume)
                .retrieve().body(new ParameterizedTypeReference<List<Subscription>>() {});
        return subs == null ? List.of() : subs;
    }

    @Override
    public void notify(String callbackUrl, OperationalIntent intent) {
        peers.post().uri(callbackUrl + NOTIFY_PATH).contentType(MediaType.APPLICATION_JSON)
                .body(intent).retrieve().toBodilessEntity();
    }
}
