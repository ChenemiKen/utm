package io.utm.common.model;

import io.utm.common.geo.Position;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A USS's standing interest in an area and time window (ASTM F3548-21 subscription, simplified:
 * 2D footprint + time, no altitude). Whoever changes an intent near it must notify {@code callbackUrl}.
 */
public record Subscription(
        UUID id,
        String ussId,
        List<Position> footprint,
        Instant timeStart,
        Instant timeEnd,
        String callbackUrl) {

    public Subscription {
        if (footprint == null || footprint.size() < 3) {
            throw new IllegalArgumentException("footprint needs at least 3 vertices");
        }
        if (ussId == null || ussId.isBlank()) {
            throw new IllegalArgumentException("ussId is required");
        }
        if (callbackUrl == null || !(callbackUrl.startsWith("http://") || callbackUrl.startsWith("https://"))) {
            throw new IllegalArgumentException("callbackUrl must be an http(s) URL");
        }
        if (timeStart == null || timeEnd == null || !timeEnd.isAfter(timeStart)) {
            throw new IllegalArgumentException("timeEnd must be after timeStart");
        }
        footprint = List.copyOf(footprint);
    }

    /** A subscription covering an intent's own footprint and window. */
    public static Subscription forVolume(String ussId, Volume4D v, String callbackUrl) {
        return new Subscription(null, ussId, v.footprint(), v.timeStart(), v.timeEnd(), callbackUrl);
    }
}
