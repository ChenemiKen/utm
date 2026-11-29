package io.utm.discovery.repo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.utm.common.geo.GeoMath;
import io.utm.common.geo.Position;
import io.utm.common.geo.WktCodec;
import io.utm.common.model.OperationalIntent;
import io.utm.common.model.SeparationMinima;
import io.utm.common.model.Volume4D;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Asserts that the Java predicate {@link Volume4D#conflictsWith} and the SQL function
 * find_conflicting_intents() agree on randomised data. Needs the docker-compose Postgres:
 *
 * <pre>docker compose up -d postgres && UTM_IT=true mvn -pl discovery-service -am test</pre>
 *
 * It only inserts and deletes rows tagged with its own uss_id, so it is safe on a dev database.
 * Cases within a small margin of a threshold are skipped, because Java measures distance on a
 * local plane while PostGIS uses the spheroid; the two may legitimately differ by centimetres.
 */
@EnabledIfEnvironmentVariable(named = "UTM_IT", matches = "true")
class ConflictQueryEquivalenceTest {

    private static final String USS = "it-equivalence";
    private static final Position ORIGIN = new Position(51.5, -0.12);
    private static final Instant T0 = Instant.parse("2026-10-05T10:00:00Z");
    private static final SeparationMinima MINIMA = SeparationMinima.DEFAULT;

    private JdbcClient jdbc;
    private IntentRepository repo;

    @BeforeEach
    void connect() {
        var ds = new DriverManagerDataSource("jdbc:postgresql://localhost:5432/utm", "utm", "utm_dev_password");
        jdbc = JdbcClient.create(ds);
        repo = new IntentRepository(jdbc, new TransactionTemplate(new DataSourceTransactionManager(ds)));
        cleanUp();
    }

    @AfterEach
    void cleanUp() {
        jdbc.sql("DELETE FROM operational_intents WHERE uss_id = :u").param("u", USS).update();
    }

    @Test
    void javaAndSqlAgreeOnRandomVolumes() {
        Random rnd = new Random(42);
        Map<UUID, Volume4D> stored = new HashMap<>();
        for (int i = 0; i < 80; i++) {
            Volume4D v = randomVolume(rnd);
            UUID id = jdbc.sql("INSERT INTO operational_intents "
                            + "(uss_id, state, footprint, alt_min_m, alt_max_m, time_start, time_end) "
                            + "VALUES (:u, 'ACCEPTED', ST_GeomFromText(:wkt, 4326), :a, :b, :s, :e) RETURNING id")
                    .param("u", USS)
                    .param("wkt", WktCodec.toWkt(v.footprint()))
                    .param("a", v.altMinM())
                    .param("b", v.altMaxM())
                    .param("s", v.timeStart().atOffset(ZoneOffset.UTC))
                    .param("e", v.timeEnd().atOffset(ZoneOffset.UTC))
                    .query(UUID.class)
                    .single();
            stored.put(id, v);
        }

        int compared = 0;
        int conflictsSeen = 0;
        for (int i = 0; i < 150; i++) {
            Volume4D probe = randomVolume(rnd);
            if (stored.values().stream().anyMatch(v -> nearThreshold(probe, v))) {
                continue;
            }
            Set<UUID> expected = stored.entrySet().stream()
                    .filter(e -> probe.conflictsWith(e.getValue(), MINIMA))
                    .map(Map.Entry::getKey)
                    .collect(Collectors.toSet());
            Set<UUID> actual = repo.findConflicts(probe, MINIMA).stream()
                    .filter(c -> USS.equals(c.ussId()))
                    .map(OperationalIntent::id)
                    .collect(Collectors.toSet());
            assertEquals(expected, actual, "Java and SQL disagree for probe #" + i);
            compared++;
            conflictsSeen += expected.size();
        }
        assertTrue(compared >= 50, "too many probes skipped: only " + compared + " compared");
        assertTrue(conflictsSeen > 0, "test data never produced a conflict; widen the random area");
    }

    // ---- helpers ------------------------------------------------------------------------------

    private static Volume4D randomVolume(Random r) {
        double east = r.nextDouble() * 1500, north = r.nextDouble() * 1500;
        double w = 50 + r.nextDouble() * 250, h = 50 + r.nextDouble() * 250;
        List<Position> ring = List.of(
                GeoMath.fromLocalMetres(ORIGIN, east, north),
                GeoMath.fromLocalMetres(ORIGIN, east + w, north),
                GeoMath.fromLocalMetres(ORIGIN, east + w, north + h),
                GeoMath.fromLocalMetres(ORIGIN, east, north + h));
        double altMin = r.nextDouble() * 100;
        Instant start = T0.plusSeconds(r.nextInt(7200));
        return new Volume4D(ring, altMin, altMin + 10 + r.nextDouble() * 40,
                start, start.plusSeconds(300 + r.nextInt(1800)));
    }

    /** True if any of the three dimensions sits within a hair of its threshold for this pair. */
    private static boolean nearThreshold(Volume4D a, Volume4D b) {
        double horizontal = a.horizontalDistanceM(b);
        double timeGapS = Math.max(
                (b.timeStart().toEpochMilli() - a.timeEnd().toEpochMilli()) / 1000.0,
                (a.timeStart().toEpochMilli() - b.timeEnd().toEpochMilli()) / 1000.0);
        double altGapM = Math.max(a.altMinM() - b.altMaxM(), b.altMinM() - a.altMaxM());
        return Math.abs(horizontal - MINIMA.horizontalM()) < 1.0
                || Math.abs(timeGapS - MINIMA.temporalS()) < 1.0
                || Math.abs(altGapM - MINIMA.verticalM()) < 0.01;
    }
}
