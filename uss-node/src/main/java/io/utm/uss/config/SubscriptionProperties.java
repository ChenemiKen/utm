package io.utm.uss.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * utm.subscriptions.*
 *
 * @param enabled     subscribe around own intents and notify subscribers of changes
 * @param marginM     how far beyond its own footprint a USS wants to hear about other operations
 * @param callbackUrl base URL other USSs use to reach this node; blank = http://localhost:{server.port}
 */
@ConfigurationProperties(prefix = "utm.subscriptions")
public record SubscriptionProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("500") double marginM,
        @DefaultValue("") String callbackUrl) {}
