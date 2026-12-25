package dev.starbeam.engine.brick;

/**
 * A procedural benchmark structure: a thick-walled hollow cube with (optionally) a one-cell-wide
 * tunnel through its top wall. It is painted into the initial bitmap before indexing starts.
 */
public final class HollowCube implements WorldInitializer {
    private final int side;
    private final int margin;
    private final int wall;
    private final int lo;
    private final int hi;
    private final int inner;
    private final int holeX;
    private final int holeY;
    private final int holeZ;
    private final boolean openHole;

    public HollowCube(int side, int margin, int wall, boolean openHole) {
        if (margin < 0 || wall < 1) {
            throw new IllegalArgumentException("margin must be >= 0 and wall >= 1");
        }
        int last = side - 1 - margin;
        if (last - margin + 1 <= 2 * wall) {
            throw new IllegalArgumentException("Hollow cube does not leave a positive interior");
        }
        this.side = side;
        this.margin = margin;
        this.wall = wall;
        this.lo = margin;
        this.hi = last;
        this.inner = hi - lo + 1 - 2 * wall;
        this.holeX = (lo + hi) / 2;
        this.holeY = (lo + hi) / 2;
        this.holeZ = hi;
        this.openHole = openHole;
    }

    @Override
    public void initialize(SolidBitmap bitmap) {
        if (bitmap.side() != side) {
            throw new IllegalArgumentException("World side does not match generator");
        }
        int interiorLo = lo + wall;
        int interiorHiExclusive = hi + 1 - wall;
        // Top and bottom slabs (full outer footprint).
        bitmap.fillBox(lo, lo, lo, hi + 1, hi + 1, interiorLo);
        bitmap.fillBox(lo, lo, interiorHiExclusive, hi + 1, hi + 1, hi + 1);
        // X walls, between top and bottom slabs.
        bitmap.fillBox(lo, lo, interiorLo, interiorLo, hi + 1, interiorHiExclusive);
        bitmap.fillBox(interiorHiExclusive, lo, interiorLo, hi + 1, hi + 1, interiorHiExclusive);
        // Y walls, between top and bottom slabs and between the X walls.
        bitmap.fillBox(interiorLo, lo, interiorLo, interiorHiExclusive, interiorLo, interiorHiExclusive);
        bitmap.fillBox(interiorLo, interiorHiExclusive, interiorLo, interiorHiExclusive, hi + 1,
                interiorHiExclusive);
        if (openHole) {
            for (int z = interiorHiExclusive; z <= hi; z++) {
                bitmap.set(holeX, holeY, z, false);
            }
        }
    }

    public int side() {
        return side;
    }

    public int margin() {
        return margin;
    }

    public int wall() {
        return wall;
    }

    public int holeX() {
        return holeX;
    }

    public int holeY() {
        return holeY;
    }

    public int holeZ() {
        return holeZ;
    }

    public boolean isOpenHole() {
        return openHole;
    }

    /** Number of cells in the uninstrumented interior cube; excludes the tunnel and shell. */
    public long interiorVolume() {
        return (long) inner * inner * inner;
    }

    /** Air volume of the sealed void after the outermost tunnel block is filled. */
    public long sealedVoidVolumeWithHoleClosed() {
        return interiorVolume() + wall - 1;
    }

    public String describe() {
        return "HollowCube{side=" + side + ", margin=" + margin + ", wall=" + wall
                + ", interiorSide=" + inner + ", interiorVolume=" + interiorVolume()
                + ", hole=(" + holeX + "," + holeY + "," + holeZ + "), openHole=" + openHole + '}';
    }
}
