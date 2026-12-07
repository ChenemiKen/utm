# Distributed UTM: dissertation project

Phase 1: infrastructure, spatial schema, shared 4D geometry.
Phase 2: discovery service (DSS-lite) and USS nodes doing strategic deconfliction.
Phase 3: drone gateway (Python): simulated drones fly accepted plans, Remote ID telemetry -> Kafka -> Redis live state.
Phase 4: tactical layer (conformance, conflict prediction, decentralised avoidance) and F3548-style subscriptions.
Phase 5: live dashboard (React + Leaflet over WebSocket) and observability (Prometheus + Grafana).
Phase 6: evaluation harness and the centralised baseline it compares against.

Requires **JDK 25**, Maven 3.9+, Docker, Python 3.12+, Node 20+ (dashboard build only). Built on Spring Boot 4.1.x (use 4.0.7 in the root `pom.xml` if 4.1.0 does not resolve).

## Quick start
```bash
docker compose up -d                       # Kafka (KRaft), Redis, PostGIS, Prometheus :9090, Grafana :3000
mvn -q test                                # unit tests (integration test self-skips)
UTM_IT=true mvn -q test -pl discovery-service -am   # also runs the Java-vs-SQL equivalence test
mvn -q -DskipTests package
java -jar discovery-service/target/discovery-service-0.1.0-SNAPSHOT.jar                       # :8081
java -jar uss-node/target/uss-node-0.1.0-SNAPSHOT.jar --utm.weather.mode=stub                 # :8082 uss-a
java -jar uss-node/target/uss-node-0.1.0-SNAPSHOT.jar --server.port=8083 --utm.uss.id=uss-b --utm.weather.mode=stub
./scripts/demo.sh

# Phase 3: drone gateway
cd drone-gateway && python -m venv .venv && .venv/Scripts/pip install -e ".[dev]"   # (.venv/bin on Linux)
.venv/Scripts/python -m pytest -q
.venv/Scripts/python -m utm_gateway ingest &                                        # Kafka -> Redis live state
.venv/Scripts/python -m utm_gateway scenario --drones 20                            # plan + fly 20 drones in real time
.venv/Scripts/python -m utm_gateway scenario --drones 5 --layout shared --time-scale 10 --fast-forward

# Phase 4: tactical scenarios (real time). Each ends with a ground-truth separation report.
.venv/Scripts/python -m utm_gateway scenario --layout head-on --uss http://localhost:8082   # unmanaged intruder
.venv/Scripts/python -m utm_gateway scenario --layout deviate                              # drone strays into another USS's volume
# Control run: restart a node with --utm.tactical.avoidance=false (detect and alert only)

# Phase 5: live dashboard on http://localhost:8090 (Grafana: http://localhost:3000, dashboard "UTM overview")
cd dashboard/web && npm install && npm run build && npm test            # builds dist/, served by the API
cd dashboard/api && python -m venv .venv && .venv/Scripts/pip install -e ".[dev]"
.venv/Scripts/python -m utm_dashboard                                   # :8090 (npm run dev for UI work on :5173)

# Phase 6: evaluation. The harness starts and stops the Java services and the ingester itself, so stop any you
# started by hand (ports 8081-8085, 9101 must be free). Docker infra must be up. Build the jars first.
mvn -q package -DskipTests
cd evaluation && python -m venv .venv && .venv/Scripts/pip install -e ../drone-gateway -e ".[dev]"
.venv/Scripts/python -m utm_eval plan --suite all                       # list runs and an estimate, starts nothing
.venv/Scripts/python -m utm_eval run --suite safety --quick --repeats 1 # smoke test
.venv/Scripts/python -m utm_eval run --suite all --repeats 3            # full evaluation (~4 h)
.venv/Scripts/python -m utm_eval analyse results/<dir>                  # re-run the analysis only
```

