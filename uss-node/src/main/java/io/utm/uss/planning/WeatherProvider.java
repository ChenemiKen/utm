package io.utm.uss.planning;

import io.utm.common.geo.Position;
import java.time.Instant;
import java.util.List;

public interface WeatherProvider {

    /**
     * Hourly forecast covering [from, to] at {@code location}.
     *
     * @throws WeatherUnavailableException if no forecast can be obtained
     */
    List<WeatherSnapshot> forecast(Position location, Instant from, Instant to);
}
