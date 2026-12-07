package io.utm.uss.api;

import io.utm.uss.planning.AirspaceProvider;
import io.utm.uss.planning.NoFlyZone;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Restricted zones this node plans against (for the dashboard map). */
@RestController
public class AirspaceController {

    private final AirspaceProvider airspace;

    public AirspaceController(AirspaceProvider airspace) {
        this.airspace = airspace;
    }

    @GetMapping("/v1/airspace/zones")
    public List<NoFlyZone> zones() {
        return airspace.zones();
    }
}
