package io.utm.uss.tactical;

import io.utm.common.model.OperationalIntent;
import io.utm.common.model.OperationalIntentState;
import io.utm.common.model.TelemetryReport;
import io.utm.uss.planning.IntentRegistry;
import io.utm.uss.tactical.ConflictDetector.Encounter;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The tactical layer of one USS node. Fed every report from utm.telemetry, it acts only on this
 * USS's own drones:
 *
 * <ol>
 *   <li>conformance against the drone's own intent, moving the intent to NONCONFORMING and back;</li>
 *   <li>proximity: neighbours from the shared live state (Redis GEOSEARCH), each assessed for a
 *       current or predicted loss of separation;</li>
 *   <li>avoidance commands for its own drone (see {@link AvoidancePlanner}).</li>
 * </ol>
 *
 * <p>Not thread-safe: the Kafka listener calls it from a single consumer thread.
 */
public class TacticalService {

    /** Neighbour positions, from the shared live-state store. */
    public interface LiveState {
        List<TelemetryReport> near(double lat, double lon, double radiusM);
    }

    /** Where alerts and commands go (Kafka utm.alerts / utm.commands). */
    public interface Outbox {
        void alert(Alert alert);

        void command(Command command);
    }

    private enum PairState { CLEAR, PREDICTED, LOSS }

    private static final Logger log = LoggerFactory.getLogger(TacticalService.class);

    private final String ussId;
    private final IntentRegistry registry;
    private final LiveState live;
    private final Outbox out;
    private final TacticalSettings s;
    private final Clock wall;
    private final ConformanceMonitor conformance;
    private final AvoidancePlanner avoidance;
    private final Map<String, OperationalIntent> intents = new HashMap<>();
    private final Map<String, PairState> pairs = new HashMap<>();
    private final Predicate<String> nonconformingElsewhere;

    public TacticalService(String ussId, IntentRegistry registry, LiveState live, Outbox out,
                           TacticalSettings settings, Clock wall) {
        this(ussId, registry, live, out, settings, wall, intentId -> false);
    }

    /**
     * @param nonconformingElsewhere true for another USS's intent that has been reported NONCONFORMING to
     *                               this node through a subscription notification
     */
    public TacticalService(String ussId, IntentRegistry registry, LiveState live, Outbox out,
                           TacticalSettings settings, Clock wall, Predicate<String> nonconformingElsewhere) {
        this.nonconformingElsewhere = nonconformingElsewhere;
        this.ussId = ussId;
        this.registry = registry;
        this.live = live;
        this.out = out;
        this.s = settings;
        this.wall = wall;
        this.conformance = new ConformanceMonitor(settings);
        this.avoidance = new AvoidancePlanner(settings);
    }

    public void onReport(TelemetryReport r) {
        if (!ussId.equals(r.ussId()) || !r.managed()) {
            return; // other USSs monitor their own drones
        }
        OperationalIntent intent = intent(r.intentId());
        if (intent == null) {
            return;
        }
        if (!(intent.state() == OperationalIntentState.ACTIVATED
                || intent.state() == OperationalIntentState.NONCONFORMING)) {
            if (!intent.state().isActive()) {
                forget(r);
            }
            return;
        }
        checkConformance(r, intent);
        if (r.airborne()) {
            checkProximity(r, intent);
        } else if ("LANDED".equals(r.phase())) {
            forget(r);
        }
    }

    // ---- conformance ---------------------------------------------------------------------------

    private void checkConformance(TelemetryReport r, OperationalIntent intent) {
        conformance.observe(r, intent.volume()).ifPresent(change -> {
            OperationalIntentState next = change.nowConforming()
                    ? OperationalIntentState.ACTIVATED : OperationalIntentState.NONCONFORMING;
            Instant now = wall.instant();
            out.alert(Alert.of(change.nowConforming() ? Alert.Type.CONFORMANCE_RESTORED : Alert.Type.NONCONFORMING,
                    ussId, r, null, change.reason(), now));
            try {
                intents.put(intent.id().toString(), registry.updateState(intent.id(), next));
            } catch (RuntimeException e) {
                log.warn("could not move intent {} to {}: {}", intent.id(), next, e.getMessage());
            }
        });
    }

    // ---- proximity and avoidance ---------------------------------------------------------------

