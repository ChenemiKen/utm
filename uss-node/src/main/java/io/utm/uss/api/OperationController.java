package io.utm.uss.api;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.utm.common.model.OperationalIntent;
import io.utm.uss.planning.OperationLifecycleService;
import io.utm.uss.planning.PlanOutcome;
import io.utm.uss.planning.PlanRequest;
import io.utm.uss.planning.StrategicDeconflictionService;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Operator-facing API of a USS node. */
@RestController
@RequestMapping("/v1/operations")
public class OperationController {

    private final StrategicDeconflictionService planner;
    private final OperationLifecycleService lifecycle;
    private final MeterRegistry metrics;
    private final Timer planTimer;

    public OperationController(StrategicDeconflictionService planner, OperationLifecycleService lifecycle,
                               MeterRegistry metrics) {
        this.planner = planner;
        this.lifecycle = lifecycle;
        this.metrics = metrics;
        this.planTimer = Timer.builder("utm.plan.duration")
                .description("Plan acceptance time: validation, airspace, weather, registration and alternatives")
                .publishPercentileHistogram()
                .register(metrics);
    }

    /**
     * 201 accepted; 409 for a conflict (body carries an alternative when one exists);
     * 422 when the plan itself is invalid, in restricted airspace or in unsafe weather.
     */
    @PostMapping
    public ResponseEntity<PlanOutcome> submit(@RequestBody PlanRequest request) {
        PlanOutcome outcome = planTimer.record(() -> planner.plan(request));
        metrics.counter("utm.plans", "status", outcome.status().name()).increment();
        HttpStatus status = switch (outcome.status()) {
            case ACCEPTED -> HttpStatus.CREATED;
            case ALTERNATIVE_OFFERED, REJECTED_CONFLICT -> HttpStatus.CONFLICT;
            case REJECTED_INVALID, REJECTED_AIRSPACE, REJECTED_WEATHER -> HttpStatus.UNPROCESSABLE_ENTITY;
        };
        return ResponseEntity.status(status).body(outcome);
    }

    /** Cancels an accepted plan, releasing the airspace. */
    @DeleteMapping("/{intentId}")
    public ResponseEntity<Void> cancel(@PathVariable UUID intentId) {
        planner.cancel(intentId);
        return ResponseEntity.noContent().build();
    }

    /** The operation as currently registered; 404 if unknown or owned by another USS. */
    @GetMapping("/{intentId}")
    public OperationalIntent get(@PathVariable UUID intentId) {
        return lifecycle.get(intentId);
    }

    /** Take-off: ACCEPTED -> ACTIVATED. 409 if the current state does not allow it. */
    @PostMapping("/{intentId}/activate")
    public OperationalIntent activate(@PathVariable UUID intentId) {
        return lifecycle.activate(intentId);
    }

    /** Landed: -> ENDED, releasing the airspace. 409 if the current state does not allow it. */
    @PostMapping("/{intentId}/end")
    public OperationalIntent end(@PathVariable UUID intentId) {
        return lifecycle.end(intentId);
    }
}
