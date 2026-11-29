package io.utm.uss.planning;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Pure go/no-go evaluation of a forecast against limits for a flight window. */
public final class WeatherAssessor {

    private static final Duration HOUR = Duration.ofHours(1);

    private WeatherAssessor() {}

    /**
     * @param covered false if no forecast hour overlaps the window (so nothing was actually assessed)
     * @param violations human-readable reasons the window is unsafe, empty if it is fine
     */
    public record Assessment(boolean covered, List<String> violations) {
        public boolean isGo() {
            return covered && violations.isEmpty();
        }
    }

    public static Assessment assess(List<WeatherSnapshot> forecast, WeatherLimits limits, Instant start, Instant end) {
        List<String> violations = new ArrayList<>();
        boolean covered = false;
        for (WeatherSnapshot h : forecast) {
            // The snapshot describes [hourStart, hourStart + 1h); only hours overlapping the flight matter.
            boolean overlaps = h.hourStart().isBefore(end) && h.hourStart().plus(HOUR).isAfter(start);
            if (!overlaps) {
                continue;
            }
            covered = true;
            if (h.windSpeedMs() > limits.maxWindMs()) {
                violations.add(fmt("wind %.1f m/s exceeds %.1f m/s at %s",
                        h.windSpeedMs(), limits.maxWindMs(), h.hourStart()));
            }
            if (h.gustMs() > limits.maxGustMs()) {
                violations.add(fmt("gusts %.1f m/s exceed %.1f m/s at %s",
                        h.gustMs(), limits.maxGustMs(), h.hourStart()));
            }
            if (h.precipitationMmPerH() > limits.maxPrecipMmPerH()) {
                violations.add(fmt("precipitation %.1f mm/h exceeds %.1f mm/h at %s",
                        h.precipitationMmPerH(), limits.maxPrecipMmPerH(), h.hourStart()));
            }
            if (h.visibilityM() < limits.minVisibilityM()) {
                violations.add(fmt("visibility %.0f m below %.0f m at %s",
                        h.visibilityM(), limits.minVisibilityM(), h.hourStart()));
            }
        }
        return new Assessment(covered, List.copyOf(violations));
    }

    private static String fmt(String pattern, Object... args) {
        return String.format(Locale.ROOT, pattern, args);
    }
}
