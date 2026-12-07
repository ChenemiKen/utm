package io.utm.uss.tactical;

import static io.utm.uss.tactical.Reports.*;
import static org.junit.jupiter.api.Assertions.*;

import io.utm.common.model.Volume4D;
import org.junit.jupiter.api.Test;

class ConformanceMonitorTest {

    private final ConformanceMonitor monitor = new ConformanceMonitor(TacticalSettings.DEFAULT);
    private final Volume4D v = square(0, 0, 150);

    @Test
    void insideTheVolumeConforms() {
        assertTrue(monitor.assess(cruising("a", 75, 75, 75, 10.0, 90.0), v).conforming());
    }

    @Test
    void withinGnssToleranceOfTheEdgeConforms() {
        assertTrue(monitor.assess(cruising("a", 153, 75, 75, 10.0, 90.0), v).conforming());
    }

    @Test
    void outsideTheFootprintDoesNot() {
        var verdict = monitor.assess(cruising("a", 180, 75, 75, 10.0, 90.0), v);
        assertFalse(verdict.conforming());
        assertTrue(verdict.reason().contains("30 m outside"), verdict.reason());
    }

    @Test
    void aboveTheBandDoesNot() {
        assertFalse(monitor.assess(cruising("a", 75, 75, 110, 10.0, 90.0), v).conforming());
    }

    @Test
    void belowTheBandIsAllowedOnlyWhileClimbingOrDescending() {
        var low = cruising("a", 75, 75, 20, 0.0, null);
        assertFalse(monitor.assess(low, v).conforming(), "loitering below the band");
        assertTrue(monitor.assess(withPhase(low, "Airborne", "CLIMB", 3), v).conforming());
        assertTrue(monitor.assess(withPhase(low, "Airborne", "DESCEND", -2), v).conforming());
        // a real PX4 link reports no phase: fall back to vertical speed
        assertTrue(monitor.assess(withPhase(low, "Airborne", "UNKNOWN", -2), v).conforming());
        assertFalse(monitor.assess(withPhase(low, "Airborne", "UNKNOWN", 0), v).conforming());
    }

    @Test
    void airborneAfterTheWindowDoesNotButLandedDoes() {
        var late = at("a", "uss-a", "i", 75, 75, 75, 10.0, 90.0, 0, 11 * 60);
        assertFalse(monitor.assess(late, v).conforming());
        assertTrue(monitor.assess(withPhase(late, "Ground", "LANDED", 0), v).conforming());
    }

    @Test
    void flagsOnlyAfterConsecutiveBadReportsAndClearsWithHysteresis() {
        var out = cruising("a", 200, 75, 75, 10.0, 90.0);
        var in = cruising("a", 75, 75, 75, 10.0, 90.0);
        assertTrue(monitor.observe(out, v).isEmpty());
        assertTrue(monitor.observe(in, v).isEmpty(), "one good report resets the count");
        assertTrue(monitor.observe(out, v).isEmpty());
        assertTrue(monitor.observe(out, v).isEmpty());
        var flagged = monitor.observe(out, v);
        assertTrue(flagged.isPresent() && !flagged.get().nowConforming());
        assertTrue(monitor.observe(out, v).isEmpty(), "flag is raised once");
        assertTrue(monitor.observe(in, v).isEmpty());
        assertTrue(monitor.observe(in, v).isEmpty());
        assertTrue(monitor.observe(in, v).orElseThrow().nowConforming());
    }
}
