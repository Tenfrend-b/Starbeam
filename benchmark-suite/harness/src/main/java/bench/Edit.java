package bench;

/**
 * One block edit in the kernel model.
 *
 * <p>{@code barrier} is the target binary class (true = BARRIER, false = PASSABLE).
 * {@code sameClass} marks a hypothetical PASSABLE->PASSABLE or BARRIER->BARRIER
 * re-typing edit: the binary barrier bitmap does not change, but the edit event
 * still exists (beyond-oxygen marks dirty, naive rescans, Starbeam skips the engine).</p>
 */
public final class Edit {
    public final int x;
    public final int y;
    public final int z;
    public final boolean barrier;
    public final boolean sameClass;

    public Edit(int x, int y, int z, boolean barrier, boolean sameClass) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.barrier = barrier;
        this.sameClass = sameClass;
    }

    public static Edit toggleTo(int x, int y, int z, boolean barrier) {
        return new Edit(x, y, z, barrier, false);
    }

    public static Edit sameClass(int x, int y, int z, boolean barrier) {
        return new Edit(x, y, z, barrier, true);
    }
}
