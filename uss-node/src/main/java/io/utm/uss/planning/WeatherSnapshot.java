package io.utm.uss.planning;

import java.time.Instant;

/** Forecast conditions for the hour beginning at {@code hourStart} (UTC). */
public record WeatherSnapshot(
        Instant hourStart,
        double windSpeedMs,
        double gustMs,
        double precipitationMmPerH,
        double visibilityM) {}
