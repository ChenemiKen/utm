package io.utm.uss.planning;

import io.utm.common.geo.PlanarPolygon;
import io.utm.common.geo.Position;
import io.utm.common.model.Volume4D;
import java.util.List;

/** A permanently restricted region (no time dimension): footprint plus altitude band. */
public record NoFlyZone(String id, String name, List<Position> footprint, double altMinM, double altMaxM) {

    public NoFlyZone {
        if (footprint == null || footprint.size() < 3) {
            throw new IllegalArgumentException("zone " + id + " needs at least 3 vertices");
        }
        footprint = List.copyOf(footprint);
    }

    public boolean intersects(Volume4D volume) {
        if (volume.altMinM() > altMaxM || volume.altMaxM() < altMinM) {
            return false;
        }
        Position origin = footprint.get(0);
        return PlanarPolygon.project(origin, footprint)
                .intersects(PlanarPolygon.project(origin, volume.footprint()));
    }
}
