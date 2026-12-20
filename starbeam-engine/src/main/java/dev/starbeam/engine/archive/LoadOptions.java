package dev.starbeam.engine.archive;

import java.util.Objects;

/**
 * Load-time verification options.
 *
 * <ul>
 *   <li>{@link Verification#FULL} (default) verifies the header CRC, every frame CRC, the footer
 *       and the whole-payload SHA-256.</li>
 *   <li>{@link Verification#HEADER_AND_FRAMES} skips only the aggregate payload SHA-256; it is
 *       intended for trusted storage. Header CRC, footer/length checks and every frame CRC and
 *       structural invariant are still enforced.</li>
 * </ul>
 *
 * <p>{@code verifySummaries} enables a post-install consistency check of the derived root-line
 * extrema and counts. Root summaries are never persisted; they are always rebuilt from validated
 * pages, so this is a defense-in-depth check, not a load from archive data.</p>
 */
public final class LoadOptions {
    /** Payload integrity verification mode. */
    public enum Verification {
        /** Verify every frame CRC plus the aggregate payload SHA-256 (default). */
        FULL,
        /** Trusted-storage mode: verify header/footer/frame CRCs but skip the payload SHA-256. */
        HEADER_AND_FRAMES
    }

    /**
     * Default upper bound on file size: 1 GiB. The v2 format's 30-bit page-frame offsets keep
     * valid archives below 1 GiB; this bound also prevents unbounded work on hostile files.
     */
    public static final long DEFAULT_MAX_FILE_BYTES = 1L << 30;

    private final Verification verification;
    private final boolean verifySummaries;
    private final long maxFileBytes;

    public LoadOptions(Verification verification, boolean verifySummaries, long maxFileBytes) {
        this.verification = Objects.requireNonNull(verification, "verification");
        if (maxFileBytes <= 0) {
            throw new IllegalArgumentException("maxFileBytes must be positive, got " + maxFileBytes);
        }
        this.verifySummaries = verifySummaries;
        this.maxFileBytes = maxFileBytes;
    }

    /** Document-compatible constructor: true = FULL, false = HEADER_AND_FRAMES. */
    public LoadOptions(boolean verifyFullDigest, boolean verifySummaries) {
        this(verifyFullDigest ? Verification.FULL : Verification.HEADER_AND_FRAMES,
                verifySummaries, DEFAULT_MAX_FILE_BYTES);
    }

    public static LoadOptions defaults() {
        return new LoadOptions(Verification.FULL, true, DEFAULT_MAX_FILE_BYTES);
    }

    public static LoadOptions full() {
        return defaults();
    }

    public static LoadOptions headerAndFrames() {
        return new LoadOptions(Verification.HEADER_AND_FRAMES, true, DEFAULT_MAX_FILE_BYTES);
    }

    public static Builder builder() {
        return new Builder();
    }

    public Verification verification() {
        return verification;
    }

    public boolean verifyFullDigest() {
        return verification == Verification.FULL;
    }

    public boolean verifySummaries() {
        return verifySummaries;
    }

    public long maxFileBytes() {
        return maxFileBytes;
    }

    public Builder toBuilder() {
        return new Builder().verification(verification).verifySummaries(verifySummaries)
                .maxFileBytes(maxFileBytes);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof LoadOptions that)) {
            return false;
        }
        return verification == that.verification
                && verifySummaries == that.verifySummaries
                && maxFileBytes == that.maxFileBytes;
    }

    @Override
    public int hashCode() {
        return Objects.hash(verification, verifySummaries, maxFileBytes);
    }

    @Override
    public String toString() {
        return "LoadOptions[verification=" + verification + ", verifySummaries=" + verifySummaries
                + ", maxFileBytes=" + maxFileBytes + "]";
    }

    public static final class Builder {
        private Verification verification = Verification.FULL;
        private boolean verifySummaries = true;
        private long maxFileBytes = DEFAULT_MAX_FILE_BYTES;

        private Builder() {
        }

        public Builder verification(Verification verification) {
            this.verification = Objects.requireNonNull(verification, "verification");
            return this;
        }

        public Builder verify(Verification verification) {
            return verification(verification);
        }

        /** true selects FULL; false selects HEADER_AND_FRAMES. */
        public Builder verifyFullDigest(boolean verifyFullDigest) {
            this.verification = verifyFullDigest ? Verification.FULL : Verification.HEADER_AND_FRAMES;
            return this;
        }

        public Builder verifySummaries(boolean verifySummaries) {
            this.verifySummaries = verifySummaries;
            return this;
        }

        public Builder maxFileBytes(long maxFileBytes) {
            if (maxFileBytes <= 0) {
                throw new IllegalArgumentException("maxFileBytes must be positive, got " + maxFileBytes);
            }
            this.maxFileBytes = maxFileBytes;
            return this;
        }

        public LoadOptions build() {
            return new LoadOptions(verification, verifySummaries, maxFileBytes);
        }
    }
}