## Layout
- `common/`: `Volume4D` + conflict predicate, `SeparationMinima`, `WktCodec`, intent model and events. No framework deps.
- `discovery-service/` (:8081): PostGIS-backed registry. `POST /v1/intents` is an atomic *register-if-clear*
  (advisory lock + conflict query + insert in one transaction). Publishes `IntentEvent`s to Kafka `utm.intents`.
- `uss-node/` (:8082+): operator API `POST /v1/operations`. Pipeline: validate -> restricted zones -> weather (Open-Meteo)
  -> reserve via discovery service. On conflict it searches later start times, then altitude shifts, and *offers* a free alternative.
- `infra/postgres/init/01-schema.sql`: tables, GiST indexes, `find_conflicting_intents()`.
- `uss-node` `tactical/`: `ConformanceMonitor`, `ConflictDetector`, `AvoidancePlanner`, orchestrated by `TacticalService`
  (fed from Kafka `utm.telemetry`, neighbours from Redis, publishes `utm.alerts` / `utm.commands`).
  `subscriptions/`: `NotifyingIntentRegistry` (subscribe, notify, unsubscribe around every intent change), `NeighbourIntents`.
- `dashboard/api` (Python, FastAPI): consumes `utm.telemetry`, `utm.alerts`, `utm.intents`, `utm.commands`; one snapshot
  per browser on connect, then 250 ms deltas over `/ws`. Seeds active intents from `GET /v1/intents` and zones from a USS.
  `dashboard/web` (React + Leaflet): drones by USS with trails and heading, intent volumes by state, restricted zones,
  conflict rings, event feed (alerts + commands) and drone table. Light and dark themes.
- `infra/prometheus`, `infra/grafana`: scrape config; provisioned datasource and the "UTM overview" dashboard, generated by
  `infra/grafana/generate_dashboard.py` (edit there, re-run, Grafana reloads it).
- `drone-gateway/` (Python): `sim.py` kinematic drone emitting MAVLink `GLOBAL_POSITION_INT`-shaped state;
  `remote_id.py` F3411-style encoder; `gateway.py` one tick loop for all flights (activate -> fly -> end via the
  drone's own USS); `ingest.py` Kafka `utm.telemetry` -> Redis (`utm:live:geo` GEO set, `utm:live:drone:{id}` TTL'd
  hash); `scenario.py` grid / shared-airspace multi-drone runs.
- `evaluation/` (Python, `utm_eval`): experiment suites (`experiments.py`), process control and fault injection
  (`services.py`), per-run execution (`runner.py`), Kafka alert/command recorder, before/after metric scrapes
  (`metrics.py`), an independent double-booking oracle (`oracle.py`), and `analyse.py` (summary.csv, report.md,
  figures). Results go to `evaluation/results/<time>-<suite>/`.

## Discovery service API
| Method | Path | Notes |
|---|---|---|
| GET | `/v1/policy` | Network-wide separation minima |
| POST | `/v1/intents` | 201 + intent, or 409 + conflicting intents |
| POST | `/v1/intents/query` | Body is a `Volume4D`; returns conflicting intents without booking |
| GET | `/v1/intents` | Active intents whose window has not ended (dashboards) |
| GET | `/v1/intents/{id}` | |
| PUT | `/v1/intents/{id}/state` | Lifecycle-checked transition |
| DELETE | `/v1/intents/{id}` | Cancels (state CANCELLED) |
| POST | `/v1/subscriptions` | `{ussId, footprint, timeStart, timeEnd, callbackUrl}` -> 201 |
| GET / DELETE | `/v1/subscriptions/{id}` | |
| POST | `/v1/subscriptions/query?excludeUss=` | Body is a `Volume4D`; subscribers to notify about a change there |

