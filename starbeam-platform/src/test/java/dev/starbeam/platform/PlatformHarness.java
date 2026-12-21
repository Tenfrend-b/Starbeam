package dev.starbeam.platform;

import dev.starbeam.platform.api.PlatformWorld;

/**
 * Shared test fixture for the platform host: an in-memory {@link PlatformWorld} and helpers that
 * build a 7x7x7 hollow barrier box inside a 32^3 all-passable world. The box shell occupies
 * coordinates 2..8 on every axis (any coordinate equal to 2 or 8 is BARRIER); its interior
 * 3..7^3 is 125 passable cells that form exactly one sealed group when intact.
 */
public final class PlatformHarness {
    public static final int BOX_WALL_LOW = 2;
    public static final int BOX_WALL_HIGH = 8;
    public static final int BOX_INTERIOR_MIN = 3;
    public static final int BOX_INTERIOR_MAX = 7;
    public static final int BOX_INTERIOR_CELLS = 125;
    public static final int DEFAULT_SIZE = 32;

    private PlatformHarness() {
    }

    /** Plain in-memory PlatformWorld: all cells passable by default, mutable via setPassable. */
    public static final class FakeWorld implements PlatformWorld {
        private final String name;
        private final int sx;
        private final int sy;
        private final int sz;
        private final boolean[] passable;

        public FakeWorld(String name, int sx, int sy, int sz) {
            if (name == null) {
                throw new IllegalArgumentException("name");
            }
            if (sx < 1 || sy < 1 || sz < 1 || sx > 1024 || sy > 1024 || sz > 1024) {
                throw new IllegalArgumentException("extents out of range");
            }
            this.name = name;
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
            this.passable = new boolean[sx * sy * sz];
            java.util.Arrays.fill(passable, true);
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public int sizeX() {
            return sx;
        }

        @Override
        public int sizeY() {
            return sy;
        }

        @Override
        public int sizeZ() {
            return sz;
        }

        private int index(int x, int y, int z) {
            if (x < 0 || y < 0 || z < 0 || x >= sx || y >= sy || z >= sz) {
                throw new IllegalArgumentException("outside world: " + x + "," + y + "," + z);
            }
            return (y * sz + z) * sx + x;
        }

        @Override
        public boolean isPassable(int x, int y, int z) {
            return passable[index(x, y, z)];
        }

        /** Mutates the world (as a platform adapter would after a real block change). */
        public void setPassable(int x, int y, int z, boolean passableNow) {
            passable[index(x, y, z)] = passableNow;
        }

        public boolean getPassable(int x, int y, int z) {
            return passable[index(x, y, z)];
        }
    }

    /** All-passable cube of the given size. */
    public static FakeWorld passableWorld(String name, int size) {
        return new FakeWorld(name, size, size, size);
    }

    /** 32^3 all-passable world containing the sealed barrier box at 2..8. */
    public static FakeWorld sealedBoxWorld() {
        return sealedBoxWorld("test-world", DEFAULT_SIZE);
    }

    public static FakeWorld sealedBoxWorld(String name, int size) {
        FakeWorld w = passableWorld(name, size);
        buildBoxShell(w);
        return w;
    }

    /** Carves the 7x7x7 barrier shell (coordinates 2..8; wall where any axis is 2 or 8). */
    public static void buildBoxShell(FakeWorld w) {
        for (int y = BOX_WALL_LOW; y <= BOX_WALL_HIGH; y++) {
            for (int z = BOX_WALL_LOW; z <= BOX_WALL_HIGH; z++) {
                for (int x = BOX_WALL_LOW; x <= BOX_WALL_HIGH; x++) {
                    if (x == BOX_WALL_LOW || x == BOX_WALL_HIGH
                            || y == BOX_WALL_LOW || y == BOX_WALL_HIGH
                            || z == BOX_WALL_LOW || z == BOX_WALL_HIGH) {
                        w.setPassable(x, y, z, false);
                    }
                }
            }
        }
    }

    /** Default test config: region "test-region", world display "test-world". */
    public static PlatformConfig.Builder config() {
        return PlatformConfig.builder().regionId("test-region").worldName("test-world");
    }

    public static PlatformHost startedHost(FakeWorld w) {
        PlatformHost host = new PlatformHost(w, config().build());
        host.start();
        return host;
    }

    /** Candidate wall cell on the +X face used by tests to open/close the box. */
    public static final int[] DOOR = {8, 5, 5};
}
