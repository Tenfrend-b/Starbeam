package dev.starbeam.standalone;

/** Small timing sample helper: per-operation nanos, total, nearest-rank percentiles in ms. */
public final class Timing {
    public final long[] nanos;
    public final long totalNanos;
    public final int batches;
    public final long engineNanos;
    public final int toggles;

    public Timing(long[] nanos, long totalNanos, int batches, long engineNanos, int toggles) {
        this.nanos = nanos;
        this.totalNanos = totalNanos;
        this.batches = batches;
        this.engineNanos = engineNanos;
        this.toggles = toggles;
    }

    public static Timing empty() {
        return new Timing(new long[0], 0L, 0, 0L, 0);
    }

    public int ops() {
        return nanos.length;
    }

    public double totalMs() {
        return totalNanos / 1_000_000.0;
    }

    public double meanMs() {
        return nanos.length == 0 ? 0.0 : totalNanos / 1_000_000.0 / nanos.length;
    }

    public double maxMs() {
        return percentileMs(nanos, 1.0);
    }

    public double p50Ms() {
        return percentileMs(nanos, 0.50);
    }

    public double p95Ms() {
        return percentileMs(nanos, 0.95);
    }

    public double p99Ms() {
        return percentileMs(nanos, 0.99);
    }

    public double engineMs() {
        return engineNanos / 1_000_000.0;
    }

    /** Nearest-rank percentile of a sample in nanos, returned in ms. */
    public static double percentileMs(long[] samples, double p) {
        if (samples == null || samples.length == 0) {
            return 0.0;
        }
        long[] sorted = samples.clone();
        java.util.Arrays.sort(sorted);
        int idx = (int) Math.ceil(p * sorted.length) - 1;
        idx = Math.max(0, Math.min(sorted.length - 1, idx));
        return sorted[idx] / 1_000_000.0;
    }
}
