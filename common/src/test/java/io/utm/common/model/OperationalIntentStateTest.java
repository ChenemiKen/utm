package io.utm.common.model;

import static io.utm.common.model.OperationalIntentState.*;
import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class OperationalIntentStateTest {

    @Test
    void validTransitions() {
        assertTrue(ACCEPTED.canTransitionTo(ACTIVATED));
        assertTrue(ACCEPTED.canTransitionTo(CANCELLED));
        assertTrue(ACTIVATED.canTransitionTo(NONCONFORMING));
        assertTrue(NONCONFORMING.canTransitionTo(ACTIVATED));
        assertTrue(CONTINGENT.canTransitionTo(ENDED));
    }

    @Test
    void invalidTransitions() {
        assertFalse(ACCEPTED.canTransitionTo(ENDED));
        assertFalse(ACTIVATED.canTransitionTo(CANCELLED));
        assertFalse(CONTINGENT.canTransitionTo(ACTIVATED));
    }

    @Test
    void terminalStatesGoNowhere() {
        for (OperationalIntentState next : values()) {
            assertFalse(ENDED.canTransitionTo(next));
            assertFalse(CANCELLED.canTransitionTo(next));
        }
    }

    @Test
    void onlyLiveStatesAreActive() {
        assertTrue(ACCEPTED.isActive());
        assertTrue(CONTINGENT.isActive());
        assertFalse(ENDED.isActive());
        assertFalse(CANCELLED.isActive());
    }
}
