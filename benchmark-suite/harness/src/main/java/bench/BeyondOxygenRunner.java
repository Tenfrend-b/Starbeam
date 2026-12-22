package bench;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Faithful pure-Java port of beyond-oxygen (8678f0f) {@code HermeticArea.bake()}
 * (L123-215) as driven by {@code VentBlockEntity.tick()} when the area is dirty.
 *
 * <ul>
 *   <li>any block edit marks the area dirty; the centre vent bakes on its next tick.
 *       In this harness the edit is applied at tick t, and the deferred bake runs in
 *       {@code preTick} of tick t+1 (i.e. the next tick). Baseline bakes at tick 0.</li>
 *   <li>centre vent = our source; {@code blocks.add(centerVent)}; all six neighbours are
 *       seeded (the vent-facing UP side is never treated as hermetic, the others check the
 *       whole-block barrier); then FIFO BFS with {@code ArrayDeque<AirBlockData>} and
 *       {@code HashSet<BlockPos> newBlocks / newBoundary}; {@code LIMIT = max(2048, ventRange)} = 2048.</li>
 *   <li>at the top of each poll: {@code if (newBlocks.size() >= LIMIT)} -> fail. So a room
 *       seals only when its reachable passable set is strictly below 2048 cells.</li>
 *   <li>same-class edits also mark dirty (the harness passes every edit event), which is the
 *       documented difference from GC5 / Ad Astra / Northstar whose periodic scans do not react
 *       to edits and from Starbeam which diffs the barrier class and skips the engine.</li>
 * </ul>
 */
final class BeyondOxygenRunner extends Runner {
    static final int LIMIT = 2048;
    /** Direction.values() order: DOWN, UP, NORTH, SOUTH, WEST, EAST. */
    private static final int[] DX = {0, 0, 0, 0, -1, 1};
    private static final int[] DY = {-1, 1, 0, 0, 0, 0};
    private static final int[] DZ = {0, 0, -1, 1, 0, 0};
    private static final int VENT_FACING = 1; // UP

    private final Set<Pos> blocks = new HashSet<>();
    private final Set<Pos> boundaryBlocks = new HashSet<>();
    private boolean dirty = true;
    private boolean hermetic = false;

    private int lastObservedThrough = -2; // bake at tick g observes the world as of end of tick g-1
    private int lastSealed = -1;
    private int lastCompleted = -1;
    private int lastCells = -1;
    private String lastNote = "";

    BeyondOxygenRunner(World world) {
        super("beyondoxygen", world);
    }

    @Override
    void init() {
    }

    /** One unrecorded baseline tick: preTick(0) bakes the initial dirty area. */
    @Override
    int setup() {
        resetTick();
        preTick(0);
        tick(0, 0);
        return 1;
    }

    @Override
    boolean baselineDone(int ticksRun) {
        return ticksRun >= 1;
    }

    @Override
    void onEdits(int g, List<Edit> edits) {
        if (edits != null && !edits.isEmpty()) {
            // every block change marks the area dirty, including same-class re-typing
            dirty = true;
        }
    }

    @Override
    void preTick(int g) {
        if (dirty) {
            bake(g);
        }
    }

    @Override
    void tick(int g, int editsThisTick) {
        // all work happens in the deferred bake in preTick()
    }

