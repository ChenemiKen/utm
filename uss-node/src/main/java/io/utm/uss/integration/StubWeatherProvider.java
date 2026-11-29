package io.utm.uss.integration;

import io.utm.common.geo.Position;
import io.utm.uss.planning.WeatherProvider;
import io.utm.uss.planning.WeatherSnapshot;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic weather for repeatable experiments: constant wind everywhere, otherwise benign.
 * Changing {@code utm.weather.stub-wind-ms} lets a scenario simulate a weather event.
 */
public class StubWeatherProvider implements WeatherProvider {

    private final double windMs;

    public StubWeatherProvider(double windMs) {
        this.windMs = windMs;
    }

    @Override
    public List<WeatherSnapshot> forecast(Position location, Instant from, Instant to) {
        List<WeatherSnapshot> out = new ArrayList<>();
        for (Instant h = from.truncatedTo(ChronoUnit.HOURS); h.isBefore(to); h = h.plus(1, ChronoUnit.HOURS)) {
            out.add(new WeatherSnapshot(h, windMs, windMs * 1.3, 0.0, 10_000.0));
        }
        return out;
    }
}
