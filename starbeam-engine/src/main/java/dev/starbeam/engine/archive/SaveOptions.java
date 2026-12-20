package dev.starbeam.engine.archive;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Writer options. Codec ids are 0=RAW, 1=DEFLATE (core), 2=ZSTD and 3=LZ4 (optional
 * ServiceLoader providers). RAW is always the fallback; a compressed candidate is used only
 * when its stored bytes are strictly smaller than RAW, so the archive never stores an inflated
 * frame.
 */
public final class SaveOptions {
    /** Default codec preference: try DEFLATE, with RAW fallback. */
    public static final List<Integer> DEFAULT_CODEC_PREFERENCE =
            List.of(SbmV2Format.CODEC_DEFLATE, SbmV2Format.CODEC_RAW);
    public static final int DEFAULT_COMPRESSION_LEVEL = 6;

    private final List<Integer> codecPreference;
    private final int compressionLevel;
    private final boolean fsync;
    private final int keepPreviousGenerations;

    public SaveOptions(List<Integer> codecPreference, int compressionLevel, boolean fsync,
                       int keepPreviousGenerations) {
        Objects.requireNonNull(codecPreference, "codecPreference");
        List<Integer> copy = new ArrayList<>(codecPreference.size());
        for (Integer id : codecPreference) {
            if (id == null) {
                throw new IllegalArgumentException("codecPreference must not contain null");
            }
            if (id < 0) {
                throw new IllegalArgumentException("codec id must be non-negative, got " + id);
            }
            copy.add(id);
        }
        this.codecPreference = Collections.unmodifiableList(copy);
        if (compressionLevel < -1 || compressionLevel > 9) {
            throw new IllegalArgumentException("compressionLevel must be in [-1, 9] (DEFLATE range), got "
                    + compressionLevel);
        }
        if (keepPreviousGenerations < 0 || keepPreviousGenerations > 1) {
            throw new IllegalArgumentException("keepPreviousGenerations supports 0 (no backup) or "
                    + "1 (single .prev backup), got " + keepPreviousGenerations);
        }
        this.compressionLevel = compressionLevel;
        this.fsync = fsync;
        this.keepPreviousGenerations = keepPreviousGenerations;
    }

    /** DEFLATE preferred, RAW fallback, level 6, fsync, retain one .prev generation. */
    public static SaveOptions defaults() {
        return new SaveOptions(DEFAULT_CODEC_PREFERENCE, DEFAULT_COMPRESSION_LEVEL, true, 1);
    }

    /** Raw frames only. */
    public static SaveOptions rawOnly() {
        return builder().codecPreference(List.of(SbmV2Format.CODEC_RAW)).build();
    }

    /** DEFLATE where smaller, RAW fallback; other defaults unchanged. */
    public static SaveOptions deflate() {
        return builder().codecPreference(List.of(SbmV2Format.CODEC_DEFLATE)).build();
    }

    public static Builder builder() {
        return new Builder();
    }

    public List<Integer> codecPreference() {
        return codecPreference;
    }

    public int compressionLevel() {
        return compressionLevel;
    }

    public boolean fsync() {
        return fsync;
    }

    public int keepPreviousGenerations() {
        return keepPreviousGenerations;
    }

    public Builder toBuilder() {
        return new Builder().codecPreference(codecPreference)
                .compressionLevel(compressionLevel).fsync(fsync)
                .keepPreviousGenerations(keepPreviousGenerations);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof SaveOptions that)) {
            return false;
        }
        return compressionLevel == that.compressionLevel
                && fsync == that.fsync
                && keepPreviousGenerations == that.keepPreviousGenerations
                && codecPreference.equals(that.codecPreference);
    }

    @Override
    public int hashCode() {
        return Objects.hash(codecPreference, compressionLevel, fsync, keepPreviousGenerations);
    }

    @Override
    public String toString() {
        return "SaveOptions[codecPreference=" + codecPreference + ", compressionLevel="
                + compressionLevel + ", fsync=" + fsync + ", keepPreviousGenerations="
                + keepPreviousGenerations + "]";
    }

    public static final class Builder {
        private List<Integer> codecPreference = DEFAULT_CODEC_PREFERENCE;
        private int compressionLevel = DEFAULT_COMPRESSION_LEVEL;
        private boolean fsync = true;
        private int keepPreviousGenerations = 1;

        private Builder() {
        }

        public Builder codecPreference(List<Integer> codecPreference) {
            this.codecPreference = Objects.requireNonNull(codecPreference, "codecPreference");
            return this;
        }

        public Builder compressionLevel(int compressionLevel) {
            this.compressionLevel = compressionLevel;
            return this;
        }

        public Builder fsync(boolean fsync) {
            this.fsync = fsync;
            return this;
        }

        public Builder keepPreviousGenerations(int keepPreviousGenerations) {
            this.keepPreviousGenerations = keepPreviousGenerations;
            return this;
        }

        public SaveOptions build() {
            return new SaveOptions(codecPreference, compressionLevel, fsync, keepPreviousGenerations);
        }
    }
}
