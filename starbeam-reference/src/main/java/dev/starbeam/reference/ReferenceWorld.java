package dev.starbeam.reference;

import dev.starbeam.core.block.SealClass;
import dev.starbeam.core.block.SealPolicy;
import dev.starbeam.core.column.ColumnMask;
import dev.starbeam.core.column.ColumnResult;
import dev.starbeam.core.column.RaySegment;
import dev.starbeam.core.column.RaySegments;
import dev.starbeam.core.geometry.Direction;
import dev.starbeam.core.geometry.WorldPos;
import dev.starbeam.core.map.BlockStateView;
import dev.starbeam.core.map.StarMap;
import dev.starbeam.core.map.StarMapSnapshot;
import dev.starbeam.core.version.Revision;
import dev.starbeam.seal.api.SealGroupView;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;

/**
 * Brute-force, executable specification of the Starbeam semantics on a small cubic window.
 *
 * <p><b>This is NOT the production 1024^3 engine.</b> It scans every cell and every ray with
 * ordinary Java data structures. Its purpose is to serve as an independent oracle for unit tests,
 * small counterexamples and differential testing of the future paged/star-map implementation.
 * It is practical up to roughly 64^3 cells; keep test worlds small.</p>
 *
 * <p>The reference window is {@code [0,size)^3} with an open boundary, exactly like one sector
 * restricted to a sub-window. All cells start as known air (state id 0). A cell can be set to an
 * arbitrary non-negative block state id or marked unknown; the open boundary and the tri-state
 * Column rules are modelled literally.</p>
 *
 * <p>Default policy: state 0 is PASSABLE, every other state is BARRIER. Custom policies can be
 * supplied for tests that need non-barrier non-air blocks.</p>
 */
public final class ReferenceWorld implements StarMapSnapshot, BlockStateView {

    /** Default air state id. */
    public static final int AIR = 0;
    /** Default barrier state id. */
    public static final int STONE = 1;

    private final int size;
    private final int[] states;
    private final boolean[] known;
    private final SealPolicy policy;

    private Revision revision = Revision.ZERO;

    public ReferenceWorld(int size) {
        this(size, defaultPolicy());
    }

    public ReferenceWorld(int size, SealPolicy policy) {
        if (size <= 0 || size > 128) {
            throw new IllegalArgumentException("reference window size must be in [1, 128]: " + size);
        }
        this.size = size;
        this.states = new int[size * size * size];
        this.known = new boolean[size * size * size];
        Arrays.fill(this.known, true); // all cells start known air
        this.policy = Objects.requireNonNull(policy, "policy");
    }

    public static SealPolicy defaultPolicy() {
        return stateId -> stateId == AIR ? SealClass.PASSABLE : SealClass.BARRIER;
    }

    public int size() {
        return size;
    }

    @Override
    public Revision revision() {
        return revision;
    }

    @Override
    public SealPolicy sealPolicy() {
        return policy;
    }

    @Override
    public SealClass sealClassAt(WorldPos pos) {
        int index = requireIndex(pos);
        if (!known[index]) {
            return SealClass.UNKNOWN;
        }
        return Objects.requireNonNull(policy.classify(states[index]), "policy returned null");
    }

    // ---------------------------------------------------------------------
    // Small-world editing (oracle setup only; not a production writer API)
    // ---------------------------------------------------------------------

    /** Sets a known block state, advancing the reference revision if anything changed. */
    public void setState(WorldPos pos, int stateId) {
        int index = requireIndex(pos);
        if (stateId < 0) {
            throw new IllegalArgumentException("state id must be non-negative: " + stateId);
        }
        if (!known[index] || states[index] != stateId) {
            states[index] = stateId;
            known[index] = true;
            revision = revision.next();
        }
    }

    /** Convenience: set a default barrier block. */
    public void setBarrier(WorldPos pos) {
        setState(pos, STONE);
    }

