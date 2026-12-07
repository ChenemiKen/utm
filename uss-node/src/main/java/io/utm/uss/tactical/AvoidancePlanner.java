package io.utm.uss.tactical;

import io.utm.common.model.TelemetryReport;
import io.utm.common.model.Volume4D;
import io.utm.uss.tactical.ConflictDetector.Encounter;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Decentralised avoidance. Every USS runs this for its own drones only and never commands another
 * USS's drone, so both sides of an encounter must reach compatible decisions without talking:
 *
 * <ol>
 *   <li>A drone its own USS has flagged <b>NONCONFORMING</b> always yields: it is the one out of place.</li>
 *   <li>Conversely a drone keeps right of way over one whose USS has announced (through a subscription
 *       notification) that it is NONCONFORMING, whatever the ids.</li>
 *   <li><b>Unmanaged traffic</b> (no operational intent) is always given way to.</li>
 *   <li>Between managed drones, the one with the <b>lower drone id yields</b>. Both USSs see the same
 *       two ids, so exactly one of them acts.</li>
 *   <li><b>Escalation:</b> if the conflict is still predicted after {@code yieldGraceS}, the
 *       right-of-way drone acts as well. This covers a yielding USS that has failed or is partitioned
 *       from the telemetry stream, and a yielding manoeuvre too slow for the warning time available.</li>
 * </ol>
 *
 * <p>The manoeuvre is a vertical offset to the edge of the drone's own altitude band farthest from the
 * other drone, so the drone stays conformant with its own intent. If that cannot give vertical
 * separation, it holds position instead. Once the encounter is behind it (diverging or far away) for
 * {@code resumeClearS}, the drone resumes its plan. Grace and clear periods are measured in report time
 * (sim time), so they scale with the simulation.
 */
public class AvoidancePlanner {

    private static final class Manoeuvre {
        final String with;
        Instant clearSince;

        Manoeuvre(String with) {
            this.with = with;
        }
    }

    private final TacticalSettings s;
    private final Map<String, Manoeuvre> active = new HashMap<>();
    private final Map<String, Instant> firstThreat = new HashMap<>();

    public AvoidancePlanner(TacticalSettings settings) {
        this.s = settings;
    }

    public Optional<Command> decide(String ussId, TelemetryReport own, Volume4D volume, List<Encounter> encounters,
                                    Instant wallNow) {
        return decide(ussId, own, false, id -> false, volume, encounters, wallNow);
    }

    /** @param ownNonconforming this USS has flagged its own drone as outside its intent */
    public Optional<Command> decide(String ussId, TelemetryReport own, boolean ownNonconforming,
                                    Predicate<String> otherNonconforming, Volume4D volume,
                                    List<Encounter> encounters, Instant wallNow) {
        Instant t = own.timestamp();
        List<Encounter> threats = encounters.stream()
                .filter(Encounter::predicted)
                .sorted(Comparator.comparingDouble(Encounter::timeToLossS))
                .toList();

        Manoeuvre m = active.get(own.droneId());
        if (m != null) {
            Encounter e = encounters.stream().filter(x -> x.other().droneId().equals(m.with)).findFirst().orElse(null);
            // Only a diverging (or departed) drone is behind us. Distance alone is not enough: an approaching
            // drone that is still far away would re-trigger the conflict as soon as we descended again.
            boolean behind = e == null || e.rangeRateMs() > 0;
            // A nonconforming drone keeps its avoidance altitude until it is back in its own volume: it is
            // out of place, so returning to the traffic's level would just re-create the conflict.
            if (threats.isEmpty() && behind && !ownNonconforming) {
                if (m.clearSince == null) {
                    m.clearSince = t;
                } else if (seconds(m.clearSince, t) >= s.resumeClearS()) {
                    active.remove(own.droneId());
                    firstThreat.keySet().removeIf(k -> k.startsWith(own.droneId() + "|"));
                    return Optional.of(Command.of(Command.Type.RESUME, ussId, own.droneId(), null,
                            "encounter with " + m.with + " resolved", m.with, wallNow));
                }
            } else {
                m.clearSince = null;
            }
            return Optional.empty();
        }

        if (threats.isEmpty()) {
            firstThreat.keySet().removeIf(k -> k.startsWith(own.droneId() + "|"));
            return Optional.empty();
        }

        Encounter threat = threats.get(0);
        TelemetryReport other = threat.other();
        Instant first = firstThreat.computeIfAbsent(own.droneId() + "|" + other.droneId(), k -> t);
        boolean lowerId = own.droneId().compareTo(other.droneId()) < 0;
        boolean escalated = seconds(first, t) >= s.yieldGraceS();
        boolean otherFlagged = other.managed() && otherNonconforming.test(other.intentId());
        boolean rightOfWay = other.managed() && !ownNonconforming && (otherFlagged || !lowerId);
        if (rightOfWay && !escalated) {
            return Optional.empty(); // expect the other USS to move its drone
        }

        String why = String.format("%s with %s in %.0f s (now %.0f m horizontal, %.0f m vertical)%s",
                threat.lossNow() ? "loss of separation" : "predicted loss of separation",
                other.droneId(), threat.timeToLossS(), threat.horizontalM(), threat.verticalM(),
                ownNonconforming ? "; own drone is nonconforming"
                        : !other.managed() ? "; unmanaged traffic"
                        : escalated ? "; conflict persisted past the yield grace period"
                        : "; lower id yields");
        active.put(own.droneId(), new Manoeuvre(other.droneId()));

        double up = volume.altMaxM() - s.altMarginM(), down = volume.altMinM() + s.altMarginM();
        double dUp = Math.abs(up - other.heightAglM()), dDown = Math.abs(down - other.heightAglM());
        // On a tie the yielding (lower-id) drone goes up and an escalating one goes down, so they never pick the same.
        double target = dUp > dDown || (dUp == dDown && lowerId) ? up : down;
        if (Math.abs(target - other.heightAglM()) >= s.alertMinima().verticalM()) {
            return Optional.of(Command.of(Command.Type.CHANGE_ALTITUDE, ussId, own.droneId(), target, why,
                    other.droneId(), wallNow));
        }
        return Optional.of(Command.of(Command.Type.HOLD, ussId, own.droneId(), null, why, other.droneId(), wallNow));
    }

    public boolean manoeuvring(String droneId) {
        return active.containsKey(droneId);
    }

    public void forget(String droneId) {
        active.remove(droneId);
        firstThreat.keySet().removeIf(k -> k.startsWith(droneId + "|"));
    }

    private static double seconds(Instant a, Instant b) {
        return Duration.between(a, b).toMillis() / 1000.0;
    }
}
