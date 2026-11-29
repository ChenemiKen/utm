package io.utm.uss.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "utm.discovery")
public record DiscoveryProperties(@DefaultValue("http://localhost:8081") String baseUrl) {}
