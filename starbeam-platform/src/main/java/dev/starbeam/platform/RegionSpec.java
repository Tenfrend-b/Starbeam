package dev.starbeam.platform;

/**
 * Loader-neutral binding for one region: the box of a host world that one embedded Starbeam map
 * covers. Adapters build these from their own config (YAML/TOML/JSON) and the shared
 * {@link PlatformService} derives everything else (routing, extents, archive paths, test centre).
 *
 * <p>All coordinates are <b>host world coordinates</b>. Inside one region the engine still works in
 * region-local coordinates ({@code world - origin}); the service converts at the boundary.</p>
 */
public final class RegionSpec {
    private final String id;
    private final String world;
    private final int originX;
    private final int originY;
    private final int originZ;
    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final String owner;
    private final String islandId;
    private final int testX;
    private final int testY;
    private final int testZ;

    private RegionSpec(Builder b) {
        if (b.id == null || b.id.isBlank()) {
            throw new IllegalArgumentException("region id required");
        }
        if (b.world == null || b.world.isBlank()) {
            throw new IllegalArgumentException("region world required");
        }
        this.id = sanitizeId(b.id);
        this.world = b.world;
        this.originX = b.originX;
        this.originY = b.originY;
        this.originZ = b.originZ;
        this.sizeX = pageRound(b.sizeX);
        this.sizeY = pageRound(b.sizeY);
        this.sizeZ = pageRound(b.sizeZ);
        this.owner = b.owner == null || b.owner.isBlank() ? null : b.owner;
        this.islandId = b.islandId == null || b.islandId.isBlank() ? null : b.islandId;
        this.testX = b.hasTestCenter ? b.testX : originX + sizeX / 2;
        this.testY = b.hasTestCenter ? b.testY : originY + sizeY / 2;
        this.testZ = b.hasTestCenter ? b.testZ : originZ + sizeZ / 2;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static Builder builder(String id) {
        return new Builder().id(id);
    }

    public static int pageRound(int value) {
        int v = ((value + 15) >>> 4) << 4;
        return Math.max(16, Math.min(1024, v));
    }

    /** Sanitises a region id to {@code [a-z0-9_.-]} (same rules Paper uses for archive paths). */
    public static String sanitizeId(String raw) {
        if (raw == null) {
            return "region";
        }
        StringBuilder sb = new StringBuilder();
        for (char ch : raw.toLowerCase(java.util.Locale.ROOT).toCharArray()) {
            if ((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '_' || ch == '-' || ch == '.') {
                sb.append(ch);
            } else {
                sb.append('-');
            }
        }
        return sb.length() == 0 ? "region" : sb.toString();
    }

    public String id() {
        return id;
    }

    public String world() {
        return world;
    }

    public int originX() {
        return originX;
    }

    public int originY() {
        return originY;
    }

    public int originZ() {
        return originZ;
    }

    public int sizeX() {
        return sizeX;
    }

    public int sizeY() {
        return sizeY;
    }

    public int sizeZ() {
        return sizeZ;
    }

    public String owner() {
        return owner;
    }

    public String islandId() {
        return islandId;
    }

    public int testX() {
        return testX;
    }

    public int testY() {
        return testY;
    }

    public int testZ() {
        return testZ;
    }

    /** Default test centre: the region centre. */
    public int centerX() {
        return originX + sizeX / 2;
    }

    public int centerY() {
        return originY + sizeY / 2;
    }

    public int centerZ() {
        return originZ + sizeZ / 2;
    }

    public boolean containsWorld(int wx, int wy, int wz) {
        return wx >= originX && wy >= originY && wz >= originZ
                && wx < originX + sizeX && wy < originY + sizeY && wz < originZ + sizeZ;
    }

    public boolean overlaps(RegionSpec other) {
        return other != null && world.equals(other.world)
                && originX < other.originX + other.sizeX && other.originX < originX + sizeX
                && originY < other.originY + other.sizeY && other.originY < originY + sizeY
                && originZ < other.originZ + other.sizeZ && other.originZ < originZ + sizeZ;
    }

    public String boundsString() {
        return "world=" + world + " origin=(" + originX + "," + originY + "," + originZ + ") size="
                + sizeX + "x" + sizeY + "x" + sizeZ;
    }

    @Override
    public String toString() {
        return id + "[" + boundsString() + "]";
    }

    public static final class Builder {
        private String id;
        private String world;
        private int originX;
        private int originY;
        private int originZ;
        private int sizeX = 256;
        private int sizeY = 256;
        private int sizeZ = 256;
        private String owner;
        private String islandId;
        private boolean hasTestCenter;
        private int testX;
        private int testY;
        private int testZ;

        private Builder() {
        }

        public Builder id(String id) {
            this.id = id;
            return this;
        }

        public Builder world(String world) {
            this.world = world;
            return this;
        }

        public Builder origin(int x, int y, int z) {
            this.originX = x;
            this.originY = y;
            this.originZ = z;
            return this;
        }

        /** Extents; rounded up to the 16-cell page granularity and clamped to 16..1024. */
        public Builder size(int sx, int sy, int sz) {
            this.sizeX = sx;
            this.sizeY = sy;
            this.sizeZ = sz;
            return this;
        }

        public Builder owner(String owner) {
            this.owner = owner;
            return this;
        }

        public Builder island(String islandId) {
            this.islandId = islandId;
            return this;
        }

        /** World-coordinate centre used by {@code build}/{@code selftest} when no explicit coords are given. */
        public Builder testCenter(int x, int y, int z) {
            this.testX = x;
            this.testY = y;
            this.testZ = z;
            this.hasTestCenter = true;
            return this;
        }

        public RegionSpec build() {
            return new RegionSpec(this);
        }
    }
}
