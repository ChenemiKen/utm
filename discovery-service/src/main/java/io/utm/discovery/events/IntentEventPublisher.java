package io.utm.discovery.events;

import io.utm.common.model.IntentEvent;

public interface IntentEventPublisher {
    void publish(IntentEvent event);
}