## USS node API
`POST /v1/operations` with `{"droneId": "...", "volume": {...}}`:
201 `ACCEPTED` | 409 `ALTERNATIVE_OFFERED` / `REJECTED_CONFLICT` | 422 `REJECTED_INVALID` / `REJECTED_AIRSPACE` / `REJECTED_WEATHER`.
`DELETE /v1/operations/{intentId}` releases the airspace.
`GET /v1/operations/{id}`, `POST /v1/operations/{id}/activate` (take-off), `POST /v1/operations/{id}/end` (landed):
404 if the intent belongs to another USS, 409 on an illegal lifecycle transition; repeats are idempotent.
`POST /uss/v1/notifications/intents` (USS-to-USS: another node pushes an intent change), `GET /v1/traffic` (what this
node knows about nearby operations of other USSs), `GET /v1/airspace/zones` (restricted zones it plans against).

## Metrics (Prometheus, scraped every 5 s)
| Metric | Where | Meaning |
|---|---|---|
| `utm_separation_violation_ticks_total`, `utm_separation_min_horizontal_m` | scenario runner :9102 | Ground truth, independent of the USS nodes |
| `utm_alert_detection_latency_milliseconds` | USS | Gateway send of the report -> alert raised |
| `utm_gateway_command_latency_ms` | scenario runner | USS issues command -> drone applies it |
| `utm_telemetry_consume_latency_milliseconds` | USS | Gateway send -> USS consumes |
| `utm_ingest_latency_ms` | ingester :9101 | Gateway send -> Redis live state |
| `utm_plan_duration_seconds` | USS | Plan acceptance time (`POST /v1/operations`) |
| `utm_intents_register_duration_seconds` | discovery | Atomic register-if-clear incl. advisory-lock wait |
| `utm_tactical_processing_seconds` | USS | Conformance + neighbour search + prediction + avoidance per report |
| `utm_alerts_total{type}`, `utm_commands_total{type}`, `utm_plans_total{status}` | USS | Counts |
| `http_server_requests_seconds` (percentile histograms) | Java services | Per-endpoint latency |
| `utm_telemetry_consumed_total{own}` | USS | Reports consumed; `own=false` is telemetry a node reads but does not act on |
| `utm_notifications_sent_total{outcome}`, `utm_subscriptions_calls_total{op}` | USS | Coordination traffic: USS-to-USS pushes, DSS subscription calls |

USS nodes warm up Kafka metadata and the Redis connection at startup; without it the first alert/command after a
restart cost ~0.75 s and tactical processing spiked to seconds, polluting the percentiles. For evaluation runs, still
discard the first minute after a restart (JIT warm-up: the first plan took ~6.8 s).

Kafka: `utm.alerts` (NONCONFORMING, CONFORMANCE_RESTORED, PREDICTED_CONFLICT, SEPARATION_LOSS, CONFLICT_CLEARED; each
carries `detectionLatencyMs`), `utm.commands` (CHANGE_ALTITUDE, HOLD, RESUME, keyed by drone id; the gateway executes them).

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
- **Activate before take-off.** The gateway asks the USS to activate the intent and the drone stays on the ground
  until it is confirmed (F3548 order); a refused activation means no flight. USS calls run on a worker pool so a slow
  round-trip never delays other drones' telemetry.
- **Sim time.** Telemetry timestamps are sim time; `--time-scale` > 1 is for development only. Measured on the dev
  laptop (20 drones, 1 Hz, real time): no report gap above 1.0 s, Kafka 3300/3300 delivered, gateway -> Redis
  latency p50 ~70 ms / p95 ~105 ms (Kafka in Docker Desktop on Windows; worth re-measuring on Linux).
- **Simulator scope.** Point-mass, constant speeds, instant turns, optional Gaussian GNSS noise. Take-off and
  landing pass below the volume's altitude band; Phase 4 conformance must treat those phases explicitly.

## Tactical layer (Phase 4) design notes
- **Each USS acts only on its own drones** and never commands another USS's drone. Right-of-way rules make both sides
  of an encounter reach compatible decisions without talking: (1) a drone flagged NONCONFORMING by its own USS yields;
  (2) a drone another USS has *announced* nonconforming (via subscription notification) does not get right of way;
  (3) unmanaged traffic is always given way to; (4) otherwise the lower drone id yields. **Escalation:** if the conflict
  is still predicted after `yield-grace-s` (5 s), the right-of-way drone acts too: covers a failed or partitioned USS
  and a yielding manoeuvre too slow for the warning available.
