package dev.starbeam.paper.api;

/** Result returned by a {@link BlockStateOracle}: whether the block at a coordinate is currently dense/barrier or passable. */
public enum BlockClassification {
    PASSABLE,
    BARRIER
}
