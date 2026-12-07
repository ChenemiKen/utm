package io.utm.uss.api;

import io.utm.common.model.OperationalIntent;
import io.utm.uss.integration.HttpSubscriptionDirectory;
import io.utm.uss.subscriptions.NeighbourIntents;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** USS-to-USS side: receives intent notifications for areas this node subscribes to. */
@RestController
public class NotificationController {

    private static final Logger log = LoggerFactory.getLogger(NotificationController.class);

    private final NeighbourIntents neighbours;

    public NotificationController(NeighbourIntents neighbours) {
        this.neighbours = neighbours;
    }

    @PostMapping(HttpSubscriptionDirectory.NOTIFY_PATH)
    public ResponseEntity<Void> notified(@RequestBody OperationalIntent intent) {
        log.info("notification: {}'s intent {} is {} (v{})", intent.ussId(), intent.id(), intent.state(), intent.version());
        neighbours.accept(intent);
        return ResponseEntity.noContent().build();
    }

    /** What this node currently knows about other USSs' operations near its own. */
    @GetMapping("/v1/traffic")
    public List<OperationalIntent> traffic() {
        return neighbours.all();
    }
}
