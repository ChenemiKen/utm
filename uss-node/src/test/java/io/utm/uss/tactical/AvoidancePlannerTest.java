package io.utm.uss.tactical;

import static io.utm.uss.tactical.Reports.*;
import static org.junit.jupiter.api.Assertions.*;

import io.utm.common.model.TelemetryReport;
import io.utm.common.model.Volume4D;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class AvoidancePlannerTest {

    private static final TacticalSettings S = TacticalSettings.DEFAULT;
    private final Volume4D v = square(-500, -500, 1000);

    private static TelemetryReport drone(String id, String uss, String intent, double east, double h, Double track, double t) {
        return at(id, uss, intent, east, 0, h, track == null ? 0 : 10.0, track, 0, t);
    }

    private Optional<Command> decide(AvoidancePlanner p, TelemetryReport own, TelemetryReport other) {
        var enc = ConflictDetector.assess(own, other, S.minima(), S.lookaheadS(), S.maxReportAgeS()).stream().toList();
        return p.decide(own.ussId(), own, v, enc, Instant.now());
    }

    @Test
    void exactlyOneOfTwoManagedDronesYieldsAndItIsTheLowerId() {
        var a = drone("drone-01", "uss-a", "i-a", 0, 75, 90.0, 0);
        var b = drone("drone-02", "uss-b", "i-b", 400, 75, 270.0, 0);
        var cmdA = decide(new AvoidancePlanner(S), a, b);
        var cmdB = decide(new AvoidancePlanner(S), b, a);
        assertTrue(cmdA.isPresent(), "lower id yields");
        assertTrue(cmdB.isEmpty(), "higher id keeps right of way");
        assertEquals(Command.Type.CHANGE_ALTITUDE, cmdA.get().type());
        assertEquals(97.0, cmdA.get().targetAltM(), 1e-9); // band top minus margin: 22 m above the other
    }

    @Test
    void rightOfWayDroneActsAfterGraceIfTheOtherDidNot() {
        var p = new AvoidancePlanner(S);
        for (int t = 0; t < 5; t++) { // other side never moves (its USS has failed)
            var b = drone("drone-02", "uss-b", "i-b", 400 - 20 * t, 75, 270.0, t);
            var a = drone("drone-01", "uss-a", "i-a", 10 * t, 75, 90.0, t);
            assertTrue(decide(p, b, a).isEmpty(), "still within grace at t=" + t);
        }
        var b = drone("drone-02", "uss-b", "i-b", 300, 75, 270.0, 5);
        var a = drone("drone-01", "uss-a", "i-a", 50, 75, 90.0, 5);
        var cmd = decide(p, b, a).orElseThrow();
        assertEquals(53.0, cmd.targetAltM(), 1e-9, "escalating drone goes down on a tie, opposite to the yielder");
        assertTrue(cmd.reason().contains("grace period"));
    }

    @Test
    void aNonconformingDroneYieldsEvenWithTheHigherId() {
        var own = drone("drone-02", "uss-b", "i-b", 0, 75, 90.0, 0);
        var other = drone("drone-01", "uss-a", "i-a", 400, 75, 270.0, 0);
        var enc = ConflictDetector.assess(own, other, S.minima(), S.lookaheadS(), S.maxReportAgeS()).stream().toList();
        var cmd = new AvoidancePlanner(S).decide("uss-b", own, true, id -> false, v, enc, Instant.now()).orElseThrow();
        assertTrue(cmd.reason().contains("nonconforming"));
        assertEquals(53.0, cmd.targetAltM(), 1e-9, "on a tie it goes the opposite way to an id-based yielder");
    }

    @Test
    void keepsRightOfWayOverADroneAnnouncedNonconformingEvenWithTheLowerId() {
        var own = drone("drone-01", "uss-a", "i-a", 0, 75, 90.0, 0);
        var other = drone("drone-02", "uss-b", "i-b", 400, 75, 270.0, 0);
        var enc = ConflictDetector.assess(own, other, S.minima(), S.lookaheadS(), S.maxReportAgeS()).stream().toList();
        var p = new AvoidancePlanner(S);
        assertTrue(p.decide("uss-a", own, false, "i-b"::equals, v, enc, Instant.now()).isEmpty());
        // ...but still escalates if the nonconforming drone's USS does nothing
        var own5 = drone("drone-01", "uss-a", "i-a", 50, 75, 90.0, 5);
        var other5 = drone("drone-02", "uss-b", "i-b", 300, 75, 270.0, 5);
        var enc5 = ConflictDetector.assess(own5, other5, S.minima(), S.lookaheadS(), S.maxReportAgeS()).stream().toList();
        assertTrue(p.decide("uss-a", own5, false, "i-b"::equals, v, enc5, Instant.now()).isPresent());
    }

    @Test
    void unmanagedTrafficIsAlwaysGivenWay() {
        var own = drone("drone-01", "uss-a", "i-a", 0, 75, 90.0, 0);
        var intruder = drone("drone-00", "none", null, 400, 75, 270.0, 0); // lower id, but unmanaged
        var cmd = decide(new AvoidancePlanner(S), own, intruder).orElseThrow();
        assertTrue(cmd.reason().contains("unmanaged"));
    }

    @Test
    void holdsWhenItsOwnBandCannotGiveVerticalSeparation() {
        var narrow = new Volume4D(v.footprint(), 50, 60, v.timeStart(), v.timeEnd());
        var own = drone("drone-01", "uss-a", "i-a", 0, 55, 90.0, 0);
        var other = drone("drone-02", "uss-b", "i-b", 300, 55, 270.0, 0);
        var enc = ConflictDetector.assess(own, other, S.minima(), S.lookaheadS(), S.maxReportAgeS()).stream().toList();
        var cmd = new AvoidancePlanner(S).decide("uss-a", own, narrow, enc, Instant.now()).orElseThrow();
        assertEquals(Command.Type.HOLD, cmd.type());
    }

    @Test
    void resumesOnlyAfterTheEncounterIsBehindForTheClearPeriod() {
        var p = new AvoidancePlanner(S);
        assertTrue(decide(p, drone("drone-01", "uss-a", "i-a", 0, 75, 90.0, 0),
                drone("drone-02", "uss-b", "i-b", 400, 75, 270.0, 0)).isPresent());
        // still converging but now vertically separated (we climbed): no new command, no resume
        assertTrue(decide(p, drone("drone-01", "uss-a", "i-a", 100, 97, 90.0, 10),
                drone("drone-02", "uss-b", "i-b", 200, 75, 270.0, 10)).isEmpty());
        // passed each other: diverging from t=20; clear period of 3 s starts then
        assertTrue(decide(p, drone("drone-01", "uss-a", "i-a", 200, 97, 90.0, 20),
                drone("drone-02", "uss-b", "i-b", 100, 75, 270.0, 20)).isEmpty());
        assertTrue(decide(p, drone("drone-01", "uss-a", "i-a", 220, 97, 90.0, 22),
                drone("drone-02", "uss-b", "i-b", 80, 75, 270.0, 22)).isEmpty());
        var resume = decide(p, drone("drone-01", "uss-a", "i-a", 230, 97, 90.0, 23),
                drone("drone-02", "uss-b", "i-b", 70, 75, 270.0, 23)).orElseThrow();
        assertEquals(Command.Type.RESUME, resume.type());
        assertFalse(p.manoeuvring("drone-01"));
    }

    @Test
    void doesNotResumeWhileTheOtherIsStillApproachingEvenIfFarAway() {
        // Regression: the first live head-on run resumed at 381 m because "far away" counted as behind.
        var p = new AvoidancePlanner(S);
        assertTrue(decide(p, drone("drone-01", "uss-a", "i-a", 0, 75, 90.0, 0),
                drone("intruder", "none", null, 400, 75, 270.0, 0)).isPresent());
        for (int t = 1; t <= 10; t++) { // we are climbing away, so no conflict is predicted, but it still closes
            var own = at("drone-01", "uss-a", "i-a", 10 * t, 0, 75 + 3 * t, 10.0, 90.0, 3.0, t);
            var other = drone("intruder", "none", null, 400 - 10 * t, 75, 270.0, t);
            assertTrue(decide(p, own, other).isEmpty(), "no RESUME while converging, t=" + t);
        }
        assertTrue(p.manoeuvring("drone-01"));
    }

    @Test
    void aNonconformingDroneDoesNotResumeUntilItConformsAgain() {
        // Regression from the live deviate run: the strayed drone kept dropping back to traffic level.
        var p = new AvoidancePlanner(S);
        Optional<Command> first = p.decide("uss-a", drone("drone-01", "uss-a", "i-a", 0, 75, 90.0, 0), true,
                id -> false, v, ConflictDetector.assess(drone("drone-01", "uss-a", "i-a", 0, 75, 90.0, 0),
                        drone("drone-02", "uss-b", "i-b", 400, 75, 270.0, 0), S.minima(), S.lookaheadS(),
                        S.maxReportAgeS()).stream().toList(), Instant.now());
        assertTrue(first.isPresent());
        for (int t = 10; t <= 20; t++) { // other has passed and is diverging, but we are still out of place
            var own = drone("drone-01", "uss-a", "i-a", 0, 97, null, t);
            var other = drone("drone-02", "uss-b", "i-b", -100 - 10 * t, 75, 270.0, t);
            var enc = ConflictDetector.assess(own, other, S.minima(), S.lookaheadS(), S.maxReportAgeS()).stream().toList();
            assertTrue(p.decide("uss-a", own, true, id -> false, v, enc, Instant.now()).isEmpty(), "t=" + t);
        }
        // conforming again: the normal clear period applies, then RESUME
        Optional<Command> resume = Optional.empty();
        for (int t = 21; t <= 25 && resume.isEmpty(); t++) {
            var own = drone("drone-01", "uss-a", "i-a", 0, 97, null, t);
            var other = drone("drone-02", "uss-b", "i-b", -100 - 10 * t, 75, 270.0, t);
            var enc = ConflictDetector.assess(own, other, S.minima(), S.lookaheadS(), S.maxReportAgeS()).stream().toList();
            resume = p.decide("uss-a", own, false, id -> false, v, enc, Instant.now());
        }
        assertEquals(Command.Type.RESUME, resume.orElseThrow().type());
    }

    @Test
    void noThreatNoCommand() {
        var own = drone("drone-01", "uss-a", "i-a", 0, 75, 90.0, 0);
        var enc = List.<ConflictDetector.Encounter>of();
        assertTrue(new AvoidancePlanner(S).decide("uss-a", own, v, enc, Instant.now()).isEmpty());
        assertTrue(decide(new AvoidancePlanner(S), own, drone("drone-02", "uss-b", "i-b", 0, 30, null, 0)).isEmpty());
    }
}