    private void checkProximity(TelemetryReport own, OperationalIntent intent) {
        List<Encounter> encounters = new ArrayList<>();
        for (TelemetryReport other : live.near(own.lat(), own.lon(), s.searchRadiusM())) {
            if (other.droneId().equals(own.droneId()) || !other.airborne()) {
                continue;
            }
            ConflictDetector.assess(own, other, s.minima(), s.alertMinima(), s.lookaheadS(), s.maxReportAgeS())
                    .ifPresent(encounters::add);
        }
        Instant now = wall.instant();
        raisePairAlerts(own, encounters, now);
        if (s.avoidance()) {
            boolean flagged = conformance.isFlagged(own.droneId());
            avoidance.decide(ussId, own, flagged, this::otherNonconforming, intent.volume(), encounters, now)
                    .ifPresent(cmd -> {
                log.info("{} -> {} {}: {}", own.droneId(), cmd.type(),
                        cmd.targetAltM() == null ? "" : String.format("%.0f m", cmd.targetAltM()), cmd.reason());
                out.command(cmd);
            });
        }
    }

    /**
     * Is the other drone's intent known to be NONCONFORMING? Either it is one of this USS's own intents (tracked
     * here; matters when both drones of a pair belong to the same USS, which is every pair for a single
     * centralised USS) or another USS has announced it through a subscription notification.
     */
    private boolean otherNonconforming(String intentId) {
        OperationalIntent mine = intents.get(intentId);
        if (mine != null) {
            return mine.state() == OperationalIntentState.NONCONFORMING;
        }
        return nonconformingElsewhere.test(intentId);
    }

    /** One alert per change of state of each (own, other) pair, not one per report. */
    private void raisePairAlerts(TelemetryReport own, List<Encounter> encounters, Instant now) {
        Map<String, PairState> seen = new HashMap<>();
        for (Encounter e : encounters) {
            String key = own.droneId() + "|" + e.other().droneId();
            PairState next = e.lossNow() ? PairState.LOSS : e.predicted() ? PairState.PREDICTED : PairState.CLEAR;
            seen.put(key, next);
            PairState prev = pairs.getOrDefault(key, PairState.CLEAR);
            if (next == prev) {
                continue;
            }
            if (next == PairState.LOSS) {
                out.alert(Alert.of(Alert.Type.SEPARATION_LOSS, ussId, own, e.other().droneId(),
                        String.format("%.0f m horizontal, %.0f m vertical", e.horizontalM(), e.verticalM()), now));
            } else if (next == PairState.PREDICTED && prev == PairState.CLEAR) {
                out.alert(Alert.of(Alert.Type.PREDICTED_CONFLICT, ussId, own, e.other().droneId(),
                        String.format("loss of separation in %.0f s", e.timeToLossS()), now));
            } else if (next == PairState.CLEAR) {
                out.alert(Alert.of(Alert.Type.CONFLICT_CLEARED, ussId, own, e.other().droneId(), "", now));
            }
            pairs.put(key, next);
        }
        // Pairs whose other drone has left the search radius (or landed) are cleared too.
        String prefix = own.droneId() + "|";
        pairs.entrySet().removeIf(entry -> {
            if (!entry.getKey().startsWith(prefix) || seen.containsKey(entry.getKey())) {
                return false;
            }
            if (entry.getValue() != PairState.CLEAR) {
                out.alert(Alert.of(Alert.Type.CONFLICT_CLEARED, ussId, own,
                        entry.getKey().substring(prefix.length()), "out of range", now));
            }
            return true;
        });
    }

    // ---- state -----------------------------------------------------------------------------------

    private OperationalIntent intent(String intentId) {
        OperationalIntent cached = intents.get(intentId);
        if (cached != null) {
            return cached;
        }
        try {
            Optional<OperationalIntent> fetched = registry.get(UUID.fromString(intentId));
            fetched.filter(i -> i.ussId().equals(ussId)).ifPresent(i -> intents.put(intentId, i));
            return intents.get(intentId);
        } catch (RuntimeException e) {
            log.warn("cannot load intent {}: {}", intentId, e.getMessage());
            return null;
        }
    }

    private void forget(TelemetryReport r) {
        conformance.forget(r.droneId());
        avoidance.forget(r.droneId());
        pairs.keySet().removeIf(k -> k.startsWith(r.droneId() + "|"));
        intents.remove(r.intentId());
    }
}
