package io.utm.uss.planning;

import static org.junit.jupiter.api.Assertions.*;

import io.utm.common.geo.GeoMath;
import io.utm.common.geo.Position;
import io.utm.common.model.CreateIntentResult;
import io.utm.common.model.OperationalIntent;
import io.utm.common.model.OperationalIntentState;
import io.utm.common.model.SeparationMinima;
import io.utm.common.model.Volume4D;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StrategicDeconflictionServiceTest {

    private static final Position ORIGIN = new Position(51.5, -0.12);
    private static final Instant NOW = Instant.parse("2026-10-05T09:30:00Z");
    private static final Instant T0 = Instant.parse("2026-10-05T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    // ---- test doubles ------------------------------------------------------------------------------

    /** In-memory stand-in for the discovery service using the real Volume4D conflict predicate. */
    static class FakeRegistry implements IntentRegistry {
        final List<OperationalIntent> intents = new ArrayList<>();

        void seed(Volume4D v) {
            intents.add(new OperationalIntent(UUID.randomUUID(), "other-uss", OperationalIntentState.ACCEPTED, v, 1));
        }

        @Override
        public CreateIntentResult register(String ussId, Volume4D v) {
            List<OperationalIntent> hits = findConflicts(v);
            if (!hits.isEmpty()) {
                return new CreateIntentResult.Conflict(hits);
            }
            var created = new OperationalIntent(UUID.randomUUID(), ussId, OperationalIntentState.ACCEPTED, v, 1);
            intents.add(created);
            return new CreateIntentResult.Created(created);
        }

        @Override
        public List<OperationalIntent> findConflicts(Volume4D v) {
            return intents.stream().filter(i -> i.volume().conflictsWith(v, SeparationMinima.DEFAULT)).toList();
        }

        @Override
        public void cancel(UUID id) {
            intents.removeIf(i -> i.id().equals(id));
        }

        @Override
        public java.util.Optional<OperationalIntent> get(UUID id) {
            return intents.stream().filter(i -> i.id().equals(id)).findFirst();
        }

        @Override
        public OperationalIntent updateState(UUID id, OperationalIntentState state) {
            OperationalIntent cur = get(id).orElseThrow(() -> new IllegalStateTransitionException("unknown " + id));
            if (!cur.state().canTransitionTo(state)) {
                throw new IllegalStateTransitionException(cur.state() + " -> " + state);
            }
            var next = new OperationalIntent(id, cur.ussId(), state, cur.volume(), cur.version() + 1);
            intents.replaceAll(i -> i.id().equals(id) ? next : i);
            return next;
        }
    }

    private static WeatherProvider calmWeather() {
        return (loc, from, to) -> hours(from, to, 3);
    }

    /** Hourly snapshots covering [from, to]; windFor decides the wind speed of each hour. */
    private static List<WeatherSnapshot> hours(Instant from, Instant to, double wind) {
        return hours(from, to, h -> wind);
    }

    private static List<WeatherSnapshot> hours(Instant from, Instant to, java.util.function.Function<Instant, Double> windFor) {
        List<WeatherSnapshot> out = new ArrayList<>();
        Instant h = from.truncatedTo(java.time.temporal.ChronoUnit.HOURS);
        while (h.isBefore(to)) {
            double w = windFor.apply(h);
            out.add(new WeatherSnapshot(h, w, w * 1.3, 0, 10_000));
            h = h.plusSeconds(3600);
        }
        return out;
    }

    private static NoFlyZone zoneAt(double eastM, double northM, double sideM) {
        return new NoFlyZone("NFZ-1", "test zone", List.of(
                GeoMath.fromLocalMetres(ORIGIN, eastM, northM),
                GeoMath.fromLocalMetres(ORIGIN, eastM + sideM, northM),
                GeoMath.fromLocalMetres(ORIGIN, eastM + sideM, northM + sideM),
                GeoMath.fromLocalMetres(ORIGIN, eastM, northM + sideM)), 0, 120);
    }

    private static Volume4D volume(double eastM, double northM, Instant start, Duration length, double altMin, double altMax) {
        double side = 100;
        List<Position> ring = List.of(
                GeoMath.fromLocalMetres(ORIGIN, eastM, northM),
                GeoMath.fromLocalMetres(ORIGIN, eastM + side, northM),
                GeoMath.fromLocalMetres(ORIGIN, eastM + side, northM + side),
                GeoMath.fromLocalMetres(ORIGIN, eastM, northM + side));
        return new Volume4D(ring, altMin, altMax, start, start.plus(length));
    }

    private static Volume4D standardPlan() {
        return volume(0, 0, T0, Duration.ofMinutes(10), 50, 100);
    }

    private StrategicDeconflictionService service(FakeRegistry reg, WeatherProvider w, List<NoFlyZone> zones, PlanningRules rules) {
        return new StrategicDeconflictionService("uss-a", reg, w, () -> zones, WeatherLimits.DEFAULT, rules, CLOCK);
    }

    private StrategicDeconflictionService service(FakeRegistry reg) {
        return service(reg, calmWeather(), List.of(), PlanningRules.DEFAULT);
    }

    private static PlanningRules rules(int timeShifts, int altShifts, boolean failOpen) {
        return new PlanningRules(120, Duration.ofHours(1), Duration.ofMinutes(1),
                Duration.ofMinutes(5), timeShifts, 30, altShifts, failOpen);
    }

    // ---- tests --------------------------------------------------------------------------------------

    @Test
    void cleanPlanIsAcceptedAndReserved() {
        var reg = new FakeRegistry();
        PlanOutcome out = service(reg).plan(new PlanRequest("drone-1", standardPlan()));
        assertEquals(PlanStatus.ACCEPTED, out.status());
        assertNotNull(out.intent());
        assertEquals("uss-a", out.intent().ussId());
        assertEquals(1, reg.intents.size());
    }

    @Test
    void rejectsAltitudeAboveCeiling() {
        PlanOutcome out = service(new FakeRegistry())
                .plan(new PlanRequest("d", volume(0, 0, T0, Duration.ofMinutes(10), 50, 150)));
        assertEquals(PlanStatus.REJECTED_INVALID, out.status());
        assertTrue(out.notes().get(0).contains("ceiling"));
    }

    @Test
    void rejectsStartInThePast() {
        Instant past = NOW.minus(Duration.ofHours(1));
        PlanOutcome out = service(new FakeRegistry())
                .plan(new PlanRequest("d", volume(0, 0, past, Duration.ofMinutes(10), 50, 100)));
        assertEquals(PlanStatus.REJECTED_INVALID, out.status());
    }

    @Test
    void rejectsOverlongFlight() {
        PlanOutcome out = service(new FakeRegistry())
                .plan(new PlanRequest("d", volume(0, 0, T0, Duration.ofHours(2), 50, 100)));
        assertEquals(PlanStatus.REJECTED_INVALID, out.status());
    }

    @Test
    void rejectsPlanInsideRestrictedZoneAndNeverContactsRegistry() {
        var reg = new FakeRegistry();
        var svc = service(reg, calmWeather(), List.of(zoneAt(-50, -50, 300)), PlanningRules.DEFAULT);
        PlanOutcome out = svc.plan(new PlanRequest("d", standardPlan()));
        assertEquals(PlanStatus.REJECTED_AIRSPACE, out.status());
        assertTrue(reg.intents.isEmpty());
    }

    @Test
    void zoneAboveTheFlightAltitudeDoesNotBlock() {
        var highZone = new NoFlyZone("HIGH", "high zone", zoneAt(-50, -50, 300).footprint(), 200, 400);
        var svc = service(new FakeRegistry(), calmWeather(), List.of(highZone), PlanningRules.DEFAULT);
        assertEquals(PlanStatus.ACCEPTED, svc.plan(new PlanRequest("d", standardPlan())).status());
    }

    @Test
    void rejectsHighWind() {
        WeatherProvider windy = (loc, from, to) -> hours(from, to, 14);
        var svc = service(new FakeRegistry(), windy, List.of(), PlanningRules.DEFAULT);
        PlanOutcome out = svc.plan(new PlanRequest("d", standardPlan()));
        assertEquals(PlanStatus.REJECTED_WEATHER, out.status());
    }

    @Test
    void weatherOutageFailsClosedByDefault() {
        WeatherProvider down = (loc, from, to) -> { throw new WeatherUnavailableException("timeout"); };
        var reg = new FakeRegistry();
        PlanOutcome out = service(reg, down, List.of(), rules(6, 2, false)).plan(new PlanRequest("d", standardPlan()));
        assertEquals(PlanStatus.REJECTED_WEATHER, out.status());
        assertTrue(reg.intents.isEmpty());
    }

    @Test
    void weatherOutageCanFailOpenWithANote() {
        WeatherProvider down = (loc, from, to) -> { throw new WeatherUnavailableException("timeout"); };
        PlanOutcome out = service(new FakeRegistry(), down, List.of(), rules(6, 2, true))
                .plan(new PlanRequest("d", standardPlan()));
        assertEquals(PlanStatus.ACCEPTED, out.status());
        assertTrue(out.notes().stream().anyMatch(n -> n.contains("weather not assessed")));
    }

    @Test
    void conflictYieldsFreeLaterSlotAsAlternativeWithoutReservingIt() {
        var reg = new FakeRegistry();
        reg.seed(volume(0, 0, T0, Duration.ofMinutes(8), 50, 100)); // blocks 10:00-10:08
        PlanOutcome out = service(reg).plan(new PlanRequest("d", standardPlan()));

        assertEquals(PlanStatus.ALTERNATIVE_OFFERED, out.status());
        assertEquals(T0.plus(Duration.ofMinutes(10)), out.suggestion().timeStart()); // first slot clear of the buffer
        assertTrue(reg.findConflicts(out.suggestion()).isEmpty());
        assertEquals(1, reg.intents.size(), "alternative must not be reserved");
        assertNull(out.intent());
        assertEquals(1, out.conflicts().size());
    }

    @Test
    void altitudeShiftIsOfferedWhenTimeShiftsAreExhausted() {
        var reg = new FakeRegistry();
        reg.seed(volume(0, 0, T0, Duration.ofHours(2), 50, 70)); // blocks 50-70 m all morning
        var svc = service(reg, calmWeather(), List.of(), new PlanningRules(
                120, Duration.ofHours(1), Duration.ofMinutes(1), Duration.ofMinutes(5), 2, 60, 1, false));

        PlanOutcome out = svc.plan(new PlanRequest("d", volume(0, 0, T0, Duration.ofMinutes(10), 40, 60)));

        assertEquals(PlanStatus.ALTERNATIVE_OFFERED, out.status());
        assertEquals(T0, out.suggestion().timeStart(), "time shifts are all blocked, so the start is unchanged");
        assertEquals(100.0, out.suggestion().altMinM(), 1e-9);
        assertEquals(120.0, out.suggestion().altMaxM(), 1e-9);
    }

    @Test
    void conflictWithNoFreeAlternativeIsRejected() {
        var reg = new FakeRegistry();
        reg.seed(volume(0, 0, T0, Duration.ofHours(3), 0, 120));
        PlanOutcome out = service(reg, calmWeather(), List.of(), rules(6, 2, false))
                .plan(new PlanRequest("d", standardPlan()));
        assertEquals(PlanStatus.REJECTED_CONFLICT, out.status());
        assertNull(out.suggestion());
    }

    @Test
    void alternativesMustAlsoPassTheWeatherCheck() {
        var reg = new FakeRegistry();
        reg.seed(volume(0, 0, T0, Duration.ofMinutes(50), 50, 100)); // blocks 10:00-10:50
        // 10:00 hour is calm, 11:00 hour is windy: every later slot that clears the blocker lands in 11:00+.
        WeatherProvider windyAfter11 = (loc, from, to) ->
                hours(from, to, h -> h.isBefore(Instant.parse("2026-10-05T11:00:00Z")) ? 3.0 : 14.0);
        var svc = service(reg, windyAfter11, List.of(), rules(12, 0, false));
        PlanOutcome out = svc.plan(new PlanRequest("d", standardPlan()));
        assertEquals(PlanStatus.REJECTED_CONFLICT, out.status(),
                "a slot at/after 10:55 overlaps the windy 11:00 hour, so it must not be offered");
    }

    @Test
    void cancelReleasesTheReservation() {
        var reg = new FakeRegistry();
        var svc = service(reg);
        PlanOutcome out = svc.plan(new PlanRequest("d", standardPlan()));
        svc.cancel(out.intent().id());
        assertTrue(reg.intents.isEmpty());
    }
}
