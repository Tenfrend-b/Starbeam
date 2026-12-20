package dev.starbeam.core.change;

/**
 * Coarse provenance of a committed block-change batch, for diagnostics and workload accounting.
 * It has no effect on sealing semantics.
 */
public enum ChangeOrigin {
    PLAYER,
    ENTITY,
    EXPLOSION,
    PISTON,
    FLUID,
    COMMAND,
    WORLDGEN,
    BULK_EDIT,
    MAINTENANCE,
    OTHER
}
