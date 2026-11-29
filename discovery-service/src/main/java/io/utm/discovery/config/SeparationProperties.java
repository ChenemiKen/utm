package io.utm.discovery.config;

import io.utm.common.model.SeparationMinima;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "utm.separation")
public record SeparationProperties(
        @DefaultValue("50") double horizontalM,
        @DefaultValue("15") double verticalM,
        @DefaultValue("30") double temporalS) {

    public SeparationMinima toMinima() {
        return new SeparationMinima(horizontalM, verticalM, temporalS);
    }
}
