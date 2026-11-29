package io.utm.uss.api;

import io.utm.uss.planning.PlanOutcome;
import io.utm.uss.planning.PlanRequest;
import io.utm.uss.planning.StrategicDeconflictionService;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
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

    public OperationController(StrategicDeconflictionService planner) {
        this.planner = planner;
    }

    /**
     * 201 accepted; 409 for a conflict (body carries an alternative when one exists);
     * 422 when the plan itself is invalid, in restricted airspace or in unsafe weather.
     */
    @PostMapping
    public ResponseEntity<PlanOutcome> submit(@RequestBody PlanRequest request) {
        PlanOutcome outcome = planner.plan(request);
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
}