- **Manoeuvre:** move to the edge of the drone's *own* altitude band farthest from the other drone (stays conformant);
  on a tie the yielder goes up and an escalating drone goes down. HOLD if the band cannot give vertical separation.
  RESUME only once the encounter is diverging or gone for `resume-clear-s`, and never while the drone is itself
  nonconforming (it would drop back into the traffic it intruded on).
- **Prediction:** exact constant-velocity closest-approach (interval intersection, not sampling), against an *alerting*
  volume (75 m / 20 m) larger than the minima (50 m / 15 m) that define a loss. Neighbour reports are extrapolated to
  the own report's timestamp; reports older than 3 s are ignored.
- **Conformance** with hysteresis (3 bad reports to flag, 3 good to clear). Below-band flight is allowed only while
  climbing or descending (take-off/landing).
- **Subscriptions (F3548 subset):** each accepted intent subscribes to its footprint's bounding box grown by 500 m.
  After every create/state change the owning USS asks the discovery service which *other* USSs subscribe nearby and
  pushes the intent to them directly. Deviation from F3548: the discovery service returns subscribers from a separate
  query rather than in the write response, so a subscription created between the write and the query can be missed.
  Notification failures never fail the intent operation; the discovery service remains the source of truth.
- **Measured (dev laptop, real time):**
  | Scenario | Avoidance | Violations (ground truth) | Closest at < 15 m vertical |
  |---|---|---|---|
  | head-on, unmanaged intruder | on | 0 | 291 m |
  | head-on, unmanaged intruder | **off** (control) | **39 s** | **13 m** |
  | deviate into another USS's volume | on | 0 | 256 m |
  | 20-drone grid, normal ops | on | 0 | 210 m |
  Command latency (USS decision -> drone) typically 25-60 ms.
- **Known limitation:** constant-velocity prediction does not know drones turn at their circuit corners. In the
  20-drone grid it raised 1 false conflict (two adjacent drones heading toward each other 232 m apart; a 1 s climb
  and resume). Intent-aware prediction (ignore conforming managed drones whose volumes are separated) would remove it.
  Conversely, traffic that turns *toward* you is seen late: in an earlier deviate run, 4 s of warning before the alerting
  volume was added gave one 1 s violation at 42 m.

## Evaluation (Phase 6) design notes
- **Centralised baseline** = the same USS software with every operator on one node (`central`). The comparison
  isolates the architectural variable (one authority vs autonomous USSs coordinating through the DSS and
  subscriptions) rather than comparing two different implementations. Distributed topologies: `dist2`, `dist4`,
  drones assigned round-robin.
- Making the baseline fair needed one fix: when both drones of a pair belong to the same USS, the planner now takes
  the other drone's NONCONFORMING state from the node's own intent state (before, only notifications from other
  USSs fed it, so with one node a conforming lower-id drone would also yield to a stray).
- Suites: `safety` (head-on with unmanaged traffic; stray drone, avoidance on / detect-only), `scale` (10-100 drones,
  no conflicts), `contention` (30 plans for the same volume, 10 in flight at once), `fault` (a node is killed 20 s
  after take-off, before the stray at 40 s).
- Per run: services are scraped immediately before and after and subtracted, so counters and histograms cover exactly
  that run; CPU seconds per process from psutil; alerts and commands recorded from Kafka (detection latency exact per
  alert); ground truth from the scenario runner; accepted plans re-checked by an independent geometric oracle.
- Fresh JVMs get a warm-up flight before measurement; the intent registry and Redis are emptied between runs; Kafka
  consumer groups are reset to the end of `utm.telemetry` before a node starts (otherwise a restarted node replays
  everything published while it was down). Drone ids carry a per-run prefix so no state carries over.
- Threats to validity are listed at the end of every generated report (single machine, shared DSS, simulated drones).

## Not yet built
PX4 SITL source for the gateway (deferred).
