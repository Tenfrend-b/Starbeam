package dev.starbeam.reference;

import dev.starbeam.core.block.SealClass;
import dev.starbeam.core.column.ColumnResult;
import dev.starbeam.core.column.RayOutcome;
import dev.starbeam.core.geometry.Direction;
import dev.starbeam.core.geometry.WorldPos;
import dev.starbeam.seal.api.BoundaryCell;
import dev.starbeam.seal.api.GroupId;
import dev.starbeam.seal.api.SealGroupView;
import dev.starbeam.seal.api.SealState;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Immutable group view produced by {@link ReferenceWorld}. */
final class ReferenceGroupView implements SealGroupView {

    private final GroupId id;
    private final SealState state;
    private final int cellCount;
    private final WorldPos representative;
    private final List<BoundaryCell> boundary;
    private final int passableBoundaryCount;
    private final int unknownBoundaryCount;
    private final int leakBoundaryCount;

    ReferenceGroupView(ReferenceWorld.GroupData group, ReferenceWorld world) {
        Objects.requireNonNull(group, "group");
        Objects.requireNonNull(world, "world");
        this.id = new GroupId(group.id);
        this.cellCount = group.aCells.size();
        this.representative = group.representative;

        List<BoundaryCell> cells = new ArrayList<>(group.boundary.size());
        int passable = 0;
        int unknown = 0;
        int leaks = 0;
        for (WorldPos pos : group.boundary) {
            if (!world.isKnown(pos)) {
                cells.add(new BoundaryCell.Unknown(pos));
                unknown++;
                continue;
            }
            int stateId = world.blockStateAt(pos);
            SealClass sealClass = Objects.requireNonNull(
                    world.sealPolicy().classify(stateId), "policy returned null");
            cells.add(new BoundaryCell.Known(pos, stateId, sealClass));
            if (sealClass == SealClass.PASSABLE) {
                passable++;
                if (hasMissRay(world.columnAt(pos))) {
                    leaks++;
                }
            } else if (sealClass == SealClass.UNKNOWN) {
                unknown++;
            }
        }
        this.boundary = List.copyOf(cells);
        this.passableBoundaryCount = passable;
        this.unknownBoundaryCount = unknown;
        this.leakBoundaryCount = leaks;
        // OPEN requires a confirmed leak. A PASSABLE boundary cell whose non-HIT rays are only
        // UNKNOWN might become star-closed and join A in another completion, so it is unresolved.
        this.state = leaks > 0 ? SealState.OPEN
                : passable == 0 && unknown == 0 ? SealState.SEALED
                : SealState.UNKNOWN;
    }

    private static boolean hasMissRay(ColumnResult column) {
        for (Direction direction : Direction.all()) {
            if (column.outcome(direction) == RayOutcome.MISS) {
                return true;
            }
        }
        return false;
    }

    @Override
    public GroupId id() {
        return id;
    }

    @Override
    public SealState state() {
        return state;
    }

    @Override
    public int cellCount() {
        return cellCount;
    }

    @Override
    public WorldPos representative() {
        return representative;
    }

    @Override
    public int boundaryCount() {
        return boundary.size();
    }

    @Override
    public int passableBoundaryCount() {
        return passableBoundaryCount;
    }

    @Override
    public int unknownBoundaryCount() {
        return unknownBoundaryCount;
    }

    @Override
    public int leakBoundaryCount() {
        return leakBoundaryCount;
    }

    @Override
    public List<BoundaryCell> boundary() {
        return boundary;
    }

    @Override
    public String toString() {
        return "ReferenceGroupView[id=" + id + ", state=" + state + ", |A|=" + cellCount
                + ", |B|=" + boundary.size() + "]";
    }
}
