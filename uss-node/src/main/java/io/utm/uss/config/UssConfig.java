package io.utm.uss.config;

import io.utm.uss.integration.ConfiguredAirspaceProvider;
import io.utm.uss.integration.HttpIntentRegistry;
import io.utm.uss.integration.HttpSubscriptionDirectory;
import io.utm.uss.integration.MeteredSubscriptionDirectory;
import io.utm.uss.integration.KafkaTactical;
import io.utm.uss.integration.RedisLiveState;
import io.utm.uss.integration.OpenMeteoWeatherProvider;
import io.utm.uss.integration.StubWeatherProvider;
import io.utm.uss.planning.AirspaceProvider;
import io.utm.uss.planning.IntentRegistry;
import io.utm.uss.planning.OperationLifecycleService;
import io.utm.uss.planning.StrategicDeconflictionService;
import io.utm.uss.planning.WeatherProvider;
import io.utm.uss.subscriptions.NeighbourIntents;
import io.utm.uss.subscriptions.NotifyingIntentRegistry;
import io.utm.uss.tactical.TacticalService;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.slf4j.LoggerFactory;
import java.util.concurrent.Executors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

@Configuration
public class UssConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    IntentRegistry intentRegistry(RestClient.Builder builder, DiscoveryProperties discovery, UssProperties uss,
                                  SubscriptionProperties subs, @Value("${server.port:8082}") int port,
                                  MeterRegistry metrics) {
        RestClient discoveryClient = builder.clone().baseUrl(discovery.baseUrl()).build();
        IntentRegistry http = new HttpIntentRegistry(discoveryClient);
        if (!subs.enabled()) {
            return http;
        }
        String callback = subs.callbackUrl().isBlank() ? "http://localhost:" + port : subs.callbackUrl();
        var directory = new MeteredSubscriptionDirectory(
                new HttpSubscriptionDirectory(discoveryClient, builder.clone().build()), metrics);
        return new NotifyingIntentRegistry(http, directory, uss.id(), callback, subs.marginM(),
                Executors.newVirtualThreadPerTaskExecutor());
    }

    @Bean
    NeighbourIntents neighbourIntents() {
        return new NeighbourIntents();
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

    @Bean
    OperationLifecycleService operationLifecycleService(UssProperties uss, IntentRegistry registry) {
        return new OperationLifecycleService(uss.id(), registry);
    }

    @Bean
    KafkaTactical kafkaTactical(KafkaTemplate<String, String> kafka, JsonMapper json, TacticalProperties tactical,
                               MeterRegistry metrics) {
        return new KafkaTactical(kafka, json, tactical.alertsTopic(), tactical.commandsTopic(), metrics);
    }

    @Bean
    TacticalService tacticalService(UssProperties uss, IntentRegistry registry, StringRedisTemplate redis,
                                    KafkaTactical kafkaTactical, TacticalProperties tactical, Clock clock,
                                    NeighbourIntents neighbours) {
        TacticalService service = new TacticalService(uss.id(), registry, new RedisLiveState(redis), kafkaTactical,
                tactical.toSettings(), clock, neighbours::isNonconforming);
        kafkaTactical.bind(service, uss.id());
        return service;
    }

    /**
     * Warms the paths the tactical layer uses on its first report: Kafka metadata for the output topics and
     * the Redis connection. Without it the first alert/command after a restart pays ~0.5-1 s of connection
     * setup, which shows up as outliers in the latency percentiles the evaluation reports.
     */
    @Bean
    ApplicationRunner warmUp(KafkaTemplate<String, String> kafka, StringRedisTemplate redis, TacticalProperties tactical) {
        return args -> {
            var log = LoggerFactory.getLogger("io.utm.uss.WarmUp");
            try {
                kafka.partitionsFor(tactical.alertsTopic());
                kafka.partitionsFor(tactical.commandsTopic());
                redis.hasKey("utm:live:geo");
                log.info("warm-up done: Kafka metadata for {} and {}, Redis connection", tactical.alertsTopic(),
                        tactical.commandsTopic());
            } catch (RuntimeException e) {
                log.warn("warm-up incomplete (will connect lazily): {}", e.getMessage());
            }
        };
    }
}
