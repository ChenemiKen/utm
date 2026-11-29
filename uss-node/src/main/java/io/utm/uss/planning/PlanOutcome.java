package io.utm.uss.planning;

import io.utm.common.model.OperationalIntent;
import io.utm.common.model.Volume4D;
import java.util.List;

/**
 * Result of strategic deconfliction. {@code notes} explains the decision (or warns about it),
 * {@code intent} is set only for ACCEPTED, {@code suggestion} only for ALTERNATIVE_OFFERED, and
 * {@code conflicts} for either conflict outcome.
 */
public record PlanOutcome(
        PlanStatus status,
        List<String> notes,
        OperationalIntent intent,
        Volume4D suggestion,
        List<OperationalIntent> conflicts) {

    public PlanOutcome {
        notes = List.copyOf(notes);
        conflicts = List.copyOf(conflicts);
    }

    static PlanOutcome accepted(OperationalIntent intent, List<String> notes) {
        return new PlanOutcome(PlanStatus.ACCEPTED, notes, intent, null, List.of());
    }

    static PlanOutcome rejected(PlanStatus status, List<String> notes) {
        return new PlanOutcome(status, notes, null, null, List.of());
    }

    static PlanOutcome alternative(Volume4D suggestion, List<OperationalIntent> conflicts, List<String> notes) {
        return new PlanOutcome(PlanStatus.ALTERNATIVE_OFFERED, notes, null, suggestion, conflicts);
    }

    static PlanOutcome conflict(List<OperationalIntent> conflicts, List<String> notes) {
        return new PlanOutcome(PlanStatus.REJECTED_CONFLICT, notes, null, null, conflicts);
    }
}
