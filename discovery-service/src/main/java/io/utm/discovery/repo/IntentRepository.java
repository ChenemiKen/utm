package io.utm.discovery.repo;

import io.utm.common.geo.WktCodec;
import io.utm.common.model.CreateIntentResult;
import io.utm.common.model.OperationalIntent;
import io.utm.common.model.OperationalIntentState;
import io.utm.common.model.SeparationMinima;
import io.utm.common.model.Volume4D;
import io.utm.discovery.service.IllegalStateTransitionException;
import io.utm.discovery.service.IntentNotFoundException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * PostGIS-backed store of operational intents.
 *
 * <p>The key property is {@link #createIfClear}: the conflict check and the insert happen in one
 * transaction under an advisory lock, so two USS nodes can never both register overlapping
 * intents. The lock is global, which serialises writes; this is a deliberate simplification
 * (writes are rare relative to telemetry) and a known scaling limit to discuss in the report.
 */
@Repository
public class IntentRepository {

    /** Arbitrary constant identifying the "intent registration" advisory lock. */
    static final long WRITE_LOCK_KEY = 0x55544D01L;

    private static final String COLUMNS =
            "id, uss_id, state, ST_AsText(footprint) AS wkt, alt_min_m, alt_max_m, "
                    + "time_start, time_end, version";

    private static final RowMapper<OperationalIntent> MAPPER = (rs, rowNum) -> new OperationalIntent(
            rs.getObject("id", UUID.class),
            rs.getString("uss_id"),
            OperationalIntentState.valueOf(rs.getString("state")),
            new Volume4D(
                    WktCodec.fromWkt(rs.getString("wkt")),
                    rs.getDouble("alt_min_m"),
                    rs.getDouble("alt_max_m"),
                    rs.getObject("time_start", OffsetDateTime.class).toInstant(),
                    rs.getObject("time_end", OffsetDateTime.class).toInstant()),
            rs.getInt("version"));

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public IntentRepository(JdbcClient jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
    }

    /** Active intents within the minima of {@code volume}. Read-only; takes no lock. */
    public List<OperationalIntent> findConflicts(Volume4D volume, SeparationMinima minima) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM find_conflicting_intents("
                        + "ST_GeomFromText(:wkt, 4326), :altMin, :altMax, :start, :end, :bh, :bv, :bt)")
                .param("wkt", WktCodec.toWkt(volume.footprint()))
                .param("altMin", volume.altMinM())
                .param("altMax", volume.altMaxM())
                .param("start", utc(volume.timeStart()))
                .param("end", utc(volume.timeEnd()))
                .param("bh", minima.horizontalM())
                .param("bv", minima.verticalM())
                .param("bt", minima.temporalS())
                .query(MAPPER)
                .list();
    }

    /** Atomically registers the intent if nothing conflicts with it. */
    public CreateIntentResult createIfClear(String ussId, Volume4D volume, SeparationMinima minima) {
        return Objects.requireNonNull(tx.execute(status -> {
            acquireWriteLock();
            List<OperationalIntent> conflicts = findConflicts(volume, minima);
            if (!conflicts.isEmpty()) {
                return new CreateIntentResult.Conflict(conflicts);
            }
            UUID id = jdbc.sql("INSERT INTO operational_intents "
                            + "(uss_id, state, footprint, alt_min_m, alt_max_m, time_start, time_end) "
                            + "VALUES (:uss, 'ACCEPTED', ST_GeomFromText(:wkt, 4326), "
                            + ":altMin, :altMax, :start, :end) RETURNING id")
                    .param("uss", ussId)
                    .param("wkt", WktCodec.toWkt(volume.footprint()))
                    .param("altMin", volume.altMinM())
                    .param("altMax", volume.altMaxM())
                    .param("start", utc(volume.timeStart()))
                    .param("end", utc(volume.timeEnd()))
                    .query(UUID.class)
                    .single();
            audit(ussId, "INTENT_CREATED", id);
            return new CreateIntentResult.Created(findById(id).orElseThrow());
        }));
    }

    /**
     * Intents that currently reserve airspace (for dashboards). Intents whose time window has passed are left
     * out even if never ended (e.g. accepted but never flown): they no longer constrain anyone, because the
     * conflict query also checks time.
     */
    public List<OperationalIntent> findActive() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM operational_intents "
                        + "WHERE state IN ('ACCEPTED','ACTIVATED','NONCONFORMING','CONTINGENT') AND time_end >= now() "
                        + "ORDER BY time_start")
                .query(MAPPER)
                .list();
    }

    public Optional<OperationalIntent> findById(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM operational_intents WHERE id = :id")
                .param("id", id)
                .query(MAPPER)
                .optional();
    }

    /** Moves an intent to a new state, enforcing the lifecycle rules. */
    public OperationalIntent updateState(UUID id, OperationalIntentState next) {
        return Objects.requireNonNull(tx.execute(status -> {
            OperationalIntent current = jdbc
                    .sql("SELECT " + COLUMNS + " FROM operational_intents WHERE id = :id FOR UPDATE")
                    .param("id", id)
                    .query(MAPPER)
                    .optional()
                    .orElseThrow(() -> new IntentNotFoundException(id));
            if (!current.state().canTransitionTo(next)) {
                throw new IllegalStateTransitionException(current.state(), next);
            }
            jdbc.sql("UPDATE operational_intents "
                            + "SET state = :state, version = version + 1, updated_at = now() WHERE id = :id")
                    .param("state", next.name())
                    .param("id", id)
                    .update();
            audit(current.ussId(), "INTENT_" + next.name(), id);
            return findById(id).orElseThrow();
        }));
    }

    private void acquireWriteLock() {
        jdbc.sql("SELECT pg_advisory_xact_lock(:key)").param("key", WRITE_LOCK_KEY).query().singleRow();
    }

    private void audit(String ussId, String eventType, UUID subjectId) {
        jdbc.sql("INSERT INTO audit_log (uss_id, event_type, subject_id) VALUES (:uss, :type, :subject)")
                .param("uss", ussId)
                .param("type", eventType)
                .param("subject", subjectId)
                .update();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
