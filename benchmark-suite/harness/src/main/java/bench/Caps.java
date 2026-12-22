package bench;

/**
 * Volume limits for the mod ports. Three explicit modes:
 *
 * <ul>
 *   <li><b>default</b> — stock configuration: GC5 1024 per sealer, Northstar 4096 at RPM 256,
 *       Ad Astra 6000, beyond-oxygen 2048. These are the gameplay caps; rooms larger than them
 *       fail/truncate.</li>
 *   <li><b>relaxed</b> — uniform 8,000,000 for all four mod runners (covers shell200's
 *       7,762,392 cells). Northstar's per-tick work budget (128 dequeued cells/tick, absolute
 *       4096 checks/tick) and 20-tick check delay stay unchanged — only maximumSealed is raised.
 *       Ad Astra pre-sizes its fastutil sets/queue to the cap, so a uniform 8M cap makes even
 *       box10 baseline allocate/zero 8M-sized tables (~84–119 ms instead of ~0.3 ms).</li>
 *   <li><b>minimal</b> — per geometry: cap = max(stock default, N + 4096) where N is the
 *       geometry's interior cell count (the passable/unsealed region to cover, including plugs
 *       for dumbbell). This is "just enough to compare": box10 GC5 -> 5096, box16 Northstar ->
 *       8192, box12 GC5 -> 5824, shell200 -> 7,766,488 (still ~8M because it must cover 7.76M).
 *       Starbeam/naive are unaffected in every mode.</li>
 * </ul>
 */
final class Caps {
    static final int RELAXED_LIMIT = 8_000_000;
    static final int MIN_HEADROOM = 4096;
    static final int GC5_DEFAULT = 1024;
    static final int NORTHSTAR_DEFAULT = 4096;
    static final int ADASTRA_DEFAULT = 6000;
    static final int BEYOND_DEFAULT = 2048;

    static String mode = "default";
    static boolean relaxed = false;
    static int minCap = 0;

    private Caps() {
    }

    /** Must be called before each geometry (minimal mode depends on N). */
    static void configure(String m, Geometry g) {
        mode = m;
        relaxed = m.equals("relaxed");
        minCap = (m.equals("minimal") && g != null) ? g.interiorCount + MIN_HEADROOM : 0;
    }

    static boolean wide() {
        return mode.equals("relaxed") || mode.equals("minimal");
    }

    static int gc5() {
        return switch (mode) {
            case "relaxed" -> RELAXED_LIMIT;
            case "minimal" -> Math.max(GC5_DEFAULT, minCap);
            default -> GC5_DEFAULT;
        };
    }

    static int northstar() {
        return switch (mode) {
            case "relaxed" -> RELAXED_LIMIT;
            case "minimal" -> Math.max(NORTHSTAR_DEFAULT, minCap);
            default -> NORTHSTAR_DEFAULT;
        };
    }

    static int adastra() {
        return switch (mode) {
            case "relaxed" -> RELAXED_LIMIT;
            case "minimal" -> Math.max(ADASTRA_DEFAULT, minCap);
            default -> ADASTRA_DEFAULT;
        };
    }

    static int beyond() {
        return switch (mode) {
            case "relaxed" -> RELAXED_LIMIT;
            case "minimal" -> Math.max(BEYOND_DEFAULT, minCap);
            default -> BEYOND_DEFAULT;
        };
    }

    static String mode() {
        return mode;
    }
}
