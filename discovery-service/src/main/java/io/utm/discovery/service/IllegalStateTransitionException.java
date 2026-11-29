package io.utm.discovery.service;

import io.utm.common.model.OperationalIntentState;

public class IllegalStateTransitionException extends RuntimeException {
    public IllegalStateTransitionException(OperationalIntentState from, OperationalIntentState to) {
        super("Illegal state transition " + from + " -> " + to);
    }
}
