package dev.starbeam.platform;

/**
 * Immutable configuration for one {@link PlatformHost}. Build with {@link #builder()}; every field
 * has a safe default, so {@code PlatformConfig.defaults()} is enough for a first integration. The
 * domain extents come from the {@link dev.starbeam.platform.api.PlatformWorld}, never from this
 * config.
 */
public final class PlatformConfig {
    private final String regionId;
    private final String worldName;
    private final int originX;
    private final int originY;
    private final int originZ;
    private final int queueCapacity;
    private final long flushTimeoutMillis;
    private final String policyVersion;
    private final boolean autoResyncOnOverload;

    private PlatformConfig(Builder b) {
        if (b.queueCapacity < 1) {
            throw new IllegalArgumentException("queueCapacity must be >= 1");
        }
        if (b.flushTimeoutMillis < 1) {
            throw new IllegalArgumentException("flushTimeoutMillis must be >= 1");
        }
        if (b.policyVersion == null || b.policyVersion.isBlank()) {
            throw new IllegalArgumentException("policyVersion must not be blank");
        }
        if (b.regionId != null && b.regionId.isBlank()) {
            throw new IllegalArgumentException("regionId must not be blank when set");
        }
        if (b.worldName != null && b.worldName.isBlank()) {
            throw new IllegalArgumentException("worldName must not be blank when set");
        }
        this.regionId = b.regionId;
        this.worldName = b.worldName;
        this.originX = b.originX;
        this.originY = b.originY;
        this.originZ = b.originZ;
        this.queueCapacity = b.queueCapacity;
        this.flushTimeoutMillis = b.flushTimeoutMillis;
        this.policyVersion = b.policyVersion;
        this.autoResyncOnOverload = b.autoResyncOnOverload;
    }

    /** All defaults: region/world name from the world, origin (0,0,0), queue 64, flush timeout 5s. */
    public static PlatformConfig defaults() {
        return builder().build();
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Display region identifier; null means "use {@code world.name()}". */
    public String regionId() {
        return regionId;
    }

    /** Display host-world label; null means "use {@code world.name()}". */
    public String worldName() {
        return worldName;
    }

    /** Host-world coordinates of local (0,0,0), display only; the host API itself is local-only. */
    public int originX() {
        return originX;
    }

    public int originY() {
        return originY;
    }

    public int originZ() {
        return originZ;
    }

    /** Runtime command queue capacity (>= 1, default 64). */
    public int queueCapacity() {
        return queueCapacity;
    }

    /** Timeout used by {@link PlatformHost#flushNow()} and as the baseline resync wait (default 5000 ms). */
    public long flushTimeoutMillis() {
        return flushTimeoutMillis;
    }

    /**
     * Policy identity bound to the published state. Takeover mode appends {@code "+takeover"} while
     * any oracle is registered, so the two modes are distinguishable in status/archives.
     */
    public String policyVersion() {
        return policyVersion;
    }

    /**
     * When true (default), a runtime left in RESYNCING by a queue-full fence is recovered on the next
     * tick with a fresh baseline scan (new epoch) instead of staying PENDING until an explicit
     * {@link PlatformHost#requestResync()} / {@link PlatformHost#resyncNow()}. When false the host
     * stays PENDING/RESYNCING after such a fence until an explicit resync is requested.
     */
    public boolean autoResyncOnOverload() {
        return autoResyncOnOverload;
    }

    public static final class Builder {
        private String regionId;
        private String worldName;
        private int originX;
        private int originY;
        private int originZ;
        private int queueCapacity = 64;
        private long flushTimeoutMillis = 5000L;
        private String policyVersion = "platform-v1";
        private boolean autoResyncOnOverload = true;

        private Builder() {
        }

        public Builder regionId(String regionId) {
            this.regionId = regionId;
            return this;
        }

        public Builder worldName(String worldName) {
            this.worldName = worldName;
            return this;
        }

        /** Host-world coordinates of local (0,0,0); display only. */
        public Builder origin(int x, int y, int z) {
            this.originX = x;
            this.originY = y;
            this.originZ = z;
            return this;
        }

        public Builder queueCapacity(int queueCapacity) {
            this.queueCapacity = queueCapacity;
            return this;
        }

        public Builder flushTimeoutMillis(long flushTimeoutMillis) {
            this.flushTimeoutMillis = flushTimeoutMillis;
            return this;
        }

        public Builder policyVersion(String policyVersion) {
            this.policyVersion = policyVersion;
            return this;
        }

        public Builder autoResyncOnOverload(boolean autoResyncOnOverload) {
            this.autoResyncOnOverload = autoResyncOnOverload;
            return this;
        }

        public PlatformConfig build() {
            return new PlatformConfig(this);
        }
    }
}
