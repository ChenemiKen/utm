package io.utm.uss.config;

import io.utm.common.geo.Position;
import io.utm.uss.planning.NoFlyZone;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "utm.airspace")
public record AirspaceProperties(List<Zone> zones) {

    public record Zone(String id, String name, List<Position> footprint, double altMinM, double altMaxM) {
        NoFlyZone toZone() {
            return new NoFlyZone(id, name, footprint, altMinM, altMaxM);
        }
    }

    public List<NoFlyZone> toZones() {
        return zones == null ? List.of() : zones.stream().map(Zone::toZone).toList();
    }
}