    /** Convenience: set default air. */
    public void setAir(WorldPos pos) {
        setState(pos, AIR);
    }

    /** Marks a cell unknown; it is no longer usable as air or barrier. */
    public void setUnknown(WorldPos pos) {
        int index = requireIndex(pos);
        if (known[index]) {
            known[index] = false;
            revision = revision.next();
        }
    }

    // ---------------------------------------------------------------------
    // StarMap / BlockView / ColumnOracle
    // ---------------------------------------------------------------------

    @Override
    public boolean isKnown(WorldPos pos) {
        return known[requireIndex(pos)];
    }

    @Override
    public int blockStateAt(WorldPos pos) {
        int index = requireIndex(pos);
        if (!known[index]) {
            throw new IllegalStateException("block state is UNKNOWN at " + pos);
        }
        return states[index];
    }

    @Override
    public ColumnResult columnAt(WorldPos pos) {
        requireIndex(pos);
        int hitBits = 0;
        int unknownBits = 0;
        for (Direction direction : Direction.all()) {
            boolean hit = false;
            boolean unknown = false;
            int x = pos.x() + direction.dx;
            int y = pos.y() + direction.dy;
            int z = pos.z() + direction.dz;
            while (inside(x, y, z)) {
                int index = index(x, y, z);
                if (known[index]) {
                    if (policy.classify(states[index]) == SealClass.BARRIER) {
                        hit = true;
                        break;
                    }
                } else {
                    // A known barrier farther along still proves HIT; keep scanning.
                    unknown = true;
                }
                x += direction.dx;
                y += direction.dy;
                z += direction.dz;
            }
            if (hit) {
                hitBits |= direction.bit();
            } else if (unknown) {
                unknownBits |= direction.bit();
            }
        }
        return new ColumnResult(new ColumnMask(hitBits), new ColumnMask(unknownBits));
    }

    @Override
    public OptionalInt nearestBarrierDistance(WorldPos origin, Direction direction) {
        requireIndex(origin);
        Objects.requireNonNull(direction, "direction");
        int x = origin.x() + direction.dx;
        int y = origin.y() + direction.dy;
        int z = origin.z() + direction.dz;
        int distance = 1;
        while (inside(x, y, z)) {
            int index = index(x, y, z);
            if (known[index] && policy.classify(states[index]) == SealClass.BARRIER) {
                return OptionalInt.of(distance);
            }
            x += direction.dx;
            y += direction.dy;
            z += direction.dz;
            distance++;
        }
        return OptionalInt.empty();
    }

    @Override
    public RaySegments raySegments(WorldPos origin) {
        requireIndex(origin);
        List<RaySegment> segments = new ArrayList<>(Direction.COUNT);
        for (Direction direction : Direction.all()) {
            int coordinate = origin.coordinate(direction.axis);
            int rayLength = direction.positive
                    ? (size - 1 - coordinate)
                    : coordinate;
            OptionalInt distance = nearestBarrierDistance(origin, direction);
            int length;
            boolean endsAtBarrier;
            if (distance.isPresent()) {
                length = distance.getAsInt() - 1;
                endsAtBarrier = true;
            } else {
                length = rayLength;
                endsAtBarrier = false;
            }
            segments.add(new RaySegment(direction, origin.offset(direction), length, rayLength,
                    endsAtBarrier));
        }
        return new RaySegments(segments);
    }

    /**
     * True iff the centre is known PASSABLE and all six rays are known HITs.
     * This is the definition of A membership in a partially known world.
     */
    public boolean isStarClosed(WorldPos pos) {
        requireIndex(pos);
        if (sealClassAt(pos) != SealClass.PASSABLE) {
            return false;
        }
        return columnAt(pos).allSixHit();
    }

    // ---------------------------------------------------------------------
    // Oracle snapshot
    // ---------------------------------------------------------------------

