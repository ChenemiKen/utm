package io.utm.uss.tactical;

import java.time.Instant;
import java.util.UUID;

/**
 * Published to Kafka topic utm.commands, keyed by drone id; the drone gateway executes it.
 *
 * @param targetAltM only for CHANGE_ALTITUDE (metres AGL)
 */
public record Command(
        String id,
        Type type,
        String ussId,
        String droneId,
        Double targetAltM,
        String reason,
        String conflictWith,
        Instant issuedAt) {

    public enum Type {
        /** Climb or descend to targetAltM while continuing the mission horizontally. */
        CHANGE_ALTITUDE,
        /** Stop and hover in place. */
        HOLD,
        /** Cancel any manoeuvre: back to planned altitude and mission. */
        RESUME
    }

    static Command of(Type type, String ussId, String droneId, Double alt, String reason, String other, Instant now) {
        return new Command(UUID.randomUUID().toString(), type, ussId, droneId, alt, reason, other, now);
    }
}
