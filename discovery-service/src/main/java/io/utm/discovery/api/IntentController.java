package io.utm.discovery.api;

import io.utm.common.model.ConflictResponse;
import io.utm.common.model.CreateIntentRequest;
import io.utm.common.model.CreateIntentResult;
import io.utm.common.model.OperationalIntent;
import io.utm.common.model.OperationalIntentState;
import io.utm.common.model.SeparationMinima;
import io.utm.common.model.UpdateStateRequest;
import io.utm.common.model.Volume4D;
import io.utm.discovery.service.IntentService;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1")
public class IntentController {

    private final IntentService service;

    public IntentController(IntentService service) {
        this.service = service;
    }

    /** The separation minima every USS must plan against. */
    @GetMapping("/policy")
    public SeparationMinima policy() {
        return service.policy();
    }

    /** Atomic register-if-clear. 201 on success, 409 with the conflicting intents otherwise. */
    @PostMapping("/intents")
    public ResponseEntity<Object> create(@RequestBody CreateIntentRequest request) {
        return switch (service.create(request)) {
            case CreateIntentResult.Created c -> ResponseEntity
                    .created(URI.create("/v1/intents/" + c.intent().id()))
                    .body(c.intent());
            case CreateIntentResult.Conflict c -> ResponseEntity.status(409)
                    .body(new ConflictResponse("Volume conflicts with existing operational intents", c.conflicts()));
        };
    }

    /** Read-only conflict probe, used by USS nodes to evaluate alternatives without booking them. */
    @PostMapping("/intents/query")
    public List<OperationalIntent> query(@RequestBody Volume4D volume) {
        return service.findConflicts(volume);
    }

    /** Active intents (ACCEPTED, ACTIVATED, NONCONFORMING, CONTINGENT). */
    @GetMapping("/intents")
    public List<OperationalIntent> active() {
        return service.active();
    }

    @GetMapping("/intents/{id}")
    public OperationalIntent get(@PathVariable UUID id) {
        return service.get(id);
    }

    @PutMapping("/intents/{id}/state")
    public OperationalIntent updateState(@PathVariable UUID id, @RequestBody UpdateStateRequest request) {
        return service.updateState(id, request.state());
    }

    @DeleteMapping("/intents/{id}")
    public ResponseEntity<Void> cancel(@PathVariable UUID id) {
        service.updateState(id, OperationalIntentState.CANCELLED);
        return ResponseEntity.noContent().build();
    }
}
