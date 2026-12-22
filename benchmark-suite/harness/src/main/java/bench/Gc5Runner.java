package bench;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Faithful pure-Java port of TeamGalacticraft/Galacticraft 5 (b9f02c4)
 * {@code dev.galacticraft.mod.machine.SealerManager#updateSealedBlocks}
 * (single energetic, oxygenated, unblocked sealer; one sealer = no space merging).
 *
 * <p>Every 20 ticks: from the cell above the sealer (= source) run a plain FIFO BFS.
 * {@code blocksToSeal} is a {@code HashSet<Pos>} and the queue is an
 * {@code ArrayDeque<Pos>}; every sealed cell enqueues all six neighbours
 * unconditionally (including walls and duplicates), exactly like the source.
 * A cell is added when it is passable (the whole-block model of the
 * SEALABLE / full-collision checks). After adding a cell, if
 * {@code blocksToSeal.size() > 1 * 1024} the flood stops; the space only counts
 * as sealed when the queue is empty ({@code willSealSucceed()}).</p>
 */
final class Gc5Runner extends Runner {
    static final int MAX_SEALER_VOLUME = 1024;
    static final int SEAL_CHECK_PERIOD = 20;

    private int lastSealed = -1;
    private int lastCompleted = -1;
    private int lastCells = -1;
    private int lastScanTick = -1;
    private String lastNote = "";
    private boolean lastBudgetHit = false;

    Gc5Runner(World world) {
        super("gc5", world);
    }

    @Override
    void init() {
        // nothing to allocate up-front; the source allocates its SpaceToSeal per scan
    }

    @Override
    int setup() {
        // baseline scan at global tick 0, then idle ticks up to global tick 19 so that
        // main tick 0 is global tick 20 (a scan tick: 20 % 20 == 0).
        for (int g = 0; g < 20; g++) {
            resetTick();
            tick(g, 0);
        }
        return 20;
    }

    @Override
    boolean baselineDone(int ticksRun) {
        return ticksRun >= 1;
    }

    @Override
    void tick(int g, int editsThisTick) {
        if (g % SEAL_CHECK_PERIOD != 0) return;
        int cap = Caps.gc5();
        long t0 = System.nanoTime();

        // SpaceToSeal(sealer): sealer sits below the source, queue starts at sealer.above() = source.
        Set<Pos> blocksToSeal = new HashSet<>();
        Deque<Pos> floodFillQueue = new ArrayDeque<>();
        floodFillQueue.addFirst(new Pos(geo.sourceX, geo.sourceY, geo.sourceZ));
        boolean budgetHit = false;
        while (!floodFillQueue.isEmpty()) {
            Pos pos = floodFillQueue.pollFirst();
            if (blocksToSeal.contains(pos)) continue;
            // blockState check: full-collision non-UNSEALABLE block => barrier in the whole-block model
            if (world.isBarrierMod(pos.x, pos.y, pos.z)) continue;

            blocksToSeal.add(pos);
            // for (Direction direction : Direction.values()) floodFillQueue.add(pos.relative(direction));
            floodFillQueue.addLast(new Pos(pos.x + 1, pos.y, pos.z));
            floodFillQueue.addLast(new Pos(pos.x - 1, pos.y, pos.z));
            floodFillQueue.addLast(new Pos(pos.x, pos.y + 1, pos.z));
            floodFillQueue.addLast(new Pos(pos.x, pos.y - 1, pos.z));
            floodFillQueue.addLast(new Pos(pos.x, pos.y, pos.z + 1));
            floodFillQueue.addLast(new Pos(pos.x, pos.y, pos.z - 1));

            // if (spaceToSeal.blocksToSeal.size() > spaceToSeal.sealers.size() * MAX_SEALER_VOLUME) break;
            if (blocksToSeal.size() > cap) {
                budgetHit = true;
                break;
            }
        }
        boolean willSealSucceed = floodFillQueue.isEmpty();

        long ns = System.nanoTime() - t0;
        addCompute(ns);
        lastSealed = willSealSucceed ? 1 : 0;
        lastCompleted = willSealSucceed ? 1 : 0;
        lastBudgetHit = budgetHit;
        lastCells = blocksToSeal.size();
        lastScanTick = g;
        lastNote = willSealSucceed
                ? "sealed: blocks=" + lastCells + " <= cap " + cap
                : "not sealed: blocks=" + lastCells + " > cap " + cap + "; queue non-empty";
        tickWork = "scan";
        tickCells = lastCells;
        tickNote = lastNote;
        rounds++;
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
        return Caps.gc5();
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
