package dev.starbeam.core.column;

/** Three-valued result of one directional Column ray. */
public enum RayOutcome {
    /** A known BARRIER exists somewhere on the ray. */
    HIT,
    /** The entire ray is known PASSABLE (no barrier, no unknown cell). */
    MISS,
    /** No known barrier was found and at least one cell on the ray is UNKNOWN. */
    UNKNOWN
}
