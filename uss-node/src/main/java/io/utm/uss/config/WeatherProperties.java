package io.utm.uss.config;

import io.utm.uss.planning.WeatherLimits;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "utm.weather")
public record WeatherProperties(
        @DefaultValue("live") String mode,
        @DefaultValue("https://api.open-meteo.com") String baseUrl,
        @DefaultValue("false") boolean failOpen,
        @DefaultValue("10") double maxWindMs,
        @DefaultValue("12") double maxGustMs,
        @DefaultValue("0.5") double maxPrecipMmH,
        @DefaultValue("1000") double minVisibilityM,
        @DefaultValue("10m") Duration cacheTtl,
        @DefaultValue("3") double stubWindMs) {

    public WeatherLimits toLimits() {
        return new WeatherLimits(maxWindMs, maxGustMs, maxPrecipMmH, minVisibilityM);
    }
}
