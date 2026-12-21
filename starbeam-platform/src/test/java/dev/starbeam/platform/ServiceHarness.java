package dev.starbeam.platform;

import dev.starbeam.platform.api.BlockKinds;
import dev.starbeam.platform.api.PlatformWorld;
import dev.starbeam.platform.api.PlatformWorldEditor;

import java.nio.file.Path;
import java.util.Locale;

/**
 * Shared fixture for the multi-region service tests: one in-memory backing grid per host world
 * (passable + block type), plus {@link View}s that expose a region-sized window of that grid as
 * {@link PlatformWorld} + {@link PlatformWorldEditor}. A {@link PlatformWorldFactory} built with
 * {@link #factory()} creates views for {@link RegionSpec}s, so lazy loads and dynamic region
 * creation behave like a real adapter.
 */
public final class ServiceHarness {
    private ServiceHarness() {
    }

    /** Mutable backing grid for one host world; block types use {@code minecraft:...} ids. */
    public static final class Backing {
        public final String world;
        public final int sx;
        public final int sy;
        public final int sz;
        final boolean[] passable;
        final String[] types;

        public Backing(String world, int sx, int sy, int sz) {
            this.world = world;
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
            this.passable = new boolean[sx * sy * sz];
            this.types = new String[sx * sy * sz];
            java.util.Arrays.fill(passable, true);
            java.util.Arrays.fill(types, "minecraft:air");
        }

        int idx(int x, int y, int z) {
            if (x < 0 || y < 0 || z < 0 || x >= sx || y >= sy || z >= sz) {
                throw new IllegalArgumentException("outside backing world: " + x + "," + y + "," + z);
            }
            return (y * sz + z) * sx + x;
        }

        /** Direct world edit (as an adapter/world would see it); sets barrier STONE or passable AIR. */
        public void setPassable(int x, int y, int z, boolean passableNow) {
            int i = idx(x, y, z);
            passable[i] = passableNow;
            types[i] = passableNow ? "minecraft:air" : "minecraft:stone";
        }

        /** Direct world edit with an explicit block id; air-like ids are passable, others are barriers. */
        public void setBlock(int x, int y, int z, String rawType) {
            String n = normalize(rawType);
            int i = idx(x, y, z);
            if (n.equals("air") || n.equals("cave_air") || n.equals("void_air")) {
                passable[i] = true;
                types[i] = "minecraft:air";
            } else {
                passable[i] = false;
                types[i] = "minecraft:" + n;
            }
        }

        public boolean isPassableAt(int x, int y, int z) {
            return passable[idx(x, y, z)];
        }

        public String typeAt(int x, int y, int z) {
            return types[idx(x, y, z)];
        }

        /** Builds a hollow 7x7x7 barrier cube at world coords [bx..bx+6] etc. (interior 5^3=125 A). */
        public void buildBox(int bx, int by, int bz, String wallType) {
            for (int y = by; y <= by + 6; y++) {
                for (int z = bz; z <= bz + 6; z++) {
                    for (int x = bx; x <= bx + 6; x++) {
                        if (x == bx || x == bx + 6 || y == by || y == by + 6 || z == bz || z == bz + 6) {
                            setBlock(x, y, z, wallType);
                        } else if (!isPassableAt(x, y, z)) {
                            setPassable(x, y, z, true);
                        }
                    }
                }
            }
        }

        /** Region-sized view of this backing; local (0,0,0) maps to (ox,oy,oz). */
        public View view(int ox, int oy, int oz, int vx, int vy, int vz) {
            return new View(this, world, ox, oy, oz, vx, vy, vz);
        }
    }

    /** Region-sized {@link PlatformWorld} + writable editor window over a {@link Backing}. */
    public static final class View implements PlatformWorld, PlatformWorldEditor {
        public final Backing backing;
        private final String name;
        private final int ox;
        private final int oy;
        private final int oz;
        private final int sx;
        private final int sy;
        private final int sz;

        View(Backing backing, String name, int ox, int oy, int oz, int sx, int sy, int sz) {
            this.backing = backing;
            this.name = name;
            this.ox = ox;
            this.oy = oy;
            this.oz = oz;
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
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

        @Override
        public boolean isPassable(int x, int y, int z) {
            return backing.passable[backing.idx(ox + x, oy + y, oz + z)];
        }

        @Override
        public String blockType(int x, int y, int z) {
            return backing.types[backing.idx(ox + x, oy + y, oz + z)];
        }

        @Override
        public boolean isWritable() {
            return true;
        }

        @Override
        public boolean setBlock(int x, int y, int z, String blockType) {
            if (blockType == null || blockType.isBlank()) {
                return false;
            }
            String n = normalize(blockType);
            int i = backing.idx(ox + x, oy + y, oz + z);
            if (n.equals("air")) {
                backing.passable[i] = true;
                backing.types[i] = "minecraft:air";
            } else if (n.equals(Kind.GLASS)) {
                backing.passable[i] = false;
                backing.types[i] = "minecraft:glass";
            } else if (n.equals(Kind.STONE)) {
                backing.passable[i] = false;
                backing.types[i] = "minecraft:stone";
            } else {
                // Any other non-air name is accepted as a barrier block id (adapters validate names).
                backing.passable[i] = false;
                backing.types[i] = n.contains(":") ? n : "minecraft:" + n;
            }
            return true;
        }
    }

    private static final class Kind {
        static final String GLASS = "glass";
        static final String STONE = "stone";
    }

    private static String normalize(String raw) {
        String s = raw.trim().toLowerCase(Locale.ROOT);
        int colon = s.indexOf(':');
        if (colon >= 0) {
            s = s.substring(colon + 1);
        }
        return s;
    }

    public static Backing world(String name, int sx, int sy, int sz) {
        return new Backing(name, sx, sy, sz);
    }

    /** Factory resolving a region's world from a set of backings; returns null for unknown worlds. */
    public static PlatformWorldFactory factory(java.util.Map<String, Backing> backings,
                                               java.util.List<String> loadLog) {
        return new PlatformWorldFactory() {
            @Override
            public PlatformWorld create(RegionSpec spec) {
                Backing b = backings.get(spec.world());
                if (b == null || spec.originX() < 0 || spec.originY() < 0 || spec.originZ() < 0
                        || spec.originX() + spec.sizeX() > b.sx || spec.originY() + spec.sizeY() > b.sy
                        || spec.originZ() + spec.sizeZ() > b.sz) {
                    return null;
                }
                if (loadLog != null) {
                    loadLog.add(spec.id());
                }
                return b.view(spec.originX(), spec.originY(), spec.originZ(), spec.sizeX(), spec.sizeY(), spec.sizeZ());
            }

            @Override
            public void release(PlatformWorld world) {
                if (loadLog != null) {
                    loadLog.add("release");
                }
            }
        };
    }

    public static RegionSpec spec(String id, String world, int ox, int oy, int oz, int sx, int sy, int sz) {
        return RegionSpec.builder(id).world(world).origin(ox, oy, oz).size(sx, sy, sz).build();
    }

    /** Config builder for tests: English messages, ephemeral data dir, coalesce window 0, no auto-audit. */
    public static PlatformServiceConfig.Builder config(Path dataDir, String defaultWorld) {
        return PlatformServiceConfig.builder()
                .language("en")
                .dataDirectory(dataDir)
                .defaultWorld(defaultWorld)
                .queueCapacity(64)
                .coalesceWindowMs(0)
                .archiveEnabled(true)
                .sbmDeflate(true)
                .autoAudit(false)
                .logBatches(false)
                .preload(false);
    }
}
