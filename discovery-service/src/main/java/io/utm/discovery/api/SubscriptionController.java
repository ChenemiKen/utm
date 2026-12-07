package io.utm.discovery.api;

import io.utm.common.model.Subscription;
import io.utm.common.model.Volume4D;
import io.utm.discovery.config.SeparationProperties;
import io.utm.discovery.repo.SubscriptionRepository;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * F3548-style subscriptions. The discovery service only stores them and answers "who must be told";
 * the USS that changes an intent notifies the subscribers itself, USS to USS.
 */
@RestController
@RequestMapping("/v1/subscriptions")
public class SubscriptionController {

    private final SubscriptionRepository repo;
    private final SeparationProperties separation;

    public SubscriptionController(SubscriptionRepository repo, SeparationProperties separation) {
        this.repo = repo;
        this.separation = separation;
    }

    @PostMapping
    public ResponseEntity<Subscription> create(@RequestBody Subscription request) {
        Subscription created = repo.create(request);
        return ResponseEntity.created(URI.create("/v1/subscriptions/" + created.id())).body(created);
    }

    @GetMapping("/{id}")
    public ResponseEntity<Subscription> get(@PathVariable UUID id) {
        return repo.findById(id).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        return repo.delete(id) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    /** Subscribers to notify about a change to an intent occupying {@code volume}. */
    @PostMapping("/query")
    public List<Subscription> affected(@RequestBody Volume4D volume,
                                       @RequestParam(name = "excludeUss", required = false) String excludeUss) {
        return repo.findAffected(volume, separation.toMinima(), excludeUss);
    }
}
