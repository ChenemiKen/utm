package io.utm.uss.config;

import io.utm.uss.integration.ConfiguredAirspaceProvider;
import io.utm.uss.integration.HttpIntentRegistry;
import io.utm.uss.integration.OpenMeteoWeatherProvider;
import io.utm.uss.integration.StubWeatherProvider;
import io.utm.uss.planning.AirspaceProvider;
import io.utm.uss.planning.IntentRegistry;
import io.utm.uss.planning.StrategicDeconflictionService;
import io.utm.uss.planning.WeatherProvider;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration
public class UssConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    IntentRegistry intentRegistry(RestClient.Builder builder, DiscoveryProperties discovery) {
        return new HttpIntentRegistry(builder.baseUrl(discovery.baseUrl()).build());
    }

    @Bean
    WeatherProvider weatherProvider(RestClient.Builder builder, WeatherProperties weather, Clock clock) {
        if ("stub".equalsIgnoreCase(weather.mode())) {
            return new StubWeatherProvider(weather.stubWindMs());
        }
        return new OpenMeteoWeatherProvider(builder.baseUrl(weather.baseUrl()).build(), clock, weather.cacheTtl());
    }

    @Bean
    AirspaceProvider airspaceProvider(AirspaceProperties airspace) {
        return new ConfiguredAirspaceProvider(airspace);
    }

    @Bean
    StrategicDeconflictionService strategicDeconflictionService(
            UssProperties uss, IntentRegistry registry, WeatherProvider weatherProvider,
            AirspaceProvider airspaceProvider, WeatherProperties weather, PlanningProperties planning, Clock clock) {
        return new StrategicDeconflictionService(uss.id(), registry, weatherProvider, airspaceProvider,
                weather.toLimits(), planning.toRules(weather.failOpen()), clock);
    }
}
