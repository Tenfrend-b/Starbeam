package dev.starbeam.platform.api;

/** Result returned by a {@link BlockStateOracle}: whether a coordinate is currently BARRIER (non-passable) or PASSABLE. */
public enum BlockClassification {
    PASSABLE,
    BARRIER
}
