# Distributed UTM: dissertation project

Phase 1: infrastructure, spatial schema, shared 4D geometry.
Phase 2: discovery service (DSS-lite) and USS nodes doing strategic deconfliction.

Requires **JDK 25**, Maven 3.9+, Docker. Built on Spring Boot 4.1.x (use 4.0.7 in the root `pom.xml` if 4.1.0 does not resolve).

## Quick start
```bash
docker compose up -d                       # Kafka (KRaft), Redis, PostGIS
mvn -q test                                # unit tests (integration test self-skips)
UTM_IT=true mvn -q test -pl discovery-service -am   # also runs the Java-vs-SQL equivalence test
mvn -q -DskipTests package
java -jar discovery-service/target/discovery-service-0.1.0-SNAPSHOT.jar                       # :8081
java -jar uss-node/target/uss-node-0.1.0-SNAPSHOT.jar --utm.weather.mode=stub                 # :8082 uss-a
java -jar uss-node/target/uss-node-0.1.0-SNAPSHOT.jar --server.port=8083 --utm.uss.id=uss-b --utm.weather.mode=stub
./scripts/demo.sh
```

## Layout
- `common/`: `Volume4D` + conflict predicate, `SeparationMinima`, `WktCodec`, intent model and events. No framework deps.
- `discovery-service/` (:8081): PostGIS-backed registry. `POST /v1/intents` is an atomic *register-if-clear*
  (advisory lock + conflict query + insert in one transaction). Publishes `IntentEvent`s to Kafka `utm.intents`.
- `uss-node/` (:8082+): operator API `POST /v1/operations`. Pipeline: validate -> restricted zones -> weather (Open-Meteo)
  -> reserve via discovery service. On conflict it searches later start times, then altitude shifts, and *offers* a free alternative.
- `infra/postgres/init/01-schema.sql`: tables, GiST indexes, `find_conflicting_intents()`.

## Discovery service API
| Method | Path | Notes |
|---|---|---|
| GET | `/v1/policy` | Network-wide separation minima |
| POST | `/v1/intents` | 201 + intent, or 409 + conflicting intents |
| POST | `/v1/intents/query` | Body is a `Volume4D`; returns conflicting intents without booking |
| GET | `/v1/intents/{id}` | |
| PUT | `/v1/intents/{id}/state` | Lifecycle-checked transition |
| DELETE | `/v1/intents/{id}` | Cancels (state CANCELLED) |

## USS node API
`POST /v1/operations` with `{"droneId": "...", "volume": {...}}`:
201 `ACCEPTED` | 409 `ALTERNATIVE_OFFERED` / `REJECTED_CONFLICT` | 422 `REJECTED_INVALID` / `REJECTED_AIRSPACE` / `REJECTED_WEATHER`.
`DELETE /v1/operations/{intentId}` releases the airspace.

## Design notes worth citing in the report
- **Atomic registration.** Without it, two USSs can both pass a read-only check and both book. The advisory lock is global
  (writes serialise); per-cell locking is the obvious scaling step to measure.
- **Two implementations of one rule.** `Volume4D.conflictsWith` (Java) and `find_conflicting_intents` (SQL) must agree;
  `ConflictQueryEquivalenceTest` checks this on randomised data, skipping cases within centimetres of a threshold
  because Java measures on a local plane and PostGIS on the spheroid.
- **Weather fails closed** by default; `utm.weather.fail-open=true` accepts with a note. `mode=stub` gives repeatable weather
  for experiments, and `utm.weather.stub-wind-ms` simulates a weather event.
- **Alternatives are offered, not reserved**, and must themselves pass the airspace and weather checks.
- **Events are at-least-once, post-commit.** A crash between commit and Kafka send drops the event; a transactional outbox would fix it.
- The bundled restricted zone is **illustrative only**, not real airspace data.

## Not yet built (later phases)
Subscriptions endpoints, drone gateway / PX4, tactical layer, dashboard, evaluation harness.
