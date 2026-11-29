package io.utm.discovery.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "utm.topics")
public record TopicProperties(@DefaultValue("utm.intents") String intents) {}
