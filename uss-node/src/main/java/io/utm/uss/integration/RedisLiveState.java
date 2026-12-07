package io.utm.uss.integration;

import io.utm.common.model.TelemetryReport;
import io.utm.uss.tactical.TacticalService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoLocation;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Reads the live-state store the drone gateway's ingester maintains:
 * {@code utm:live:geo} (GEO set of drone ids) and {@code utm:live:drone:{id}} (latest report hash).
 */
public class RedisLiveState implements TacticalService.LiveState {

    static final String GEO_KEY = "utm:live:geo";
    static final String DRONE_KEY = "utm:live:drone:";

    private final StringRedisTemplate redis;

    public RedisLiveState(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public List<TelemetryReport> near(double lat, double lon, double radiusM) {
        GeoResults<GeoLocation<String>> hits = redis.opsForGeo()
                .radius(GEO_KEY, new Circle(new Point(lon, lat), new Distance(radiusM, RedisGeoCommands.DistanceUnit.METERS)));
        List<TelemetryReport> out = new ArrayList<>();
        if (hits == null) {
            return out;
        }
        for (var hit : hits) {
            Map<Object, Object> h = redis.opsForHash().entries(DRONE_KEY + hit.getContent().getName());
            if (!h.isEmpty()) { // hash expired but GEO member not yet pruned: drone is gone
                try {
                    out.add(fromHash(h));
                } catch (RuntimeException ignored) {
                    // malformed or partially written entry: skip it this round
                }
            }
        }
        return out;
    }

    static TelemetryReport fromHash(Map<Object, Object> h) {
        return new TelemetryReport(
                str(h, "droneId"), str(h, "ussId"), str(h, "intentId"),
                Long.parseLong(str(h, "seq")), Instant.parse(str(h, "timestamp")),
                num(h, "lat"), num(h, "lon"), num(h, "heightAglM"), num(h, "speedMs"),
                str(h, "trackDeg") == null ? null : num(h, "trackDeg"),
                num(h, "verticalSpeedMs"), str(h, "operationalStatus"), str(h, "phase"),
                str(h, "publishedAt") == null ? null : Instant.parse(str(h, "publishedAt")));
    }

    private static String str(Map<Object, Object> h, String k) {
        Object v = h.get(k);
        return v == null || v.toString().isEmpty() || "None".equals(v.toString()) ? null : v.toString();
    }

    private static double num(Map<Object, Object> h, String k) {
        return Double.parseDouble(str(h, k));
    }
}
