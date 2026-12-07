package io.utm.uss.tactical;

import static io.utm.uss.tactical.Reports.*;
import static org.junit.jupiter.api.Assertions.*;

import io.utm.common.model.CreateIntentResult;
import io.utm.common.model.OperationalIntent;
import io.utm.common.model.OperationalIntentState;
import io.utm.common.model.TelemetryReport;
import io.utm.common.model.Volume4D;
import io.utm.uss.planning.IntentRegistry;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TacticalServiceTest {

    static class Registry implements IntentRegistry {
        final Map<UUID, OperationalIntent> intents = new HashMap<>();
        final List<OperationalIntentState> transitions = new ArrayList<>();

        UUID add(String uss, Volume4D v) {
            UUID id = UUID.randomUUID();
            intents.put(id, new OperationalIntent(id, uss, OperationalIntentState.ACTIVATED, v, 2));
            return id;
        }

        @Override public CreateIntentResult register(String ussId, Volume4D volume) { throw new UnsupportedOperationException(); }
        @Override public List<OperationalIntent> findConflicts(Volume4D volume) { return List.of(); }
        @Override public void cancel(UUID intentId) {}
        @Override public Optional<OperationalIntent> get(UUID id) { return Optional.ofNullable(intents.get(id)); }

        @Override
        public OperationalIntent updateState(UUID id, OperationalIntentState state) {
            transitions.add(state);
            var cur = intents.get(id);
            var next = new OperationalIntent(id, cur.ussId(), state, cur.volume(), cur.version() + 1);
            intents.put(id, next);
            return next;
        }
    }

    static class Out implements TacticalService.Outbox {
        final List<Alert> alerts = new ArrayList<>();
        final List<Command> commands = new ArrayList<>();
        @Override public void alert(Alert a) { alerts.add(a); }
        @Override public void command(Command c) { commands.add(c); }

        List<Alert.Type> types() { return alerts.stream().map(Alert::type).toList(); }
    }

    private Registry registry;
    private Out out;
    private List<TelemetryReport> neighbours;
    private TacticalService service;
    private String intentA;

    @BeforeEach
    void setUp() {
        registry = new Registry();
        out = new Out();
        neighbours = new ArrayList<>();
        service = new TacticalService("uss-a", registry, (lat, lon, r) -> neighbours, out,
                TacticalSettings.DEFAULT, Clock.fixed(T0, ZoneOffset.UTC));
        intentA = registry.add("uss-a", square(-500, -100, 1000)).toString();
    }

    private TelemetryReport own(double east, double north, double h, double t) {
        return at("drone-01", "uss-a", intentA, east, north, h, 10.0, 90.0, 0, t);
    }

    @Test
    void ignoresOtherUssesDrones() {
        service.onReport(at("drone-09", "uss-b", UUID.randomUUID().toString(), 0, 0, 75, 10.0, 90.0, 0, 0));
        assertTrue(out.alerts.isEmpty());
    }

    @Test
    void deviationFlagsTheIntentNonconformingAndRecoveryRestoresIt() {
        for (int t = 0; t < 3; t++) {
            service.onReport(own(600 + t, 0, 75, t)); // 100 m east of its footprint
        }
        assertEquals(List.of(OperationalIntentState.NONCONFORMING), registry.transitions);
        assertEquals(List.of(Alert.Type.NONCONFORMING), out.types());
        for (int t = 3; t < 6; t++) {
            service.onReport(own(0, 0, 75, t));
        }
        assertEquals(List.of(OperationalIntentState.NONCONFORMING, OperationalIntentState.ACTIVATED), registry.transitions);
        assertEquals(Alert.Type.CONFORMANCE_RESTORED, out.alerts.get(1).type());
    }

    @Test
    void headOnWithAnIntruderRaisesOneAlertPerStateChangeAndOneCommand() {
        for (int t = 0; t < 3; t++) {
            neighbours.clear();
            neighbours.add(at("intruder", "none", null, 400 - 10 * t, 0, 75, 10.0, 270.0, 0, t));
            service.onReport(own(10 * t, 0, 75, t));
        }
        assertEquals(List.of(Alert.Type.PREDICTED_CONFLICT), out.types(), "alert raised once, not every report");
        assertEquals(1, out.commands.size());
        assertEquals(Command.Type.CHANGE_ALTITUDE, out.commands.get(0).type());

        neighbours.clear(); // intruder left the search radius
        service.onReport(own(40, 0, 97, 4));
        assertEquals(Alert.Type.CONFLICT_CLEARED, out.alerts.getLast().type());
    }

    @Test
    void detectOnlyModeAlertsButNeverCommands() {
        service = new TacticalService("uss-a", registry, (lat, lon, r) -> neighbours, out,
                TacticalSettings.DEFAULT.withAvoidance(false), Clock.fixed(T0, ZoneOffset.UTC));
        neighbours.add(at("intruder", "none", null, 30, 0, 75, 0.0, null, 0, 0));
        service.onReport(own(0, 0, 75, 0));
        assertEquals(List.of(Alert.Type.SEPARATION_LOSS), out.types());
        assertTrue(out.commands.isEmpty());
    }

    @Test
    void groundedNeighboursAreNotTraffic() {
        neighbours.add(withPhase(at("parked", "uss-b", "x", 10, 0, 0, 0.0, null, 0, 0), "Ground", "LANDED", 0));
        service.onReport(own(0, 0, 75, 0));
        assertTrue(out.alerts.isEmpty());
    }

    @Test
    void ownNonconformingDroneYieldsToOwnConformingDroneWhateverTheIds() {
        // Both drones belong to uss-a (as in a single, centralised USS). The higher id strays: it must yield,
        // and the conforming lower id must not be moved by the "lower id yields" tie-break.
        String intentB = registry.add("uss-a", square(2000, 2000, 200)).toString();
        for (int t = 0; t < 3; t++) {
            service.onReport(at("drone-02", "uss-a", intentB, 300, 0, 75, 10.0, 270.0, 0, t));
        }
        assertEquals(List.of(OperationalIntentState.NONCONFORMING), registry.transitions);

        var stray = at("drone-02", "uss-a", intentB, 300, 0, 75, 10.0, 270.0, 0, 3);
        neighbours.add(stray);
        service.onReport(own(0, 0, 75, 3));
        assertTrue(out.commands.isEmpty(), "conforming drone-01 keeps right of way: " + out.commands);

        neighbours.clear();
        neighbours.add(own(0, 0, 75, 3));
        service.onReport(stray);
        assertEquals(1, out.commands.size());
        assertEquals("drone-02", out.commands.get(0).droneId());
    }
}