    /**
     * Computes A, all 6-connected groups, B, and group verdicts from scratch at the current
     * revision. The returned snapshot is immutable and does not change if the world is edited
     * later.
     */
    public ReferenceSealSnapshot snapshot() {
        final int cellCount = size * size * size;
        final boolean[] inA = new boolean[cellCount];
        final List<WorldPos> aCells = new ArrayList<>();

        for (int y = 0; y < size; y++) {
            for (int z = 0; z < size; z++) {
                for (int x = 0; x < size; x++) {
                    WorldPos pos = WorldPos.of(x, y, z);
                    if (isStarClosed(pos)) {
                        int index = index(x, y, z);
                        inA[index] = true;
                        aCells.add(pos);
                    }
                }
            }
        }

        final int[] groupOf = new int[cellCount];
        Arrays.fill(groupOf, -1);
        final List<GroupData> groups = new ArrayList<>();

        for (WorldPos seed : aCells) {
            if (groupOf[index(seed.x(), seed.y(), seed.z())] >= 0) {
                continue;
            }
            GroupData group = new GroupData(groups.size() + 1, seed);
            ArrayDeque<WorldPos> queue = new ArrayDeque<>();
            groupOf[index(seed.x(), seed.y(), seed.z())] = group.id;
            queue.add(seed);
            group.aCells.add(seed);

            while (!queue.isEmpty()) {
                WorldPos current = queue.removeFirst();
                for (Direction direction : Direction.all()) {
                    WorldPos next = current.offset(direction);
                    if (!inside(next.x(), next.y(), next.z())) {
                        continue;
                    }
                    int nextIndex = index(next.x(), next.y(), next.z());
                    if (inA[nextIndex] && groupOf[nextIndex] < 0) {
                        groupOf[nextIndex] = group.id;
                        group.aCells.add(next);
                        queue.addLast(next);
                    }
                }
            }
            groups.add(group);
        }

        // Rebuild B for each group: all in-window 6-neighbours not in that same A.
        // (Distinct groups cannot be adjacent by construction; this literal definition is still
        // safer and matches docs/01.)
        for (GroupData group : groups) {
            Set<WorldPos> boundary = new LinkedHashSet<>();
            for (WorldPos a : group.aCells) {
                for (Direction direction : Direction.all()) {
                    WorldPos q = a.offset(direction);
                    if (!inside(q.x(), q.y(), q.z())) {
                        continue;
                    }
                    if (!inA[index(q.x(), q.y(), q.z())]) {
                        boundary.add(q);
                    }
                }
            }
            group.boundary.addAll(boundary);
        }

        List<SealGroupView> views = new ArrayList<>(groups.size());
        Map<WorldPos, SealGroupView> groupAt = new HashMap<>();
        for (GroupData group : groups) {
            ReferenceGroupView view = new ReferenceGroupView(group, this);
            views.add(view);
            for (WorldPos aCell : group.aCells) {
                groupAt.put(aCell, view);
            }
        }
        return new ReferenceSealSnapshot(revision, List.copyOf(views), groupAt);
    }

    // ---------------------------------------------------------------------
    // Internals
    // ---------------------------------------------------------------------

    static final class GroupData {
        final int id;
        final WorldPos representative;
        final List<WorldPos> aCells = new ArrayList<>();
        final List<WorldPos> boundary = new ArrayList<>();

        GroupData(int id, WorldPos representative) {
            this.id = id;
            this.representative = representative;
        }
    }

    boolean inside(int x, int y, int z) {
        return x >= 0 && y >= 0 && z >= 0 && x < size && y < size && z < size;
    }

    private int requireIndex(WorldPos pos) {
        Objects.requireNonNull(pos, "pos");
        if (!inside(pos.x(), pos.y(), pos.z())) {
            throw new IllegalArgumentException(
                    "position " + pos + " is outside the reference window [0," + size + ")^3");
        }
        return index(pos.x(), pos.y(), pos.z());
    }

    private int index(int x, int y, int z) {
        return x + size * (z + size * y);
    }
}
