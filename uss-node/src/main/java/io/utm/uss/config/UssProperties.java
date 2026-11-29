package io.utm.uss.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "utm.uss")
public record UssProperties(@DefaultValue("uss-a") String id) {}
