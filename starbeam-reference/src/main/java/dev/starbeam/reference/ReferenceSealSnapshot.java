package dev.starbeam.reference;

import dev.starbeam.core.geometry.WorldPos;
import dev.starbeam.core.version.Revision;
import dev.starbeam.seal.api.SealGroupView;
import dev.starbeam.seal.api.SealSnapshot;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Immutable seal snapshot produced by the brute-force reference oracle.
 *
 * <p>This is a complete, synchronous recomputation: it never contains PENDING groups. It can
 * contain UNKNOWN groups when boundary cells are unloaded, and OPEN/SEALED groups otherwise.</p>
 */
public final class ReferenceSealSnapshot implements SealSnapshot {

    private final Revision revision;
    private final List<SealGroupView> groups;
    private final Map<WorldPos, SealGroupView> groupAt;

    ReferenceSealSnapshot(Revision revision, List<SealGroupView> groups,
                          Map<WorldPos, SealGroupView> groupAt) {
        this.revision = Objects.requireNonNull(revision, "revision");
        this.groups = List.copyOf(Objects.requireNonNull(groups, "groups"));
        this.groupAt = Map.copyOf(Objects.requireNonNull(groupAt, "groupAt"));
    }

    @Override
    public Revision revision() {
        return revision;
    }

    @Override
    public List<SealGroupView> groups() {
        return groups;
    }

    @Override
    public Optional<SealGroupView> groupAt(WorldPos pos) {
        Objects.requireNonNull(pos, "pos");
        if (!pos.isInSector()) {
            throw new IllegalArgumentException("position outside 1024^3 sector: " + pos);
        }
        return Optional.ofNullable(groupAt.get(pos));
    }
}
