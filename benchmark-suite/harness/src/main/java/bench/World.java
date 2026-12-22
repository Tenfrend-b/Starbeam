package bench;

/**
 * Shared binary world state for the mod ports / naive runner.
 *
 * <p>Inside the Starbeam domain (region + padding) a cell is BARRIER iff the bitmap
 * says so. For the mod ports the area outside the domain is infinite air, exactly
 * as in their real world: only cells present in the barrier bitmap block a flood.
 * The naive runner instead uses the domain border as a wall (its baseline includes a
 * finite PAD buffer) because an unbounded leak into infinite air would never
 * terminate; see README.</p>
 */
public final class World {
    public final Geometry geo;
    /** Barrier state over the Starbeam domain; baseline = geo.barrier0. */
    public final boolean[] barrier;

    public World(Geometry geo) {
        this.geo = geo;
        this.barrier = geo.barrier0.clone();
    }

    public void apply(Edit e) {
        barrier[geo.idx(e.x, e.y, e.z)] = e.barrier;
    }

    /** Mod world view: outside the domain is passable air, never a barrier. */
    public boolean isBarrierMod(int x, int y, int z) {
        if (!geo.inDomain(x, y, z)) {
            return false;
        }
        return barrier[geo.idx(x, y, z)];
    }

    public boolean isPassableMod(int x, int y, int z) {
        return !isBarrierMod(x, y, z);
    }
}
