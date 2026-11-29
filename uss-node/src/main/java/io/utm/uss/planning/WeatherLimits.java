package io.utm.uss.planning;

/** Go/no-go thresholds for small UAS. Illustrative defaults for the simulation, not regulatory values. */
public record WeatherLimits(double maxWindMs, double maxGustMs, double maxPrecipMmPerH, double minVisibilityM) {

    public static final WeatherLimits DEFAULT = new WeatherLimits(10.0, 12.0, 0.5, 1000.0);
}
