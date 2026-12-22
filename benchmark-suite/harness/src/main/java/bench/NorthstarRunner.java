package bench;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.util.List;

/**
 * Faithful pure-Java port of Northstar-Redux (5c32a58)
 * {@code com.lightning.northstar.world.sealer.ProgressiveBlockSealer}
 * (processSeal L65-185; OxygenTrackingSealer differs only in consumer bookkeeping).
 *
 * <p>Defaults (ServerConfig L51-53/L57): base 128 blocks checked per tick, absolute max 4096
 * checks/tick, check delay 20 ticks after a scan completes, oxygen sealer max sealed blocks
 * {@code 16 * |speed|} = 4096 at RPM 256. One sealer, one {@code SealingMode}; no LargeFan
 * extension sources. Every tick {@code processSeal(level, origin, UP, 4096)} is called from
 * {@code OxygenSealerBlockEntity.tick()} - even when nothing changed ("idle also scans").</p>
 *
 * <p>Whole-block approximation of {@code isAirOccluded}: both face checks collapse to
 * "is the neighbour a BARRIER cell". Source = the air cell above the sealer
 * (origin = source.below(), originDirection = UP).</p>
 *
 * <p>Structure: {@code Long2LongOpenHashMap visited} (parent pointers, default START_MARKER),
 * {@code LongArrayFIFOQueue queue}, {@code LongOpenHashSet sealedBlocks},
 * {@code LongArrayList updatedBlocks/leakPath}. All original bookkeeping (leak path walk,
 * sealedBlocks copy/diff) is included in the timed region.</p>
 */
final class NorthstarRunner extends Runner {
    static final long START_MARKER = Long.MIN_VALUE;
    static final int BASE_CHECK = 128;
    static final int MAX_CHECK = 4096;
    static final int CHECK_DELAY = 20;
    static final int CAP = 4096; // 16 * RPM(256)

    private final Long2LongOpenHashMap visited = new Long2LongOpenHashMap();
    private final LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
    private final LongArrayList leakPath = new LongArrayList();
    private final LongOpenHashSet sealedBlocks = new LongOpenHashSet();
    private final LongArrayList updatedBlocks = new LongArrayList();

    private int checkCooldown; // source field default 0
    private boolean hasLeak;
    private boolean completedOnce;
    private int roundStartTick = -1;
    private int lastCompletedRoundStart = -1;
    private int lastCompletedRoundEnd = -1;
    private int lastCells = -1;
    private int lastQueueLeft = 0;
    private int lastVisited = 0;
    private boolean lastEarlyOut;
    private String lastNote = "";
    private long sourcePacked;

    NorthstarRunner(World world) {
        super("northstar", world);
    }

    @Override
    void init() {
        visited.defaultReturnValue(START_MARKER);
        sourcePacked = Pos.pack(geo.sourceX, geo.sourceY, geo.sourceZ);
        lastNote = "";
    }

    /** Baseline + phase alignment: run unrecorded ticks until the baseline round completes and its
     *  20-tick cooldown has run down to 1, so main tick 0 begins a new scan. */
    @Override
    int setup() {
        int g = 0;
        while (true) {
            resetTick();
            tick(g, 0);
            g++;
            if (completedOnce && queue.isEmpty() && checkCooldown <= 1) {
                break;
            }
            if (g > 500_000) {
                throw new IllegalStateException("northstar setup did not reach a round boundary");
            }
        }
        return g;
    }

    @Override
    boolean baselineDone(int ticksRun) {
        return completedOnce && queue.isEmpty();
    }

    @Override
    void tick(int g, int editsThisTick) {
        long t0 = System.nanoTime();
        boolean did = false;
        String work;
        if (!queue.isEmpty()) {
            updateSeal(g);
            did = true;
            work = "updateSeal";
        } else if (--checkCooldown <= 0) {
            checkCooldown = CHECK_DELAY;
            beginSeal(g);
            did = true;
            work = "beginSeal";
        } else {
            work = "idle_cooldown";
        }
        long ns = System.nanoTime() - t0;
        if (did) {
            addCompute(ns);
            tickWork = work;
            tickCells = lastVisited;
            tickNote = lastNote;
        }
    }

    /** beginSeal: reset visited/queue/bounds, push the source cell (L79-108). */
    private void beginSeal(int g) {
        visited.clear();
        queue.clear();
        leakPath.clear();
        updatedBlocks.clear();
        // origin = source.below(), originDirection = UP => tempPos1 = origin.above() = source.
        // isFaceOccluded(source, DOWN, false): source is passable air => not occluded.
        visited.put(sourcePacked, START_MARKER);
        queue.enqueue(sourcePacked);
        roundStartTick = g;
        lastVisited = 1;
        lastNote = "round started at tick " + g;
    }

