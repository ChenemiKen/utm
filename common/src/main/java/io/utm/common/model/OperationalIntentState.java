package io.utm.common.model;

/** Lifecycle of an operational intent, following the ASTM F3548-21 state model. */
public enum OperationalIntentState {
    ACCEPTED, ACTIVATED, NONCONFORMING, CONTINGENT, ENDED, CANCELLED;

    /** Active intents reserve airspace and take part in conflict detection. */
    public boolean isActive() {
        return switch (this) {
            case ACCEPTED, ACTIVATED, NONCONFORMING, CONTINGENT -> true;
            case ENDED, CANCELLED -> false;
        };
    }

    public boolean canTransitionTo(OperationalIntentState next) {
        return switch (this) {
            case ACCEPTED -> next == ACTIVATED || next == CANCELLED;
            case ACTIVATED -> next == NONCONFORMING || next == CONTINGENT || next == ENDED;
            case NONCONFORMING -> next == ACTIVATED || next == CONTINGENT || next == ENDED;
            case CONTINGENT -> next == ENDED;
            case ENDED, CANCELLED -> false;
        };
    }
}