    private boolean bake(int g) {
        long t0 = System.nanoTime();
        dirty = false;
        int limit = Caps.beyond();
        Set<Pos> newBlocks = new HashSet<>();
        Set<Pos> newBoundary = new HashSet<>();
        Pos centerVent = new Pos(geo.sourceX, geo.sourceY, geo.sourceZ);
        blocks.add(centerVent);

        Deque<AirBlockData> queue = new ArrayDeque<>();
        for (int dir = 0; dir < 6; dir++) {
            int nx = centerVent.x + DX[dir], ny = centerVent.y + DY[dir], nz = centerVent.z + DZ[dir];
            Pos neighbor = new Pos(nx, ny, nz);
            if (neighbor.equals(centerVent)) continue;
            // hermeticCheck = dir != ventFacing && isHermetic(level, neighbor, dir.getOpposite())
            boolean hermeticCheck = dir != VENT_FACING && world.isBarrierMod(nx, ny, nz);
            if (!hermeticCheck && !newBlocks.contains(neighbor)) {
                newBlocks.add(neighbor);
                queue.add(new AirBlockData(nx, ny, nz, opposite(dir)));
            } else if (hermeticCheck) {
                newBoundary.add(neighbor);
            }
        }

        boolean failedLimit = false;
        while (!queue.isEmpty()) {
            if (newBlocks.size() >= limit) {
                failedLimit = true;
                break;
            }
            AirBlockData current = queue.poll();
            for (int dir = 0; dir < 6; dir++) {
                if (current.sourceDir == dir) continue; // current.isSource(dir)
                int nx = current.x + DX[dir], ny = current.y + DY[dir], nz = current.z + DZ[dir];
                Pos neighbor = new Pos(nx, ny, nz);
                if (newBlocks.contains(neighbor)) continue;

                // neighborState: no VentBlock in our model; hermeticWall = isHermetic(...)
                boolean hermeticWall = world.isBarrierMod(nx, ny, nz);
                // canFlow = !hermeticWall && (isVent || canFlowTrough(...)); whole-block passable => true
                boolean canFlow = !hermeticWall;
                if (canFlow) {
                    newBlocks.add(neighbor);
                    queue.add(new AirBlockData(nx, ny, nz, opposite(dir)));
                } else if (hermeticWall) {
                    newBoundary.add(neighbor);
                }
            }
        }

        int observedThrough = g - 1;
        long ns = System.nanoTime() - t0;
        if (failedLimit) {
            // source: clearAndNotifyPlayers(); return false
            blocks.clear();
            boundaryBlocks.clear();
            hermetic = false;
            addCompute(ns);
            lastSealed = 0;
            lastCompleted = 0;
            lastCells = newBlocks.size();
            lastObservedThrough = observedThrough;
            lastNote = "bake failed: newBlocks=" + lastCells + " >= LIMIT " + limit + "; hermetic=false";
            tickWork = "bake";
            tickCells = lastCells;
            tickNote = lastNote;
            rounds++;
            return false;
        }

        // queue exhausted: success path (source L201-214)
        boolean newHermetic = queue.isEmpty();
        blocks.clear();
        blocks.addAll(newBlocks);
        boundaryBlocks.clear();
        boundaryBlocks.addAll(newBoundary);
        hermetic = true; // source sets hermetic = true at the end regardless of newHermetic
        addCompute(ns);
        lastSealed = 1;
        lastCompleted = 1;
        lastCells = newBlocks.size();
        lastObservedThrough = observedThrough;
        lastNote = "bake ok: newBlocks=" + lastCells + " (< LIMIT " + limit + "); hermetic=true"
                + (newHermetic ? "" : " [queue not empty?]");
        tickWork = "bake";
        tickCells = lastCells;
        tickNote = lastNote;
        rounds++;
        return true;
    }

    private static int opposite(int dir) {
        return dir ^ 1; // DOWN<->UP, NORTH<->SOUTH, WEST<->EAST
    }

    private static final class AirBlockData {
        final int x, y, z;
        final int sourceDir;

        AirBlockData(int x, int y, int z, int sourceDir) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.sourceDir = sourceDir;
        }

        Pos pos() {
            return new Pos(x, y, z);
        }
    }

    @Override
    int sealed() {
        return lastSealed;
    }

    @Override
    int completed() {
        return lastCompleted;
    }

    @Override
    int leak() {
        return lastSealed < 0 ? -1 : (lastSealed == 1 ? 0 : 1);
    }

    @Override
    int cells() {
        return lastCells;
    }

    @Override
    int limit() {
        return Caps.beyond();
    }

    @Override
    boolean settled(int lastEditTick) {
        return lastObservedThrough >= lastEditTick;
    }

    @Override
    String note() {
        return lastNote;
    }
}
