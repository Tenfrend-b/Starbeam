package bench;

import java.util.List;

/**
 * One kernel runner. The harness tick protocol is:
 *
 * <pre>
 *   for each recorded tick g:
 *       runner.resetTick();
 *       runner.preTick(g);        // work that must happen before this tick's edits (beyond-oxygen's deferred bake)
 *       world.apply(edits);       // shared binary world state (not timed)
 *       runner.onEdits(g, edits); // Starbeam applyChanges / mod dirty notification (timed)
 *       runner.tick(g, edits.size()); // scheduled scan work (timed)
 *       record runner.tickComputeNanos / tickWork / tickCells / verdicts
 * </pre>
 *
 * <p>Setup (initial index build / baseline scan, unrecorded idle alignment ticks)
 * is performed by {@link #setup()}; baseline scenario records the initial work
 * starting from fresh state instead.</p>
 */
abstract class Runner {
    final String engine;
    final Geometry geo;
    final World world;
    boolean baselineMode = false;

    long initNanos = 0;
    long setupNanos = 0;

    // per-tick accumulators
    long tickComputeNanos = 0;
    String tickWork = "idle";
    int tickCells = -1;
    String tickNote = "";

    // per-run counters (reset after setup)
    int rounds = 0;
    int workTicks = 0;

    Runner(String engine, World world) {
        this.engine = engine;
        this.geo = world.geo;
        this.world = world;
    }

    /** Allocate structures; untimed cold-start setup. */
    abstract void init();

    void prepareBaseline() {
        baselineMode = true;
    }

    boolean baselineDone(int ticksRun) {
        return ticksRun >= 1;
    }

    /**
     * Run unrecorded baseline + phase alignment ticks. Returns the number of ticks
     * consumed (so main tick 0 has global index = return value). Must not be called
     * for baseline runs.
     */
    abstract int setup();

    /** Work that runs before a tick's edits are applied. */
    void preTick(int g) {
    }

    /** Called after the shared world has been updated with this tick's edits. */
    void onEdits(int g, List<Edit> edits) {
    }

    /** Scheduled work for this tick, after edits. */
    abstract void tick(int g, int editsThisTick);

    final void resetTick() {
        tickComputeNanos = 0;
        tickWork = "idle";
        tickCells = -1;
        tickNote = "";
    }

    final void addCompute(long nanos) {
        tickComputeNanos += nanos;
    }

    final void resetCounters() {
        rounds = 0;
        workTicks = 0;
    }

    /** Runner's sealed verdict from its most recent completed observation: 1/0, or -1 unknown. */
    abstract int sealed();

    /** Whether the most recent scan/round completed (terminated naturally); 1/0/-1. */
    abstract int completed();

    /** Leak flag if the runner has one; 1/0, or -1 not applicable. */
    abstract int leak();

    /** A-cell count after the tick (Starbeam), else -1. */
    int aCells() {
        return -1;
    }

    /** Active group count after the tick (Starbeam), else -1. */
    int groups() {
        return -1;
    }

    /** Size of the work set of the most recent scan (sealed blocks / visited / filled); -1 n/a. */
    abstract int cells();

    /** Volume cap, or -1 if unlimited / not applicable. */
    abstract int limit();

    /**
     * True once a completed observation of the world state after {@code lastEditTick}
     * exists (global tick index; -1 means no edits in the scenario).
     */
    abstract boolean settled(int lastEditTick);

    abstract String note();

    int scanRounds() {
        return rounds;
    }

    Object engineHandle() {
        return null;
    }
}
