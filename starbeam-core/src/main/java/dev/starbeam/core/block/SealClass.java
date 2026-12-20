package dev.starbeam.core.block;

/**
 * How a block cell participates in airtightness.
 *
 * <p>This is deliberately not "air vs non-air": water, open doors, vegetation, glass, slabs and
 * server-specific blocks require an explicit policy. See docs/00 D-12 and docs/07 Q-04.</p>
 */
public enum SealClass {
    /** Blocks gas / completes a seal boundary. */
    BARRIER,
    /** Air-like cell that may be part of A. */
    PASSABLE,
    /** Not loaded, not synced, or policy cannot classify it yet. Never silently treated as air. */
    UNKNOWN;

    public boolean isKnown() {
        return this != UNKNOWN;
    }
}
