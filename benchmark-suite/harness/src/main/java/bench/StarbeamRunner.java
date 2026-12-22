package bench;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.SealEngine.BatchResult;
import dev.starbeam.engine.SealEngine.EngineChange;

import java.util.ArrayList;
import java.util.List;

/**
 * Real Starbeam 1.0 engine (starbeam-core-1.0.jar + starbeam-engine-1.0.jar).
 *
 * <ul>
 *   <li>init: build {@link BinaryStarMap} from the geometry bitmap, then {@code new SealEngine(map)}. Untimed.</li>
 *   <li>baseline: tick 0 runs {@code rebuildIndexFromMap()} (timed).</li>
 *   <li>edits: {@code applyChanges(batch)} timed (one call per tick batch).</li>
 *   <li>same-class edits: the harness diff sees no BARRIER/PASSABLE change, so the engine is not called
 *       (compute = 0) - this is the "skip engine" semantics required for batch_same_class.</li>
 *   <li>queries ({@code groupOf/isOpen/aCount/activeGroups}) and {@code verify()} are outside compute.</li>
 * </ul>
 */
final class StarbeamRunner extends Runner {
    private BinaryStarMap map;
    private SealEngine engine;
    private long srcPacked;
    private boolean rebuilt;
    private String lastNote = "";
    private int lastSealed = -1;

    StarbeamRunner(World world) {
        super("starbeam", world);
    }

    @Override
    void init() {
        long t0 = System.nanoTime();
        map = new BinaryStarMap(geo.sx, geo.sy, geo.sz);
        map.resetAllPassable();
        boolean[] b = geo.barrier0;
        final int sx = geo.sx, sz = geo.sz;
        for (int i = 0; i < b.length; i++) {
            if (!b[i]) continue;
            int x = i % sx;
            int t = i / sx;
            int z = t % sz;
            int y = t / sz;
            map.setBarrier(x, y, z, true);
        }
        engine = new SealEngine(map);
        srcPacked = BinaryStarMap.pack(geo.sourceX, geo.sourceY, geo.sourceZ);
        initNanos = System.nanoTime() - t0;
    }

    @Override
    int setup() {
        long t0 = System.nanoTime();
        engine.rebuildIndexFromMap();
        setupNanos = System.nanoTime() - t0;
        rebuilt = true;
        lastNote = "baseline index built (unrecorded setup)";
        lastSealed = -1;
        return 0;
    }

    @Override
    void onEdits(int g, List<Edit> edits) {
        if (edits.isEmpty()) return;
        boolean anyChange = false;
        for (Edit e : edits) {
            if (!e.sameClass) {
                anyChange = true;
                break;
            }
        }
        if (!anyChange) {
            tickWork = "skip_same_class";
            tickNote = "diff: barrier class unchanged; engine not called";
            lastNote = tickNote;
            return;
        }
        List<EngineChange> ch = new ArrayList<>(edits.size());
        for (Edit e : edits) {
            ch.add(new EngineChange(e.x, e.y, e.z, e.barrier));
        }
        long t0 = System.nanoTime();
        BatchResult r = engine.applyChanges(ch);
        long ns = System.nanoTime() - t0;
        addCompute(ns);
        tickWork = "applyChanges";
        tickCells = r.addedA + r.removedA;
        tickNote = "toggles=" + r.actualToggles + " +A=" + r.addedA + " -A=" + r.removedA
                + " groups=" + r.groupsAfter + " fallback=" + r.fallbackUsed;
        if (r.fallbackUsed) {
            tickNote += " fallbackReason=" + r.fallbackReason;
        }
        lastNote = tickNote;
        rounds++;
    }

    @Override
    void tick(int g, int editsThisTick) {
        if (baselineMode && g == 0 && !rebuilt) {
            long t0 = System.nanoTime();
            engine.rebuildIndexFromMap();
            long ns = System.nanoTime() - t0;
            addCompute(ns);
            rebuilt = true;
            rounds++;
            tickWork = "rebuildIndexFromMap";
            tickCells = engine.aCount();
            tickNote = "A=" + engine.aCount() + " groups=" + engine.activeGroups();
            lastNote = tickNote;
            lastSealed = -1;
        }
    }

    @Override
    int sealed() {
        int grp = engine.groupOf(srcPacked);
        int s;
        if (grp < 0) {
            s = 0; // the source cell is PASSABLE but not star-closed => exposed to open vacuum
        } else {
            s = engine.isOpen(grp) ? 0 : 1;
        }
        lastSealed = s;
        return s;
    }

    @Override
    int completed() {
        return 1;
    }

    @Override
    int leak() {
        return sealed() == 1 ? 0 : 1;
    }

    @Override
    int aCells() {
        return engine.aCount();
    }

    @Override
    int groups() {
        return engine.activeGroups();
    }

    @Override
    int cells() {
        return tickCells >= 0 ? tickCells : engine.aCount();
    }

    @Override
    int limit() {
        return -1;
    }

    @Override
    boolean settled(int lastEditTick) {
        return true; // edits are applied synchronously in the same tick
    }

    @Override
    String note() {
        return lastNote;
    }

    @Override
    Object engineHandle() {
        return engine;
    }

    BinaryStarMap mapHandle() {
        return map;
    }
}
