package dev.starbeam.paper.api;

/**
 * Public immutable view of one air-seal group. Starbeam 1.1 is tree-free: a group is identified
 * by its region-local id and member set; there is no root or anchor cell to report.
 */
public record GroupInfo(
        String regionId,
        int id,
        SealVerdict verdict,
        int size
) {
    public boolean isSealed() {
        return verdict == SealVerdict.SEALED;
    }
}
