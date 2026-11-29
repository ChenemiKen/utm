package io.utm.discovery.service;

import java.util.UUID;

public class IntentNotFoundException extends RuntimeException {
    public IntentNotFoundException(UUID id) {
        super("No operational intent with id " + id);
    }
}
