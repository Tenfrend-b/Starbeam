package dev.starbeam.seal.api;

import dev.starbeam.core.block.SealClass;
import dev.starbeam.core.geometry.WorldPos;

import java.util.Objects;

/**
 * One member of a group's B set: an external 6-neighbour of A (not itself in A), with the block
 * type/seal class observed at the snapshot.
 *
 * <p>B deliberately includes PASSABLE and UNKNOWN cells. Records are immutable. A {@link Known}
 * record carries the real block state id and its policy classification; the classification may
 * itself be UNKNOWN if the policy cannot decide yet. {@link Classified} carries a known sealing
 * class but no block-state id (for example a cold archive restored without the optional boundary
 * type sidecar). An {@link Unknown} record is for unloaded positions where even the class is
 * unavailable.</p>
 */
public sealed interface BoundaryCell permits BoundaryCell.Known, BoundaryCell.Classified, BoundaryCell.Unknown {

    WorldPos pos();

    SealClass sealClass();

    /** A boundary cell whose block state is known (its policy class may still be UNKNOWN). */
    record Known(WorldPos pos, int blockStateId, SealClass sealClass) implements BoundaryCell {
        public Known {
            Objects.requireNonNull(pos, "pos");
            pos.requireInSector();
            Objects.requireNonNull(sealClass, "sealClass");
        }
    }

    /** A boundary cell whose sealing class is known but whose block-state id is unavailable. */
    record Classified(WorldPos pos, SealClass sealClass) implements BoundaryCell {
        public Classified {
            Objects.requireNonNull(pos, "pos");
            pos.requireInSector();
            Objects.requireNonNull(sealClass, "sealClass");
            if (sealClass == SealClass.UNKNOWN) {
                throw new IllegalArgumentException("Classified boundary cell must have a known class");
            }
        }
    }

    /** A boundary cell in an unloaded/unknown area. The block type is not known. */
    record Unknown(WorldPos pos) implements BoundaryCell {
        public Unknown {
            Objects.requireNonNull(pos, "pos");
            pos.requireInSector();
        }

        @Override
        public SealClass sealClass() {
            return SealClass.UNKNOWN;
        }
    }
}
