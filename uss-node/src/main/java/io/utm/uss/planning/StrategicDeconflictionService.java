package io.utm.uss.planning;

import io.utm.common.geo.Position;
import io.utm.common.model.CreateIntentResult;
import io.utm.common.model.OperationalIntent;
import io.utm.common.model.Volume4D;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Pre-flight planning for one USS node: validate, check static airspace, check weather, then
 * reserve the volume atomically through the discovery service. If the volume is taken, look for
 * a nearby free alternative and offer it (without reserving it).
 *
 * <p>All collaborators are interfaces so this class is plain Java and unit-testable without Spring.
 */
public class StrategicDeconflictionService {

    private final String ussId;
    private final IntentRegistry registry;
    private final WeatherProvider weather;
    private final AirspaceProvider airspace;
    private final WeatherLimits limits;
    private final PlanningRules rules;
    private final Clock clock;

    public StrategicDeconflictionService(String ussId, IntentRegistry registry, WeatherProvider weather,
                                         AirspaceProvider airspace, WeatherLimits limits,
                                         PlanningRules rules, Clock clock) {
        this.ussId = ussId;
        this.registry = registry;
        this.weather = weather;
        this.airspace = airspace;
        this.limits = limits;
        this.rules = rules;
        this.clock = clock;
    }

    public PlanOutcome plan(PlanRequest request) {
        Volume4D volume = request.volume();

        List<String> invalid = validate(volume);
        if (!invalid.isEmpty()) {
            return PlanOutcome.rejected(PlanStatus.REJECTED_INVALID, invalid);
        }

        List<String> notes = new ArrayList<>();
        Optional<PlanOutcome> blocked = staticChecks(volume, notes);
        if (blocked.isPresent()) {
            return blocked.get();
        }

        return switch (registry.register(ussId, volume)) {
            case CreateIntentResult.Created created -> PlanOutcome.accepted(created.intent(), notes);
            case CreateIntentResult.Conflict conflict -> offerAlternative(volume, conflict.conflicts(), notes);
        };
    }

    public void cancel(UUID intentId) {
        registry.cancel(intentId);
    }

    // ---- checks ---------------------------------------------------------------------------------

    List<String> validate(Volume4D v) {
        List<String> problems = new ArrayList<>();
        if (v.timeStart().isBefore(clock.instant().minus(rules.startTolerance()))) {
            problems.add("start time is in the past");
        }
        if (v.altMinM() < 0) {
            problems.add("minimum altitude must not be negative");
        }
        if (v.altMaxM() > rules.maxAltitudeM()) {
            problems.add("maximum altitude %.0f m exceeds the %.0f m ceiling"
                    .formatted(v.altMaxM(), rules.maxAltitudeM()));
        }
        if (v.duration().compareTo(rules.maxDuration()) > 0) {
            problems.add("duration %d min exceeds the %d min limit"
                    .formatted(v.duration().toMinutes(), rules.maxDuration().toMinutes()));
        }
        return problems;
    }

    /** Airspace and weather: the checks that do not depend on other operators. Empty means clear. */
    private Optional<PlanOutcome> staticChecks(Volume4D v, List<String> notes) {
        List<String> zoneHits = airspace.zones().stream()
                .filter(z -> z.intersects(v))
                .map(z -> "intersects restricted zone " + z.id() + " (" + z.name() + ")")
                .toList();
        if (!zoneHits.isEmpty()) {
            return Optional.of(PlanOutcome.rejected(PlanStatus.REJECTED_AIRSPACE, zoneHits));
        }

        try {
            List<WeatherSnapshot> forecast = weather.forecast(centroid(v), v.timeStart(), v.timeEnd());
            WeatherAssessor.Assessment a = WeatherAssessor.assess(forecast, limits, v.timeStart(), v.timeEnd());
            if (!a.covered()) {
                return weatherUnavailable("forecast does not cover the flight window", notes);
            }
            if (!a.violations().isEmpty()) {
                return Optional.of(PlanOutcome.rejected(PlanStatus.REJECTED_WEATHER, a.violations()));
            }
        } catch (WeatherUnavailableException e) {
            return weatherUnavailable(e.getMessage(), notes);
        }
        return Optional.empty();
    }

    private Optional<PlanOutcome> weatherUnavailable(String reason, List<String> notes) {
        if (rules.weatherFailOpen()) {
            notes.add("weather not assessed (" + reason + "); accepted because weather checks fail open");
            return Optional.empty();
        }
        return Optional.of(PlanOutcome.rejected(PlanStatus.REJECTED_WEATHER,
                List.of("weather could not be assessed: " + reason)));
    }

    // ---- alternatives -----------------------------------------------------------------------------

    /**
     * Tries later start times first (cheapest for most operators), then altitude shifts. A candidate
     * must pass the same airspace and weather checks as the original and be currently free.
     */
    private PlanOutcome offerAlternative(Volume4D original, List<OperationalIntent> conflicts, List<String> notes) {
        for (Volume4D candidate : candidates(original)) {
            if (staticChecks(candidate, new ArrayList<>()).isPresent()) {
                continue;
            }
            if (registry.findConflicts(candidate).isEmpty()) {
                List<String> why = new ArrayList<>(notes);
                why.add("requested volume conflicts with " + conflicts.size() + " existing intent(s); "
                        + "suggested alternative is currently free but not reserved");
                return PlanOutcome.alternative(candidate, conflicts, why);
            }
        }
        List<String> why = new ArrayList<>(notes);
        why.add("requested volume conflicts with " + conflicts.size() + " existing intent(s); "
                + "no free alternative found within the search limits");
        return PlanOutcome.conflict(conflicts, why);
    }

    private List<Volume4D> candidates(Volume4D v) {
        List<Volume4D> out = new ArrayList<>();
        for (int k = 1; k <= rules.maxTimeShifts(); k++) {
            out.add(v.shiftedBy(rules.timeShiftStep().multipliedBy(k)));
        }
        for (int k = 1; k <= rules.maxAltitudeShifts(); k++) {
            double delta = rules.altitudeStepM() * k;
            if (v.altMaxM() + delta <= rules.maxAltitudeM()) {
                out.add(v.withAltitudeOffset(delta));
            }
            if (v.altMinM() - delta >= 0) {
                out.add(v.withAltitudeOffset(-delta));
            }
        }
        return out;
    }

    private static Position centroid(Volume4D v) {
        double lat = 0, lon = 0;
        for (Position p : v.footprint()) {
            lat += p.lat();
            lon += p.lon();
        }
        int n = v.footprint().size();
        return new Position(lat / n, lon / n);
    }
}
