package io.utm.uss.tactical;

import static io.utm.uss.tactical.Reports.*;
import static org.junit.jupiter.api.Assertions.*;

import io.utm.common.model.SeparationMinima;
import io.utm.common.model.TelemetryReport;
import io.utm.uss.tactical.ConflictDetector.Encounter;
import org.junit.jupiter.api.Test;

class ConflictDetectorTest {

    private static final SeparationMinima M = new SeparationMinima(50, 15, 0);

    private static Encounter assess(TelemetryReport own, TelemetryReport other) {
        return ConflictDetector.assess(own, other, M, 30, 3).orElseThrow();
    }

    @Test
    void headOnAtSameAltitudePredictsLossAtTheRightTime() {
        // 400 m apart closing at 20 m/s: distance hits 50 m after (400-50)/20 = 17.5 s
        var e = assess(cruising("a", 0, 0, 75, 10.0, 90.0), cruising("b", 400, 0, 75, 10.0, 270.0));
        assertTrue(e.predicted());
        assertFalse(e.lossNow());
        assertEquals(17.5, e.timeToLossS(), 0.05);
        assertEquals(400, e.horizontalM(), 0.5);
        assertTrue(e.rangeRateMs() < 0);
    }

    @Test
    void sameTrackButVerticallySeparatedIsNoConflict() {
        var e = assess(cruising("a", 0, 0, 60, 10.0, 90.0), cruising("b", 400, 0, 90, 10.0, 270.0));
        assertFalse(e.predicted());
    }

    @Test
    void parallelTracksBeyondMinimaAreNoConflict() {
        var e = assess(cruising("a", 0, 0, 75, 10.0, 90.0), cruising("b", 0, 60, 75, 10.0, 90.0));
        assertFalse(e.predicted());
    }

    @Test
    void alreadyTooCloseIsLossNow() {
        var e = assess(cruising("a", 0, 0, 75, 0.0, null), cruising("b", 30, 0, 80, 0.0, null));
        assertTrue(e.lossNow());
    }

    @Test
    void conflictBeyondLookaheadIsNotPredicted() {
        // 1500 m apart closing at 20 m/s: loss after ~72 s, outside the 30 s window
        var e = assess(cruising("a", 0, 0, 75, 10.0, 90.0), cruising("b", 1500, 0, 75, 10.0, 270.0));
        assertFalse(e.predicted());
    }

    @Test
    void climbingIntoAnotherDronesLevelIsPredicted() {
        // b hovers 40 m above, a directly below climbing at 3 m/s: within 15 m after (40-15)/3 = 8.3 s
        var own = at("a", "uss-a", "i", 0, 0, 35, 0.0, null, 3.0, 0);
        var e = assess(own, cruising("b", 10, 0, 75, 0.0, null));
        assertEquals(25.0 / 3, e.timeToLossS(), 0.05);
    }

    @Test
    void alertingVolumeWarnsEarlierButLossIsJudgedAgainstTheMinima() {
        var own = cruising("a", 0, 0, 75, 10.0, 90.0);
        var other = cruising("b", 400, 0, 75, 10.0, 270.0);
        var alert = new SeparationMinima(75, 20, 0);
        var e = ConflictDetector.assess(own, other, M, alert, 30, 3).orElseThrow();
        assertEquals((400 - 75) / 20.0, e.timeToLossS(), 0.05); // 1.25 s earlier than against 50 m
        var near = ConflictDetector.assess(own, cruising("b", 60, 0, 75, 0.0, null), M, alert, 30, 3).orElseThrow();
        assertEquals(0.0, near.timeToLossS(), "inside the alerting volume now");
        assertFalse(near.lossNow(), "but 60 m is not a loss of the 50 m minimum");
    }

    @Test
    void staleNeighbourIsIgnored() {
        var own = at("a", "uss-a", "i", 0, 0, 75, 10.0, 90.0, 0, 10);
        var old = at("b", "uss-b", "j", 100, 0, 75, 10.0, 270.0, 0, 5);
        assertTrue(ConflictDetector.assess(own, old, M, 30, 3).isEmpty());
    }

    @Test
    void neighbourIsExtrapolatedToOwnReportTime() {
        // b reported 1 s earlier at 120 m flying toward us at 10 m/s: now it is at 110 m
        var own = at("a", "uss-a", "i", 0, 0, 75, 0.0, null, 0, 1);
        var b = at("b", "uss-b", "j", 120, 0, 75, 10.0, 270.0, 0, 0);
        assertEquals(110, assess(own, b).horizontalM(), 0.5);
    }
}
