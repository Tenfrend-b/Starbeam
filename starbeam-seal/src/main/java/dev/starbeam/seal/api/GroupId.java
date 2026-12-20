package dev.starbeam.seal.api;

/**
 * Identifier of a seal group within one snapshot.
 *
 * <p>Identifiers are assigned by the engine and are not a stable world identity across revisions:
 * a split creates new groups, a merge keeps one/rebuilds identifiers. Use position queries when
 * crossing revisions. The non-negative numeric form is for diagnostics and future incremental
 * tree indexing; it must not be used as a persistent player-facing ID without an explicit
 * stability policy.</p>
 */
public record GroupId(long value) {

    public GroupId {
        if (value < 0) {
            throw new IllegalArgumentException("group id must be non-negative: " + value);
        }
    }

    @Override
    public String toString() {
        return "g" + value;
    }
}
