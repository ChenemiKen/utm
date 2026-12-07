package io.utm.discovery.repo;

import io.utm.common.geo.WktCodec;
import io.utm.common.model.SeparationMinima;
import io.utm.common.model.Subscription;
import io.utm.common.model.Volume4D;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** PostGIS-backed store of subscriptions (table created by infra/postgres/init/01-schema.sql). */
@Repository
public class SubscriptionRepository {

    private static final String COLUMNS =
            "id, uss_id, ST_AsText(footprint) AS wkt, time_start, time_end, callback_url";

    private static final RowMapper<Subscription> MAPPER = (rs, rowNum) -> new Subscription(
            rs.getObject("id", UUID.class),
            rs.getString("uss_id"),
            WktCodec.fromWkt(rs.getString("wkt")),
            rs.getObject("time_start", OffsetDateTime.class).toInstant(),
            rs.getObject("time_end", OffsetDateTime.class).toInstant(),
            rs.getString("callback_url"));

    private final JdbcClient jdbc;

    public SubscriptionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Subscription create(Subscription s) {
        UUID id = jdbc.sql("INSERT INTO subscriptions (uss_id, footprint, time_start, time_end, callback_url) "
                        + "VALUES (:uss, ST_GeomFromText(:wkt, 4326), :start, :end, :cb) RETURNING id")
                .param("uss", s.ussId())
                .param("wkt", WktCodec.toWkt(s.footprint()))
                .param("start", utc(s.timeStart()))
                .param("end", utc(s.timeEnd()))
                .param("cb", s.callbackUrl())
                .query(UUID.class)
                .single();
        return findById(id).orElseThrow();
    }

    public Optional<Subscription> findById(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM subscriptions WHERE id = :id")
                .param("id", id)
                .query(MAPPER)
                .optional();
    }

    public boolean delete(UUID id) {
        return jdbc.sql("DELETE FROM subscriptions WHERE id = :id").param("id", id).update() > 0;
    }

    /**
     * Subscriptions an intent change in {@code volume} must be notified to: footprint within the horizontal
     * minimum and time window within the temporal buffer, the same nearness test strategic deconfliction uses
     * (altitude is ignored: subscriptions are 2D). The changing USS's own subscriptions are excluded.
     */
    public List<Subscription> findAffected(Volume4D volume, SeparationMinima m, String excludeUss) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM subscriptions s "
                        + "WHERE ST_DWithin(s.footprint::geography, ST_GeomFromText(:wkt, 4326)::geography, :bh) "
                        + "AND s.time_start <= :end + make_interval(secs => :bt) "
                        + "AND s.time_end >= :start - make_interval(secs => :bt) "
                        + "AND (CAST(:exclude AS TEXT) IS NULL OR s.uss_id <> :exclude)")
                .param("wkt", WktCodec.toWkt(volume.footprint()))
                .param("bh", m.horizontalM())
                .param("bt", m.temporalS())
                .param("start", utc(volume.timeStart()))
                .param("end", utc(volume.timeEnd()))
                .param("exclude", excludeUss)
                .query(MAPPER)
                .list();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
