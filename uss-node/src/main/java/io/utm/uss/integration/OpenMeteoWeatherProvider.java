package io.utm.uss.integration;

import io.utm.common.geo.Position;
import io.utm.uss.planning.WeatherProvider;
import io.utm.uss.planning.WeatherSnapshot;
import io.utm.uss.planning.WeatherUnavailableException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Hourly forecast from the Open-Meteo API (free for non-commercial use, no key). Results are cached
 * per ~11 km grid cell and date range so a burst of plan requests produces one upstream call.
 */
public class OpenMeteoWeatherProvider implements WeatherProvider {

    /** Open-Meteo serves up to 16 forecast days. */
    private static final int HORIZON_DAYS = 15;

    // Field names mirror the API's JSON keys exactly.
    record Response(Hourly hourly) {}

    record Hourly(
            List<String> time,
            List<Double> wind_speed_10m,
            List<Double> wind_gusts_10m,
            List<Double> precipitation,
            List<Double> visibility) {}

    private record CacheEntry(Instant fetchedAt, List<WeatherSnapshot> snapshots) {}

    private final RestClient rest;
    private final Clock clock;
    private final Duration ttl;
    private final ConcurrentHashMap<String, CacheEntry> cache = new ConcurrentHashMap<>();

    public OpenMeteoWeatherProvider(RestClient rest, Clock clock, Duration ttl) {
        this.rest = rest;
        this.clock = clock;
        this.ttl = ttl;
    }

    @Override
    public List<WeatherSnapshot> forecast(Position location, Instant from, Instant to) {
        LocalDate first = from.atOffset(ZoneOffset.UTC).toLocalDate();
        LocalDate last = to.atOffset(ZoneOffset.UTC).toLocalDate();
        if (last.isAfter(LocalDate.now(clock).plusDays(HORIZON_DAYS))) {
            throw new WeatherUnavailableException("beyond the " + HORIZON_DAYS + "-day forecast horizon");
        }

        // Round to 0.1 degrees so nearby plans share a cache entry.
        String key = String.format(Locale.ROOT, "%.1f,%.1f,%s,%s", location.lat(), location.lon(), first, last);
        CacheEntry hit = cache.get(key);
        if (hit != null && Duration.between(hit.fetchedAt(), clock.instant()).compareTo(ttl) < 0) {
            return hit.snapshots();
        }

        List<WeatherSnapshot> fetched = fetch(location, first, last);
        cache.put(key, new CacheEntry(clock.instant(), fetched));
        return fetched;
    }

    private List<WeatherSnapshot> fetch(Position location, LocalDate first, LocalDate last) {
        Response body;
        try {
            body = rest.get()
                    .uri(uri -> uri.path("/v1/forecast")
                            .queryParam("latitude", location.lat())
                            .queryParam("longitude", location.lon())
                            .queryParam("hourly", "wind_speed_10m,wind_gusts_10m,precipitation,visibility")
                            .queryParam("wind_speed_unit", "ms")
                            .queryParam("timezone", "UTC")
                            .queryParam("start_date", first)
                            .queryParam("end_date", last)
                            .build())
                    .retrieve()
                    .body(Response.class);
        } catch (RestClientException e) {
            throw new WeatherUnavailableException("Open-Meteo request failed: " + e.getMessage(), e);
        }
        if (body == null || body.hourly() == null || body.hourly().time() == null) {
            throw new WeatherUnavailableException("Open-Meteo returned no hourly data");
        }
        return toSnapshots(body.hourly());
    }

    private static List<WeatherSnapshot> toSnapshots(Hourly h) {
        List<WeatherSnapshot> out = new ArrayList<>();
        for (int i = 0; i < h.time().size(); i++) {
            Double wind = at(h.wind_speed_10m(), i);
            Double gust = at(h.wind_gusts_10m(), i);
            Double rain = at(h.precipitation(), i);
            Double vis = at(h.visibility(), i);
            if (wind == null || gust == null || rain == null || vis == null) {
                continue; // an hour with missing values is left out, so it counts as not covered
            }
            Instant hour = LocalDateTime.parse(h.time().get(i)).toInstant(ZoneOffset.UTC);
            out.add(new WeatherSnapshot(hour, wind, gust, rain, vis));
        }
        return List.copyOf(out);
    }

    private static Double at(List<Double> values, int i) {
        return values != null && i < values.size() ? values.get(i) : null;
    }
}
