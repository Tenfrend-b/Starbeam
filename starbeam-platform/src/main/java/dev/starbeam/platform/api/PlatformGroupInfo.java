package dev.starbeam.platform.api;

/**
 * Immutable view of one live air-seal group on a platform host. Starbeam 1.1 is tree-free: a group
 * is identified by its host-local id and member set; there is no root/anchor coordinate.
 *
 * <p>{@code verdict} is always SEALED or OPEN for groups returned by
 * {@link StarbeamPlatformAPI#groups()}; the list is empty while the host is not fresh (quiescent
 * with no pending work), so a stale SEALED verdict never escapes through the diagnostics API.</p>
 */
public record PlatformGroupInfo(
        String regionId,
        int id,
        PlatformVerdict verdict,
        int size
) {
    public boolean isSealed() {
        return verdict == PlatformVerdict.SEALED;
    }
}
