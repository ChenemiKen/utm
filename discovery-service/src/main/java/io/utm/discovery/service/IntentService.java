package io.utm.discovery.service;

import io.utm.common.model.CreateIntentRequest;
import io.utm.common.model.CreateIntentResult;
import io.utm.common.model.IntentEvent;
import io.utm.common.model.IntentEventType;
import io.utm.common.model.OperationalIntent;
import io.utm.common.model.OperationalIntentState;
import io.utm.common.model.SeparationMinima;
import io.utm.common.model.Volume4D;
import io.utm.discovery.config.SeparationProperties;
import io.utm.discovery.events.IntentEventPublisher;
import io.utm.discovery.repo.IntentRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Not transactional itself: the repository owns transactions, and events go out only after commit. */
@Service
public class IntentService {

    private final IntentRepository repo;
    private final IntentEventPublisher events;
    private final SeparationProperties separation;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final Timer registerTimer;

    public IntentService(IntentRepository repo, IntentEventPublisher events,
                         SeparationProperties separation, Clock clock, MeterRegistry metrics) {
        this.repo = repo;
        this.events = events;
        this.separation = separation;
        this.clock = clock;
        this.metrics = metrics;
        // Includes waiting for the global advisory lock, so it shows write contention as load grows.
        this.registerTimer = Timer.builder("utm.intents.register.duration")
                .description("Atomic register-if-clear, including advisory-lock wait")
                .publishPercentileHistogram()
                .register(metrics);
    }

    public SeparationMinima policy() {
        return separation.toMinima();
    }

    public CreateIntentResult create(CreateIntentRequest request) {
        CreateIntentResult result = registerTimer.record(
                () -> repo.createIfClear(request.ussId(), request.volume(), policy()));
        metrics.counter("utm.intents.registrations", "result",
                result instanceof CreateIntentResult.Created ? "created" : "conflict", "uss", request.ussId()).increment();
        if (result instanceof CreateIntentResult.Created created) {
            events.publish(new IntentEvent(IntentEventType.CREATED, created.intent(), clock.instant()));
        }
        return result;
    }

    public List<OperationalIntent> findConflicts(Volume4D volume) {
        return repo.findConflicts(volume, policy());
    }

    public List<OperationalIntent> active() {
        return repo.findActive();
    }

    public OperationalIntent get(UUID id) {
        return repo.findById(id).orElseThrow(() -> new IntentNotFoundException(id));
    }

    public OperationalIntent updateState(UUID id, OperationalIntentState state) {
        OperationalIntent updated = repo.updateState(id, state);
        metrics.counter("utm.intents.transitions", "state", state.name()).increment();
        events.publish(new IntentEvent(IntentEventType.STATE_CHANGED, updated, clock.instant()));
        return updated;
    }
}
