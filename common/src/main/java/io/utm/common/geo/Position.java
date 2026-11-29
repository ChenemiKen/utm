package io.utm.common.geo;

/** A WGS84 geographic position in decimal degrees. */
public record Position(double lat, double lon) {

    public Position {
        if (!(lat >= -90.0 && lat <= 90.0)) {
            throw new IllegalArgumentException("latitude out of range: " + lat);
        }
        if (!(lon >= -180.0 && lon <= 180.0)) {
            throw new IllegalArgumentException("longitude out of range: " + lon);
        }
    }
}