    /** updateSeal: up to 128 dequeued cells per tick (L118-182). */
    private void updateSeal(int g) {
        int maximumSealed = Caps.northstar(); // + extraCheckedVolume (no extension sources in this benchmark)
        int maximumChecked = Math.min(BASE_CHECK, MAX_CHECK); // + extraCheckedPerTick (0)

        int checked = 0;
        long lastChecked = 0;
        while (!queue.isEmpty() && checked++ < maximumChecked && visited.size() <= maximumSealed) {
            long parent = queue.dequeueLong();
            int px = Pos.unpackX(parent), py = Pos.unpackY(parent), pz = Pos.unpackZ(parent);
            for (int d = 0; d < 6; d++) {
                int nx = px + DX[d], ny = py + DY[d], nz = pz + DZ[d];
                long packed = Pos.pack(nx, ny, nz);
                if (visited.containsKey(packed)) {
                    continue;
                }
                // isAirOccluded(whole-block approximation): barrier => occluded
                if (world.isBarrierMod(nx, ny, nz)) {
                    continue;
                }
                visited.put(packed, parent);
                if (!sealedBlocks.contains(packed)) {
                    updatedBlocks.add(packed);
                }
                // SealerExtensionSource bookkeeping omitted (no LargeFan in the geometry)
                queue.enqueue(packed);
                lastChecked = packed;
            }
        }
        lastVisited = visited.size();
        lastQueueLeft = queue.size();

        if (!queue.isEmpty() && (visited.size() + queue.size()) < maximumSealed) {
            // continue next tick (source L173-176)
            lastNote = "in progress: visited=" + visited.size() + " queue=" + queue.size()
                    + " (visited+queue < cap " + maximumSealed + ")";
            return;
        }
        boolean earlyOut = !queue.isEmpty() && visited.size() <= maximumSealed;
        onSealComplete(maximumSealed, lastChecked, g, earlyOut);
    }

    /** onSealComplete (L184-220): verdict, leak-path walk, sealedBlocks/updatedBlocks bookkeeping. */
    private void onSealComplete(int maximumSealed, long lastChecked, int g, boolean earlyOut) {
        hasLeak = !queue.isEmpty() || visited.size() > maximumSealed;
        lastEarlyOut = earlyOut;
        lastVisited = visited.size();
        lastQueueLeft = queue.size();
        leakPath.clear();
        if (hasLeak) {
            while (lastChecked != START_MARKER) {
                leakPath.add(lastChecked);
                lastChecked = visited.get(lastChecked);
            }
            updatedBlocks.clear();
            updatedBlocks.addAll(sealedBlocks);
            sealedBlocks.clear();
        } else {
            leakPath.trim();
            LongIterator iterator = sealedBlocks.longIterator();
            while (iterator.hasNext()) {
                long value = iterator.nextLong();
                if (!visited.containsKey(value)) {
                    updatedBlocks.add(value);
                }
            }
            sealedBlocks.clear();
            sealedBlocks.addAll(visited.keySet());
        }
        queue.clear();
        visited.clear();

        lastCells = lastVisited;
        completedOnce = true;
        lastCompletedRoundStart = roundStartTick;
        lastCompletedRoundEnd = g;
        rounds++;
        if (hasLeak) {
            lastNote = "leak: visited=" + lastVisited + " queueLeft=" + lastQueueLeft + " cap=" + maximumSealed
                    + (earlyOut ? " [early-out: queue non-empty and visited+queue>=cap]" : "")
                    + (lastVisited > maximumSealed ? " [visited>cap]" : "");
        } else {
            lastNote = "sealed: visited=" + lastVisited + " <= cap " + maximumSealed
                    + (lastVisited == maximumSealed ? " [exactly at cap]" : "");
        }
    }

    @Override
    int sealed() {
        if (!completedOnce || !queue.isEmpty()) return -1; // in progress: no fresh verdict
        return hasLeak ? 0 : 1;
    }

    @Override
    int completed() {
        return (completedOnce && queue.isEmpty()) ? 1 : 0;
    }

    @Override
    int leak() {
        int s = sealed();
        return s < 0 ? -1 : (s == 1 ? 0 : 1);
    }

    @Override
    int cells() {
        return lastCells;
    }

    @Override
    int limit() {
        return Caps.northstar();
    }

    /** For the cadence probe: cells visited so far in the current/last round. */
    int visitedNow() {
        return lastVisited;
    }

    /** For the cadence probe: global tick at which the current/last round began (-1 before first). */
    int roundStart() {
        return roundStartTick;
    }

    /** For the cadence probe: is a round currently in progress (started, not yet completed)? */
    boolean inProgressRound() {
        return !queue.isEmpty();
    }

    @Override
    boolean settled(int lastEditTick) {
        // a round that STARTED strictly after the last edit tick must have completed
        return completedOnce && queue.isEmpty() && lastCompletedRoundStart > lastEditTick;
    }

    @Override
    String note() {
        return lastNote;
    }

    int lastRoundStart() {
        return lastCompletedRoundStart;
    }

    int lastRoundEnd() {
        return lastCompletedRoundEnd;
    }

    boolean lastEarlyOut() {
        return lastEarlyOut;
    }

    private static final int[] DX = {1, -1, 0, 0, 0, 0};
    private static final int[] DY = {0, 0, 1, -1, 0, 0};
    private static final int[] DZ = {0, 0, 0, 0, 1, -1};
}
