package dev.starbeam.paper.api;

/** Public verdict for a world position. PENDING/UNAVAILABLE never imply SEALED. */
public enum SealVerdict {
    /** Confirmed closed by a fresh published state. */
    SEALED,
    /** Confirmed open/unsafe by a fresh published state (non-A cells are also OPEN with a reason). */
    OPEN,
    /** Current answer is not yet fresh (worker backlog, resync, rebuild); defer or deny gameplay. */
    PENDING,
    /** Out of domain or engine failed/closed; not a safety answer. */
    UNAVAILABLE
}
