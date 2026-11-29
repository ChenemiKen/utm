package io.utm.discovery.events;

import io.utm.common.model.IntentEvent;
import io.utm.discovery.config.TopicProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes intent events keyed by intent id, so all events for one intent land on the same
 * partition and are consumed in order.
 *
 * <p>Delivery is at-least-once and best-effort relative to the database commit: a crash between
 * commit and send loses the event. A transactional outbox would close that gap; it is left as a
 * documented extension.
 */
@Component
public class KafkaIntentEventPublisher implements IntentEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(KafkaIntentEventPublisher.class);

    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper json;
    private final String topic;

    public KafkaIntentEventPublisher(KafkaTemplate<String, String> kafka, JsonMapper json, TopicProperties topics) {
        this.kafka = kafka;
        this.json = json;
        this.topic = topics.intents();
    }

    @Override
    public void publish(IntentEvent event) {
        try {
            String key = event.intent().id().toString();
            kafka.send(topic, key, json.writeValueAsString(event)).whenComplete((result, error) -> {
                if (error != null) {
                    log.error("Failed to publish {} for intent {}", event.type(), key, error);
                }
            });
        } catch (RuntimeException e) {
            log.error("Failed to serialise/publish {} event", event.type(), e);
        }
    }
}
