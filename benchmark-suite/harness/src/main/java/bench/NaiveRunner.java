package bench;

import java.util.Arrays;
import java.util.List;

/**
 * Self-written "most naive flood" reference (not a mod port): every tick that carries at
 * least one edit, re-flood the whole room from the source with no volume cap; plus one
 * scan on initial construction (baseline).
 *
 * <p>Compact fixed arrays: a padded byte grid (1-cell border wall), a generation-free
 * {@code boolean[] visited} cleared with {@code Arrays.fill} on every scan, and an
 * {@code int[]} ring/FIFO queue. Coordinates are pre-padded so six neighbour probes are
 * index arithmetic ({@code i +/- 1, +/- px, +/- px*pz}).</p>
 *
 * <p>Infinite external air would make an unbounded flood non-terminating after a leak, so
 * the naive runner is bounded by the same padded domain as Starbeam (region + PAD ring,
 * rounded up to 16); the domain border acts as a wall. A scan is {@code sealed} iff every
 * visited cell lies in the original interior set: reaching a former skin cell or the PAD
 * ring means the room leaked (and the scan then explores the finite PAD ring to exhaustion).
 * The full PAD ring is explored before the queue empties, so leaked runs cost more than
 * sealed ones. This is the only bounded interpretation of "no cap".</p>
 */
final class NaiveRunner extends Runner {
    private final int px, py, pz;
    private final byte[] blocked; // 1 = wall/border (barrier in the current world state)
    private final byte[] zone;    // 1 = original interior cell
    private final boolean[] visited;
    private final int[] queue;
    private final int[] DX = {1, -1, 0, 0, 0, 0};
    private final int[] DY = {0, 0, 1, -1, 0, 0};
    private final int[] DZ = {0, 0, 0, 0, 1, -1};
    private final int strideZ, strideY, srcPad;
    private final int baseX, baseY, baseZ;

    private int lastScanTick = -1;
    private int lastSealed = -1;
    private int lastCells = -1;
    private String lastNote = "";

    NaiveRunner(World world) {
        super("naive", world);
        this.px = geo.sx + 2;
        this.py = geo.sy + 2;
        this.pz = geo.sz + 2;
        this.strideZ = px;
        this.strideY = px * pz;
        int total = px * py * pz;
        this.blocked = new byte[total];
        this.zone = new byte[total];
        this.visited = new boolean[total];
        this.queue = new int[total];
        this.baseX = 1;
        this.baseY = 1;
        this.baseZ = 1;
        Arrays.fill(blocked, (byte) 1); // border = wall
        for (int i = 0; i < geo.interior.length; i++) {
            if (!geo.interior[i]) continue;
            int pi = padIdx(geo.px(i), geo.py(i), geo.pz(i));
            zone[pi] = 1;
        }
        for (int i = 0; i < geo.barrier0.length; i++) {
            if (!geo.barrier0[i]) continue;
            int pi = padIdx(geo.px(i), geo.py(i), geo.pz(i));
            blocked[pi] = 1;
        }
        // passable interior cells were filled with 1 by Arrays.fill; clear them now
        for (int i = 0; i < geo.interior.length; i++) {
            if (geo.interior[i] && !geo.barrier0[i]) {
                int pi = padIdx(geo.px(i), geo.py(i), geo.pz(i));
                blocked[pi] = 0;
            }
        }
        this.srcPad = padIdx(geo.sourceX, geo.sourceY, geo.sourceZ);
    }

    private int padIdx(int x, int y, int z) {
        return (y + baseY) * strideY + (z + baseZ) * strideZ + (x + baseX);
    }

    @Override
    void init() {
    }

    @Override
    int setup() {
        resetTick();
        tick(0, 0); // initial full scan (baseline), unrecorded
        return 1;
    }

    @Override
    boolean baselineDone(int ticksRun) {
        return ticksRun >= 1;
    }

    @Override
    void onEdits(int g, List<Edit> edits) {
        for (Edit e : edits) {
            blocked[padIdx(e.x, e.y, e.z)] = e.barrier ? (byte) 1 : (byte) 0;
        }
    }

    @Override
    void tick(int g, int editsThisTick) {
        if (editsThisTick > 0 || (g == 0 && lastScanTick < 0)) {
            scan(g);
        }
    }

    private void scan(int g) {
        long t0 = System.nanoTime();
        Arrays.fill(visited, false);
        int head = 0, tail = 0;
        visited[srcPad] = true;
        queue[tail++] = srcPad;
        boolean leaked = false;
        int count = 0;
        while (head < tail) {
            int cur = queue[head++];
            count++;
            if (zone[cur] != 1) leaked = true;
            // 6 neighbours (padded grid, border cells are blocked)
            int n = cur + 1;
            if (!visited[n] && blocked[n] == 0) { visited[n] = true; queue[tail++] = n; }
            n = cur - 1;
            if (!visited[n] && blocked[n] == 0) { visited[n] = true; queue[tail++] = n; }
            n = cur + strideZ;
            if (!visited[n] && blocked[n] == 0) { visited[n] = true; queue[tail++] = n; }
            n = cur - strideZ;
            if (!visited[n] && blocked[n] == 0) { visited[n] = true; queue[tail++] = n; }
            n = cur + strideY;
            if (!visited[n] && blocked[n] == 0) { visited[n] = true; queue[tail++] = n; }
            n = cur - strideY;
            if (!visited[n] && blocked[n] == 0) { visited[n] = true; queue[tail++] = n; }
        }
        long ns = System.nanoTime() - t0;
        addCompute(ns);
        lastScanTick = g;
        lastSealed = leaked ? 0 : 1;
        lastCells = count;
        lastNote = leaked
                ? "leak: visited=" + count + " cells incl. outside original interior / PAD ring"
                : "sealed: visited=" + count + " cells, all inside original interior";
        tickWork = "scan";
        tickCells = count;
        tickNote = lastNote;
        rounds++;
    }

    @Override
    int sealed() {
        return lastSealed;
    }

    @Override
    int completed() {
        return lastScanTick >= 0 ? 1 : -1;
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
        return -1;
    }

    @Override
    boolean settled(int lastEditTick) {
        return lastScanTick >= lastEditTick;
    }

    @Override
    String note() {
        return lastNote;
    }
}
