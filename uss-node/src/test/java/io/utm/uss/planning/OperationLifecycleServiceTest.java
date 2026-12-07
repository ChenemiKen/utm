package io.utm.uss.planning;

import static org.junit.jupiter.api.Assertions.*;

import io.utm.common.geo.Position;
import io.utm.common.model.OperationalIntent;
import io.utm.common.model.OperationalIntentState;
import io.utm.common.model.Volume4D;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OperationLifecycleServiceTest {

    private StrategicDeconflictionServiceTest.FakeRegistry registry;
    private OperationLifecycleService lifecycle;

    private static Volume4D volume() {
        return new Volume4D(List.of(new Position(51.5, -0.12), new Position(51.5, -0.1185),
                new Position(51.5009, -0.1185)), 50, 100,
                Instant.parse("2026-10-05T10:00:00Z"), Instant.parse("2026-10-05T10:10:00Z"));
    }

    private UUID seed(String ussId, OperationalIntentState state) {
        UUID id = UUID.randomUUID();
        registry.intents.add(new OperationalIntent(id, ussId, state, volume(), 1));
        return id;
    }

    @BeforeEach
    void setUp() {
        registry = new StrategicDeconflictionServiceTest.FakeRegistry();
        lifecycle = new OperationLifecycleService("uss-a", registry);
    }

    @Test
    void fullFlightGoesAcceptedActivatedEnded() {
        UUID id = seed("uss-a", OperationalIntentState.ACCEPTED);
        assertEquals(OperationalIntentState.ACTIVATED, lifecycle.activate(id).state());
        assertEquals(OperationalIntentState.ENDED, lifecycle.end(id).state());
        assertFalse(registry.get(id).orElseThrow().state().isActive(), "ended flight must release airspace");
    }

    @Test
    void repeatedActivateIsIdempotent() {
        UUID id = seed("uss-a", OperationalIntentState.ACCEPTED);
        OperationalIntent first = lifecycle.activate(id);
        OperationalIntent second = lifecycle.activate(id);
        assertEquals(first.version(), second.version(), "a retry must not bump the version");
    }

    @Test
    void cannotEndAFlightThatNeverTookOff() {
        UUID id = seed("uss-a", OperationalIntentState.ACCEPTED);
        assertThrows(IllegalStateTransitionException.class, () -> lifecycle.end(id));
    }

    @Test
    void cannotActivateACancelledPlan() {
        UUID id = seed("uss-a", OperationalIntentState.CANCELLED);
        assertThrows(IllegalStateTransitionException.class, () -> lifecycle.activate(id));
    }

    @Test
    void anotherUssesOperationLooksNotFound() {
        UUID id = seed("uss-b", OperationalIntentState.ACCEPTED);
        assertThrows(OperationNotFoundException.class, () -> lifecycle.get(id));
        assertThrows(OperationNotFoundException.class, () -> lifecycle.activate(id));
        assertEquals(OperationalIntentState.ACCEPTED, registry.get(id).orElseThrow().state());
    }

    @Test
    void unknownIdIsNotFound() {
        assertThrows(OperationNotFoundException.class, () -> lifecycle.get(UUID.randomUUID()));
    }
}
