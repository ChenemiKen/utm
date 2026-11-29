package io.utm.uss.integration;

import io.utm.uss.config.AirspaceProperties;
import io.utm.uss.planning.AirspaceProvider;
import io.utm.uss.planning.NoFlyZone;
import java.util.List;

/** Serves restricted zones declared in application.yml. A real data source (e.g. OpenAIP) can replace it. */
public class ConfiguredAirspaceProvider implements AirspaceProvider {

    private final List<NoFlyZone> zones;

    public ConfiguredAirspaceProvider(AirspaceProperties props) {
        this.zones = props.toZones();
    }

    @Override
    public List<NoFlyZone> zones() {
        return zones;
    }
}
