package io.utm.common.model;

/**
 * Minimum separation between two operational volumes before they are treated
 * as conflicting. Values are the buffers applied when comparing volumes.
 */
public record SeparationMinima(double horizontalM, double verticalM, double temporalS) {

    /** Conservative defaults for small UAS in the simulation. */
    public static final SeparationMinima DEFAULT = new SeparationMinima(50.0, 15.0, 30.0);

    /** Exact overlap only; useful in tests. */
    public static final SeparationMinima NONE = new SeparationMinima(0, 0, 0);

    public SeparationMinima {
        if (horizontalM < 0 || verticalM < 0 || temporalS < 0) {
            throw new IllegalArgumentException("separation minima must be non-negative");
        }
    }
}
