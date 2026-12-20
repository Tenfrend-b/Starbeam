package dev.starbeam.paper.api;

/** Public immutable view of one air-seal group. */
public record GroupInfo(
        String regionId,
        int id,
        SealVerdict verdict,
        int size,
        int rootX, int rootY, int rootZ,
        int anchorX, int anchorY, int anchorZ
) {
    public boolean isSealed() {
        return verdict == SealVerdict.SEALED;
    }
}
