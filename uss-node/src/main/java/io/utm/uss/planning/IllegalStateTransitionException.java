package io.utm.uss.planning;

/** A lifecycle change the intent's current state does not allow (e.g. ending a flight never activated). */
public class IllegalStateTransitionException extends RuntimeException {
    public IllegalStateTransitionException(String message) {
        super(message);
    }
}
