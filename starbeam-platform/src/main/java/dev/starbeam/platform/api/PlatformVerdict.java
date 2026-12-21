package dev.starbeam.platform.api;

/**
 * Public verdict for a platform position. PENDING/UNAVAILABLE are lifecycle states, never a cell
 * classification, and never imply SEALED.
 */
public enum PlatformVerdict {
    /** Confirmed closed by a fresh published state (the cell belongs to a sealed air group). */
    SEALED,
    /** Confirmed open/unsafe by a fresh published state (non-A cells are also OPEN with a reason). */
    OPEN,
    /**
     * The current answer is not fresh yet: a baseline rescan is requested/in progress, host
     * notifications are pending, a submitted batch is still being applied, or the runtime worker is
     * backlogged/resyncing. Defer or deny gameplay; treat as "not safe yet".
     */
    PENDING,
    /** Out of domain, not started, closed, or engine failed; not a safety answer. */
    UNAVAILABLE
}
