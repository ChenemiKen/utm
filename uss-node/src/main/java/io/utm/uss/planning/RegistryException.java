package io.utm.uss.planning;

/** The discovery service could not be reached or answered unexpectedly. */
public class RegistryException extends RuntimeException {
    public RegistryException(String message, Throwable cause) {
        super(message, cause);
    }

    public RegistryException(String message) {
        super(message);
    }
}
