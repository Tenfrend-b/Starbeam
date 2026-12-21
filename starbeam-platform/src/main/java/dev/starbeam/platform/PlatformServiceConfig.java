package dev.starbeam.platform;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Immutable configuration for the multi-region {@link PlatformService}. Region bindings are added
 * separately as {@link RegionSpec}s, so this holds cluster-wide behaviour and paths only.
 * Every field has a safe default; {@link #defaults()} is enough for a first integration.
 */
public final class PlatformServiceConfig {
    private final String language;
    private final Path dataDirectory;
    private final String defaultWorld;
    private final int queueCapacity;
    private final int coalesceWindowMs;
    private final boolean archiveEnabled;
    private final boolean sbmDeflate;
    private final boolean autoAudit;
    private final boolean logBatches;
    private final boolean preload;
    private final List<String> preloadOwners;
    private final String trackPlayer;
    private final int trackLogEvery;
    private final double trackSlowSyncMs;
    private final double trackSlowEngineMs;
    private final Consumer<String> logger;

    private PlatformServiceConfig(Builder b) {
        if (b.language == null || b.language.isBlank()) {
            throw new IllegalArgumentException("language must not be blank");
        }
        if (b.dataDirectory == null) {
            throw new IllegalArgumentException("dataDirectory");
        }
        if (b.defaultWorld == null || b.defaultWorld.isBlank()) {
            throw new IllegalArgumentException("defaultWorld must not be blank");
        }
        if (b.queueCapacity < 1) {
            throw new IllegalArgumentException("queueCapacity must be >= 1");
        }
        if (b.coalesceWindowMs < 0) {
            throw new IllegalArgumentException("coalesceWindowMs must be >= 0");
        }
        this.language = b.language;
        this.dataDirectory = b.dataDirectory;
        this.defaultWorld = b.defaultWorld;
        this.queueCapacity = b.queueCapacity;
        this.coalesceWindowMs = b.coalesceWindowMs;
        this.archiveEnabled = b.archiveEnabled;
        this.sbmDeflate = b.sbmDeflate;
        this.autoAudit = b.autoAudit;
        this.logBatches = b.logBatches;
        this.preload = b.preload;
        this.preloadOwners = List.copyOf(b.preloadOwners);
        this.trackPlayer = b.trackPlayer == null ? "" : b.trackPlayer.trim();
        this.trackLogEvery = Math.max(1, b.trackLogEvery);
        this.trackSlowSyncMs = Math.max(0.1, b.trackSlowSyncMs);
        this.trackSlowEngineMs = Math.max(0.1, b.trackSlowEngineMs);
        this.logger = b.logger == null ? m -> { } : b.logger;
    }

    public static PlatformServiceConfig defaults() {
        return builder().build();
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Language preset (zh-CN | zh-TW | en); env STARBEAM_LANG / -Dstarbeam.lang override it. */
    public String language() {
        return language;
    }

    /** Root for archives, SBM files and perf reports (e.g. {@code <configDir>/starbeam}). */
    public Path dataDirectory() {
        return dataDirectory;
    }

    /** World name used by commands when the source has no world context and by {@code region create}. */
    public String defaultWorld() {
        return defaultWorld;
    }

    public int queueCapacity() {
        return queueCapacity;
    }

    /** Soft coalescing window in ms for the event bridge (0 disables the slow-window metric). */
    public int coalesceWindowMs() {
        return coalesceWindowMs;
    }

    public boolean archiveEnabled() {
        return archiveEnabled;
    }

    public boolean sbmDeflate() {
        return sbmDeflate;
    }

    public boolean autoAudit() {
        return autoAudit;
    }

    public boolean logBatches() {
        return logBatches;
    }

    public boolean preload() {
        return preload;
    }

    public List<String> preloadOwners() {
        return preloadOwners;
    }

    public String trackPlayer() {
        return trackPlayer;
    }

    public int trackLogEvery() {
        return trackLogEvery;
    }

    public double trackSlowSyncMs() {
        return trackSlowSyncMs;
    }

    public double trackSlowEngineMs() {
        return trackSlowEngineMs;
    }

    /** Log sink (info/warn lines from the shared layer); defaults to a no-op. */
    public Consumer<String> logger() {
        return logger;
    }

    public static final class Builder {
        private String language = "zh-CN";
        private Path dataDirectory = Path.of("starbeam-data");
        private String defaultWorld = "overworld";
        private int queueCapacity = 1024;
        private int coalesceWindowMs = 250;
        private boolean archiveEnabled = true;
        private boolean sbmDeflate = true;
        private boolean autoAudit = true;
        private boolean logBatches = false;
        private boolean preload = false;
        private final List<String> preloadOwners = new ArrayList<>();
        private String trackPlayer = "";
        private int trackLogEvery = 25;
        private double trackSlowSyncMs = 5.0;
        private double trackSlowEngineMs = 25.0;
        private Consumer<String> logger;

        private Builder() {
        }

        public Builder language(String language) {
            this.language = language;
            return this;
        }

        public Builder dataDirectory(Path dataDirectory) {
            this.dataDirectory = dataDirectory;
            return this;
        }

        public Builder defaultWorld(String defaultWorld) {
            this.defaultWorld = defaultWorld;
            return this;
        }

        public Builder queueCapacity(int queueCapacity) {
            this.queueCapacity = queueCapacity;
            return this;
        }

        public Builder coalesceWindowMs(int coalesceWindowMs) {
            this.coalesceWindowMs = coalesceWindowMs;
            return this;
        }

        public Builder archiveEnabled(boolean archiveEnabled) {
            this.archiveEnabled = archiveEnabled;
            return this;
        }

        public Builder sbmDeflate(boolean sbmDeflate) {
            this.sbmDeflate = sbmDeflate;
            return this;
        }

        public Builder autoAudit(boolean autoAudit) {
            this.autoAudit = autoAudit;
            return this;
        }

        public Builder logBatches(boolean logBatches) {
            this.logBatches = logBatches;
            return this;
        }

        public Builder preload(boolean preload) {
            this.preload = preload;
            return this;
        }

        public Builder preloadOwners(List<String> owners) {
            this.preloadOwners.clear();
            if (owners != null) {
                this.preloadOwners.addAll(owners);
            }
            return this;
        }

        public Builder trackPlayer(String trackPlayer) {
            this.trackPlayer = trackPlayer;
            return this;
        }

        public Builder trackLogEvery(int trackLogEvery) {
            this.trackLogEvery = trackLogEvery;
            return this;
        }

        public Builder trackSlowSyncMs(double trackSlowSyncMs) {
            this.trackSlowSyncMs = trackSlowSyncMs;
            return this;
        }

        public Builder trackSlowEngineMs(double trackSlowEngineMs) {
            this.trackSlowEngineMs = trackSlowEngineMs;
            return this;
        }

        public Builder logger(Consumer<String> logger) {
            this.logger = logger;
            return this;
        }

        public PlatformServiceConfig build() {
            return new PlatformServiceConfig(this);
        }
    }
}
