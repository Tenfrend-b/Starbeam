package bench;

import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Faithful pure-Java port of Ad-Astra (45abf0e) {@code FloodFill3D.run(...)} as used by
 * {@code OxygenDistributorBlockEntity#tickOxygen}:
 *
 * <ul>
 *   <li>every 100 ticks (MachineConfig.distributionRefreshRate), starting from the cell above
 *       the distributor (our source);</li>
 *   <li>six-neighbour FIFO BFS with {@code LongLinkedOpenHashSet} positions and
 *       {@code LongArrayFIFOQueue} (fastutil), initial capacities = limit (6000);</li>
 *   <li>{@code while (!queue.isEmpty() && positions.size() < limit)}: reaching the limit stops
 *       the scan. The long set is then boxed into a {@code LinkedHashSet<BlockPos>} (timed, as
 *       in the original run() method);</li>
 *   <li>the algorithm has <b>no sealed verdict</b>: it just distributes oxygen to whatever was
 *       reachable (even an open/leaking region). We therefore report {@code sealed=0} always and
 *       expose {@code completed} = "BFS exhausted its queue before hitting the 6000 limit".</li>
 * </ul>
 */
final class AdAstraRunner extends Runner {
    static final int LIMIT = 6000;
    static final int REFRESH_PERIOD = 100;

    private int lastCompleted = -1;
    private int lastCells = -1;
    private int lastScanTick = -1;
    private String lastNote = "";

    AdAstraRunner(World world) {
        super("adastra", world);
    }

    @Override
    void init() {
    }

    @Override
    int setup() {
        // baseline scan at global tick 0, then idle ticks through global tick 99 so that main
        // tick 0 is global tick 100 (time % 100 == 0).
        for (int g = 0; g < 100; g++) {
            resetTick();
            tick(g, 0);
        }
        return 100;
    }

    @Override
    boolean baselineDone(int ticksRun) {
        return ticksRun >= 1;
    }

    @Override
    void tick(int g, int editsThisTick) {
        if (g % REFRESH_PERIOD != 0) return;
        int limit = Caps.adastra();
        long t0 = System.nanoTime();

        LongLinkedOpenHashSet positions = new LongLinkedOpenHashSet(limit);
        LongArrayFIFOQueue queue = new LongArrayFIFOQueue(limit);
        queue.enqueue(Pos.pack(geo.sourceX, geo.sourceY, geo.sourceZ));

        while (!queue.isEmpty() && positions.size() < limit) {
            long packedPos = queue.dequeueLong();
            if (positions.contains(packedPos)) continue;
            positions.add(packedPos);

            int x = Pos.unpackX(packedPos);
            int y = Pos.unpackY(packedPos);
            int z = Pos.unpackZ(packedPos);
            for (int d = 0; d < 6; d++) {
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                // TEST_FULL_SEAL: passable air => true => enqueue; whole-block barrier => false
                if (world.isBarrierMod(nx, ny, nz)) continue;
                queue.enqueue(Pos.pack(nx, ny, nz));
            }
        }
        boolean completed = queue.isEmpty();
        int filled = positions.size();

        // Boxing conversion at the end of FloodFill3D.run (retainOrder=true -> LinkedHashSet<BlockPos>).
        Set<Pos> result = new LinkedHashSet<>(positions.size());
        for (long p : positions) {
            result.add(Pos.of(p));
        }

        long ns = System.nanoTime() - t0;
        addCompute(ns);
        lastCompleted = completed ? 1 : 0;
        lastCells = result.size();
        lastScanTick = g;
        lastNote = completed
                ? "queue exhausted; filled=" + lastCells + " (< limit " + limit + "); no sealed verdict"
                : "limit " + limit + " reached; scan truncated; no sealed verdict";
        tickWork = "scan";
        tickCells = lastCells;
        tickNote = lastNote;
        rounds++;
    }

    @Override
    int sealed() {
        return 0; // Ad Astra does not return a sealed boolean; never report limit-truncated scans as sealed
    }

    @Override
    int completed() {
        return lastCompleted;
    }

    @Override
    int leak() {
        return -1; // no leak verdict in this algorithm
    }

    @Override
    int cells() {
        return lastCells;
    }

    @Override
    int limit() {
        return Caps.adastra();
    }

    @Override
    boolean settled(int lastEditTick) {
        return lastScanTick >= lastEditTick;
    }

    @Override
    String note() {
        return lastNote;
    }

    private static final int[] DX = {1, -1, 0, 0, 0, 0};
    private static final int[] DY = {0, 0, 1, -1, 0, 0};
    private static final int[] DZ = {0, 0, 0, 0, 1, -1};
}
