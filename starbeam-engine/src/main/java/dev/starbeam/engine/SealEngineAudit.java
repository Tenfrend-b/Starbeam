package dev.starbeam.engine;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Independent correctness oracle for {@link SealEngine} (D-05).
 *
 * <p>Everything in {@link Oracle} is recomputed from the raw {@link BinaryStarMap} barrier bits:
 * the page state array and the MIXED-page PASSABLE bitmaps. The oracle never reads the engine's
 * A index, group membership, c(p) cache, open/SEALED verdict cache, or the map's derived line
 * summaries / {@code minX..maxZ} / {@code allSixHit} / {@code isStarClosed}. In particular the
 * star-closure test is done by recomputing, for every axis, the first and last barrier of each
 * line directly from the page bits and checking {@code minBarrier < coord < maxBarrier} on all
 * three axes. That is the same predicate as "all six rays hit a barrier", but shares no derived
 * state with {@link BinaryStarMap}.</p>
 *
 * <p>{@link #audit(SealEngine)} compares that independent truth with the engine's public A/group
 * queries, {@code currentPartition()}, {@code isOpen(g)}, and (when reachable by reflection) the
 * private {@code openValid}/{@code openFlag} verdict cache, the A-index membership, and the dense
 * page {@code c(p)} contribution cache. It reports missing/extra A cells, missing/split/extra or
 * spanning groups, wrong cached verdicts and stale contributions, so a consistency-only engine
 * cannot pass when its answer is wrong.</p>
 *
 * <p>The check is intentionally low-frequency and exact: it is O(volume) time and O(A) memory for
 * the A bitset plus the materialized groups (with an early page-level skip for pages that cannot
 * contain any star-closed passable cell). It synchronizes on the engine for the whole audit, so it
 * must not run concurrently with mutations; the map must not be written directly by another
 * thread while it runs. A 1024^3 open background with a few small closed rooms is dominated by
 * one pass over the PASSABLE bitmaps (seconds, not milliseconds); a fully enclosed ~1e9-cell A
 * region is not realistically materializable, exactly like the engine's own dense A index.</p>
 */
public final class SealEngineAudit {
    /** Maximum number of problem lines kept in {@link AuditResult#problems}. */
    public static final int MAX_REPORTED_PROBLEMS = 200;
    private static final int SAMPLE_CELLS = 8;
    private static final int MAX_MESSAGES_PER_CATEGORY = 12;

    private static final int[] DX = {1, -1, 0, 0, 0, 0};
    private static final int[] DY = {0, 0, 1, -1, 0, 0};
    private static final int[] DZ = {0, 0, 0, 0, 1, -1};

    private SealEngineAudit() {
    }

    // ------------------------------------------------------------------
    // public entry points
    // ------------------------------------------------------------------

    /** Independently recomputes A, 6-connected groups, and OPEN/SEALED from the engine's raw map. */
    public static Oracle oracle(SealEngine engine) {
        if (engine == null) {
            throw new NullPointerException("engine");
        }
        synchronized (engine) {
            return new Oracle(engine.map());
        }
    }

    /** Independently recomputes A, groups and verdicts from a raw map (no engine involved). */
    public static Oracle oracle(BinaryStarMap map) {
        if (map == null) {
            throw new NullPointerException("map");
        }
        synchronized (map) {
            return new Oracle(map);
        }
    }

    /**
     * Independent map-to-A-to-partition truth in exactly the encoding of
     * {@link SealEngine#currentPartition()} (and of the legacy {@code oraclePartition()}):
     * groups are sorted by (size, cell list lexicographically), each group is emitted as
     * {@code [size, sorted cells...]}, with packed positions sorted ascending inside a group.
     */
    public static long[] oraclePartition(SealEngine engine) {
        return oracle(engine).partition;
    }

    /** Independent partition truth for a map without an engine. */
    public static long[] oraclePartition(BinaryStarMap map) {
        return oracle(map).partition;
    }

    /**
     * Full independent audit of an engine against its current raw map. Does not call
     * {@link SealEngine#verify()} or {@link SealEngine#oraclePartition()} (the latter is itself
     * the legacy A-index-based check and may delegate back to this class).
     *
     * <p>Calls {@link SealEngine#isOpen(int)} for every live group to verify the actual answer;
     * that may lazily populate the engine's c(p)/verdict caches. The pre-call snapshot of
     * {@code openValid}/{@code openFlag} is what the cached-verdict check uses, so a stale cache
     * that is only repaired by the call is still reported. The whole audit runs while holding the
     * engine monitor and is intended for low-frequency verification, not for hot read paths.</p>
     */
    public static AuditResult audit(SealEngine engine) {
        if (engine == null) {
            throw new NullPointerException("engine");
        }
        synchronized (engine) {
            return auditLocked(engine);
        }
    }

    // ------------------------------------------------------------------
    // independent oracle
    // ------------------------------------------------------------------

    /** Immutable independent truth snapshot: raw barrier bits -> A -> groups -> OPEN/SEALED. */
    public static final class Oracle {
        public final int sizeX;
        public final int sizeY;
        public final int sizeZ;
        public final long totalCells;
        public final long barrierCells;
        public final long passableCells;
        public final int aCount;
        public final int groupCount;
        public final int openGroups;
        public final int sealedGroups;
        public final long openCells;
        public final long sealedCells;
        /** Canonical partition encoding identical to {@link SealEngine#currentPartition()}. */
        public final long[] partition;

        private final int pagesX;
        private final int pagesZ;
        private final int pagesTotal;
        /** Snapshot of the raw page states (0 ALL_BARRIER, 1 ALL_PASSABLE, 2 MIXED). */
        private final byte[] pageStates;
        /** Snapshot of PASSABLE bitmaps for MIXED pages; null elsewhere. */
        private final long[][] mixedWords;
        /** Lazily allocated 4096-bit A membership per page. */
        private final long[][] aBits;
        /** A cells of each group, sorted ascending; groups sorted canonically (size then cells). */
        private final long[][] groupCells;
        /** OPEN verdict per group, indexed like {@link #groupCells}. */
        private final boolean[] open;
        /** Packed cell -> canonical group id, or -1. */
        private final LongLongMap cellToGroup;

        private Oracle(BinaryStarMap map) {
            this.sizeX = map.sizeX();
            this.sizeY = map.sizeY();
            this.sizeZ = map.sizeZ();
            this.pagesX = map.pagesX();
            int pagesY = map.pagesY();
            this.pagesZ = map.pagesZ();
            this.pagesTotal = map.pagesTotal();
            if (pagesTotal != pagesX * pagesY * pagesZ) {
                throw new IllegalArgumentException("inconsistent map page geometry");
            }
            this.totalCells = (long) sizeX * sizeY * sizeZ;

            byte[] states = map.copyPageStates();
            if (states.length != pagesTotal) {
                throw new IllegalArgumentException("page state snapshot has " + states.length
                        + " entries, expected " + pagesTotal);
            }
            long[][] mixed = new long[pagesTotal][];
            for (int pi = 0; pi < pagesTotal; pi++) {
                byte st = states[pi];
                if (st == BinaryStarMap.MIXED) {
                    long[] w = map.mixedWordsReadOnly(pi);
                    if (w == null || w.length != 64) {
                        throw new IllegalStateException("MIXED page " + pi + " has no 64-word bitmap");
                    }
                    mixed[pi] = w.clone();
                } else if (st != BinaryStarMap.ALL_BARRIER && st != BinaryStarMap.ALL_PASSABLE) {
                    throw new IllegalArgumentException("invalid page state " + st + " at page " + pi);
                }
            }
            this.pageStates = states;
            this.mixedWords = mixed;

            // --- pass 1: raw barrier extrema per axis line, independent of map.minX etc. ---
            short[] minX = new short[sizeY * sizeZ];
            short[] maxX = new short[sizeY * sizeZ];
            short[] minY = new short[sizeX * sizeZ];
            short[] maxY = new short[sizeX * sizeZ];
            short[] minZ = new short[sizeX * sizeY];
            short[] maxZ = new short[sizeX * sizeY];
            Arrays.fill(minX, (short) 1024);
            Arrays.fill(minY, (short) 1024);
            Arrays.fill(minZ, (short) 1024);
            Arrays.fill(maxX, (short) -1);
            Arrays.fill(maxY, (short) -1);
            Arrays.fill(maxZ, (short) -1);

            long barriers = 0;
            long passables = 0;
            for (int pi = 0; pi < pagesTotal; pi++) {
                byte st = states[pi];
                int bx = (pi % pagesX) << 4;
                int rest = pi / pagesX;
                int bz = (rest % pagesZ) << 4;
                int by = (rest / pagesZ) << 4;
                if (st == BinaryStarMap.ALL_PASSABLE) {
                    passables += 4096;
                    continue;
                }
                if (st == BinaryStarMap.ALL_BARRIER) {
                    barriers += 4096;
                    // Every local cell is a barrier: update the three axis-line families by range.
                    for (int ly = 0; ly < 16; ly++) {
                        int y = by + ly;
                        for (int lz = 0; lz < 16; lz++) {
                            int z = bz + lz;
                            int idx = y * sizeZ + z;
                            if (bx < minX[idx]) {
                                minX[idx] = (short) bx;
                            }
                            if (bx + 15 > maxX[idx]) {
                                maxX[idx] = (short) (bx + 15);
                            }
                        }
                    }
                    for (int lx = 0; lx < 16; lx++) {
                        int x = bx + lx;
                        for (int lz = 0; lz < 16; lz++) {
                            int z = bz + lz;
                            int idx = x * sizeZ + z;
                            if (by < minY[idx]) {
                                minY[idx] = (short) by;
                            }
                            if (by + 15 > maxY[idx]) {
                                maxY[idx] = (short) (by + 15);
                            }
                        }
                    }
                    for (int lx = 0; lx < 16; lx++) {
                        int x = bx + lx;
                        for (int ly = 0; ly < 16; ly++) {
                            int y = by + ly;
                            int idx = x * sizeY + y;
                            if (bz < minZ[idx]) {
                                minZ[idx] = (short) bz;
                            }
                            if (bz + 15 > maxZ[idx]) {
                                maxZ[idx] = (short) (bz + 15);
                            }
                        }
                    }
                    continue;
                }
                // MIXED: PASSABLE bit 1, barrier bit 0. Visit only barrier bits for extrema.
                long[] words = mixed[pi];
                int pagePass = 0;
                for (int wi = 0; wi < 64; wi++) {
                    pagePass += Long.bitCount(words[wi]);
                }
                passables += pagePass;
                barriers += 4096 - pagePass;
                for (int wi = 0; wi < 64; wi++) {
                    long bar = ~words[wi];
                    while (bar != 0L) {
                        int bit = Long.numberOfTrailingZeros(bar);
                        int li = (wi << 6) | bit;
                        int x = bx + (li & 15);
                        int z = bz + ((li >>> 4) & 15);
                        int y = by + ((li >>> 8) & 15);
                        int ix = y * sizeZ + z;
                        if (x < minX[ix]) {
                            minX[ix] = (short) x;
                        }
                        if (x > maxX[ix]) {
                            maxX[ix] = (short) x;
                        }
                        int iy = x * sizeZ + z;
                        if (y < minY[iy]) {
                            minY[iy] = (short) y;
                        }
                        if (y > maxY[iy]) {
                            maxY[iy] = (short) y;
                        }
                        int iz = x * sizeY + y;
                        if (z < minZ[iz]) {
                            minZ[iz] = (short) z;
                        }
                        if (z > maxZ[iz]) {
                            maxZ[iz] = (short) z;
                        }
                        bar &= bar - 1L;
                    }
                }
            }
            this.barrierCells = barriers;
            this.passableCells = passables;

            // --- pass 2: A = raw PASSABLE and barrier strictly on both sides of all three axes. ---
            long[][] bits = new long[pagesTotal][];
            int a = 0;
            for (int pi = 0; pi < pagesTotal; pi++) {
                byte st = states[pi];
                if (st == BinaryStarMap.ALL_BARRIER) {
                    continue;
                }
                int bx = (pi % pagesX) << 4;
                int rest = pi / pagesX;
                int bz = (rest % pagesZ) << 4;
                int by = (rest / pagesZ) << 4;
                if (!pageMayContainA(bx, by, bz, sizeX, sizeY, sizeZ,
                        minX, maxX, minY, maxY, minZ, maxZ)) {
                    continue;
                }
                long[] pageBits = null;
                if (st == BinaryStarMap.ALL_PASSABLE) {
                    for (int li = 0; li < 4096; li++) {
                        int x = bx + (li & 15);
                        int z = bz + ((li >>> 4) & 15);
                        int y = by + ((li >>> 8) & 15);
                        if (isStarClosedByExtrema(x, y, z, sizeY, sizeZ,
                                minX, maxX, minY, maxY, minZ, maxZ)) {
                            if (pageBits == null) {
                                pageBits = new long[64];
                            }
                            pageBits[li >>> 6] |= 1L << (li & 63);
                            a++;
                        }
                    }
                } else {
                    long[] words = mixed[pi];
                    for (int wi = 0; wi < 64; wi++) {
                        long pass = words[wi];
                        while (pass != 0L) {
                            int bit = Long.numberOfTrailingZeros(pass);
                            int li = (wi << 6) | bit;
                            int x = bx + (li & 15);
                            int z = bz + ((li >>> 4) & 15);
                            int y = by + ((li >>> 8) & 15);
                            if (isStarClosedByExtrema(x, y, z, sizeY, sizeZ,
                                    minX, maxX, minY, maxY, minZ, maxZ)) {
                                if (pageBits == null) {
                                    pageBits = new long[64];
                                }
                                pageBits[wi] |= 1L << bit;
                                a++;
                            }
                            pass &= pass - 1L;
                        }
                    }
                }
                bits[pi] = pageBits;
            }
            this.aBits = bits;
            this.aCount = a;

            // --- independent 6-neighbour BFS over the A bitset. ---
            long[][] visited = new long[pagesTotal][];
            List<long[]> compCells = new ArrayList<>();
            List<Boolean> compOpen = new ArrayList<>();
            for (int pi = 0; pi < pagesTotal; pi++) {
                long[] pageBits = bits[pi];
                if (pageBits == null) {
                    continue;
                }
                int bx = (pi % pagesX) << 4;
                int rest = pi / pagesX;
                int bz = (rest % pagesZ) << 4;
                int by = (rest / pagesZ) << 4;
                for (int wi = 0; wi < 64; wi++) {
                    long word = pageBits[wi];
                    while (word != 0L) {
                        int bit = Long.numberOfTrailingZeros(word);
                        word &= word - 1L;
                        int li = (wi << 6) | bit;
                        long[] vpage = visited[pi];
                        if (vpage != null && (vpage[wi] & (1L << bit)) != 0L) {
                            continue;
                        }
                        long start = BinaryStarMap.pack(bx + (li & 15), by + ((li >>> 8) & 15),
                                bz + ((li >>> 4) & 15));
                        if (vpage == null) {
                            vpage = new long[64];
                            visited[pi] = vpage;
                        }
                        vpage[wi] |= 1L << bit;
                        LongList cells = new LongList(64);
                        LongList queue = new LongList(64);
                        queue.add(start);
                        boolean boundaryOpen = false;
                        while (!queue.isEmpty()) {
                            long p = queue.removeLast();
                            int x = BinaryStarMap.px(p);
                            int y = BinaryStarMap.py(p);
                            int z = BinaryStarMap.pz(p);
                            for (int d = 0; d < 6; d++) {
                                int nx = x + DX[d];
                                int ny = y + DY[d];
                                int nz = z + DZ[d];
                                if (nx < 0 || ny < 0 || nz < 0 || nx >= sizeX || ny >= sizeY || nz >= sizeZ) {
                                    // Outside the finite domain is open vacuum: B_G is open.
                                    boundaryOpen = true;
                                    continue;
                                }
                                long n = BinaryStarMap.pack(nx, ny, nz);
                                int npi = (((ny >> 4) * pagesZ + (nz >> 4)) * pagesX) + (nx >> 4);
                                int nli = ((ny & 15) << 8) | ((nz & 15) << 4) | (nx & 15);
                                long[] nb = bits[npi];
                                boolean nIsA = nb != null && ((nb[nli >>> 6] >>> (nli & 63)) & 1L) != 0L;
                                if (nIsA) {
                                    long[] nbv = visited[npi];
                                    if (nbv == null) {
                                        nbv = new long[64];
                                        visited[npi] = nbv;
                                    }
                                    int vwi = nli >>> 6;
                                    long mask = 1L << (nli & 63);
                                    if ((nbv[vwi] & mask) == 0L) {
                                        nbv[vwi] |= mask;
                                        queue.add(n);
                                    }
                                } else if (passableRaw(nx, ny, nz)) {
                                    // Passable non-A neighbour: a cell of B_G => OPEN.
                                    boundaryOpen = true;
                                }
                            }
                            cells.add(p);
                        }
                        compCells.add(cells.toArray());
                        compOpen.add(boundaryOpen);
                    }
                }
            }

            // --- canonical group order + partition encoding (identical to currentPartition). ---
            int gn = compCells.size();
            Integer[] order = new Integer[gn];
            for (int i = 0; i < gn; i++) {
                order[i] = i;
                Arrays.sort(compCells.get(i));
            }
            Arrays.sort(order, (ia, ib) -> compareGroupCells(compCells.get(ia), compCells.get(ib)));
            long[][] gc = new long[gn][];
            boolean[] op = new boolean[gn];
            int openG = 0;
            int sealedG = 0;
            long openC = 0;
            long sealedC = 0;
            for (int i = 0; i < gn; i++) {
                int src = order[i];
                gc[i] = compCells.get(src);
                op[i] = compOpen.get(src);
                if (op[i]) {
                    openG++;
                    openC += gc[i].length;
                } else {
                    sealedG++;
                    sealedC += gc[i].length;
                }
            }
            this.groupCells = gc;
            this.open = op;
            this.groupCount = gn;
            this.openGroups = openG;
            this.sealedGroups = sealedG;
            this.openCells = openC;
            this.sealedCells = sealedC;
            this.partition = encodeCanonical(gc);
            LongLongMap c2g = new LongLongMap(Math.max(16, Math.min(a, 1 << 26)));
            for (int g = 0; g < gn; g++) {
                for (long p : gc[g]) {
                    c2g.put(p, g);
                }
            }
            this.cellToGroup = c2g;
        }

        /** Whether p is inside this map's finite domain. */
        public boolean contains(long p) {
            if ((p & ~0x3FFF_FFFFL) != 0L) {
                return false;
            }
            return BinaryStarMap.px(p) < sizeX && BinaryStarMap.py(p) < sizeY && BinaryStarMap.pz(p) < sizeZ;
        }

        /** Raw PASSABLE (from page bits), false for barriers and for out-of-domain positions. */
        public boolean isPassable(long p) {
            if (!contains(p)) {
                return false;
            }
            return passableRaw(BinaryStarMap.px(p), BinaryStarMap.py(p), BinaryStarMap.pz(p));
        }

        /** Independent A membership. */
        public boolean isA(long p) {
            if (!contains(p)) {
                return false;
            }
            int x = BinaryStarMap.px(p);
            int y = BinaryStarMap.py(p);
            int z = BinaryStarMap.pz(p);
            long[] b = aBits[pageIndex(x, y, z)];
            if (b == null) {
                return false;
            }
            int li = ((y & 15) << 8) | ((z & 15) << 4) | (x & 15);
            return (b[li >>> 6] & (1L << (li & 63))) != 0L;
        }

        /** Independent group id of an A cell, or -1 if p is not an oracle A cell. */
        public int groupOf(long p) {
            if (!contains(p)) {
                return -1;
            }
            return (int) cellToGroup.get(p, -1L);
        }

        public int sizeOf(int g) {
            return (g >= 0 && g < groupCells.length) ? groupCells[g].length : 0;
        }

        public boolean isOpen(int g) {
            return g >= 0 && g < open.length && open[g];
        }

        /** Copy of the sorted A cells of group g (empty for an invalid id). */
        public long[] members(int g) {
            if (g < 0 || g >= groupCells.length) {
                return new long[0];
            }
            return groupCells[g].clone();
        }

        private boolean passableRaw(int x, int y, int z) {
            if (x < 0 || y < 0 || z < 0 || x >= sizeX || y >= sizeY || z >= sizeZ) {
                return false;
            }
            int pi = pageIndex(x, y, z);
            byte st = pageStates[pi];
            if (st == BinaryStarMap.ALL_BARRIER) {
                return false;
            }
            if (st == BinaryStarMap.ALL_PASSABLE) {
                return true;
            }
            int li = ((y & 15) << 8) | ((z & 15) << 4) | (x & 15);
            return (mixedWords[pi][li >>> 6] & (1L << (li & 63))) != 0L;
        }

        private int pageIndex(int x, int y, int z) {
            return (((y >> 4) * pagesZ + (z >> 4)) * pagesX) + (x >> 4);
        }
    }

    // ------------------------------------------------------------------
    // audit
    // ------------------------------------------------------------------

    /** Result of a full independent audit. */
    public static final class AuditResult {
        public boolean ok = true;
        /**
         * Number of problem entries recorded. The {@link #problems} list is capped at
         * {@link #MAX_REPORTED_PROBLEMS}, and high-cardinality per-cell/per-group categories only
         * record their first few messages, so use the dedicated counters below (missingACells,
         * verdictMismatches, contribCacheMismatches, ...) for exact totals.
         */
        public int problemCount;
        public final List<String> problems = new ArrayList<>();
        public final Oracle oracle;
        public long elapsedNanos;

        // --- A membership / group structure ---
        public int oracleACount;
        public int engineACount;
        public int engineIndexACount;
        public int oracleGroupCount;
        public int oracleOpenGroups;
        public int oracleSealedGroups;
        public long oracleOpenCells;
        public long oracleSealedCells;
        public int engineGroupCount;
        public int engineActiveGroups;
        public long missingACells;
        public long extraACells;
        public long extraIndexACells;
        public long ungroupedIndexACells;
        public int missingOracleGroups;
        public int splitOracleGroups;
        public int spanningEngineGroups;
        public int extraEngineGroups;
        public int groupSizeMismatches;
        public int memberMismatches;

        // --- verdicts and caches ---
        public int verdictsChecked;
        public int verdictMismatches;
        public int cachedVerdictsChecked;
        public int cachedVerdictMismatches;
        public long contribCacheChecked;
        public long contribCacheUnknown;
        public long contribCacheMismatches;
        public long staleContribNonACells;
        public long contribCachePagesChecked;

        // --- other invariants ---
        public boolean mapCountersConsistent;
        public boolean currentPartitionEqual;
        public int enginePartitionLength;
        public int oraclePartitionLength;

        private AuditResult(Oracle oracle) {
            this.oracle = oracle;
        }

        public long elapsedMillis() {
            return elapsedNanos / 1_000_000L;
        }

        public String summary() {
            return "AuditResult[ok=" + ok + ", problems=" + problemCount
                    + ", elapsedMs=" + String.format(java.util.Locale.ROOT, "%.3f", elapsedNanos / 1_000_000.0)
                    + ", A[oracle=" + oracleACount + ", engine=" + engineACount + ", index=" + engineIndexACount + "]"
                    + ", groups[oracle=" + oracleGroupCount + ", engineIds=" + engineGroupCount
                    + ", engineActive=" + engineActiveGroups + ", open=" + oracle.openGroups
                    + ", sealed=" + oracle.sealedGroups + "]"
                    + ", missingA=" + missingACells + ", extraA=" + extraACells
                    + ", indexExtra=" + extraIndexACells + ", indexUngrouped=" + ungroupedIndexACells
                    + ", missingGroups=" + missingOracleGroups + ", splitGroups=" + splitOracleGroups
                    + ", spanningGroups=" + spanningEngineGroups + ", extraGroups=" + extraEngineGroups
                    + ", groupSizeMismatches=" + groupSizeMismatches + ", memberMismatches=" + memberMismatches
                    + ", verdict[checked=" + verdictsChecked + ", mismatches=" + verdictMismatches + "]"
                    + ", cached[checked=" + cachedVerdictsChecked + ", mismatches=" + cachedVerdictMismatches + "]"
                    + ", contrib[pages=" + contribCachePagesChecked + ", known=" + contribCacheChecked
                    + ", unknown=" + contribCacheUnknown + ", mismatches=" + contribCacheMismatches
                    + ", staleNonA=" + staleContribNonACells + "]"
                    + ", mapCounters=" + mapCountersConsistent
                    + ", partitionEqual=" + currentPartitionEqual
                    + ", partitionLen[engine=" + enginePartitionLength + ", oracle=" + oraclePartitionLength + "]]";
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder(summary());
            if (!problems.isEmpty()) {
                sb.append(System.lineSeparator());
                for (String p : problems) {
                    sb.append("  - ").append(p).append(System.lineSeparator());
                }
                if (problemCount > problems.size()) {
                    sb.append("  ... ").append(problemCount - problems.size()).append(" more problem(s) not listed")
                            .append(System.lineSeparator());
                }
            }
            return sb.toString();
        }

        private void add(String problem) {
            ok = false;
            problemCount++;
            if (problems.size() < MAX_REPORTED_PROBLEMS) {
                problems.add(problem);
            }
        }
    }

    private static final class Hooks {
        final boolean available;
        final String error;
        final AIndex index;
        final boolean[] openValid;
        final boolean[] openFlag;

        Hooks(AIndex index, boolean[] openValid, boolean[] openFlag) {
            this.available = true;
            this.error = null;
            this.index = index;
            this.openValid = openValid;
            this.openFlag = openFlag;
        }

        Hooks(String error) {
            this.available = false;
            this.error = error;
            this.index = null;
            this.openValid = null;
            this.openFlag = null;
        }
    }

    private static Hooks readHooks(SealEngine engine) {
        try {
            AIndex index = (AIndex) readField(engine, "a");
            boolean[] openValid = (boolean[]) readField(engine, "openValid");
            boolean[] openFlag = (boolean[]) readField(engine, "openFlag");
            if (index == null || openValid == null || openFlag == null) {
                return new Hooks("one of a/openValid/openFlag is null");
            }
            return new Hooks(index, openValid, openFlag);
        } catch (Exception e) {
            return new Hooks(e.toString());
        }
    }

    private static Object readField(Object target, String name) throws ReflectiveOperationException {
        Class<?> c = target.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static AuditResult auditLocked(SealEngine engine) {
        long t0 = System.nanoTime();
        Hooks hooks = readHooks(engine);
        // Snapshot the verdict cache BEFORE any isOpen() call (isOpen lazily fills the cache).
        boolean[] preValid = hooks.available ? hooks.openValid.clone() : null;
        boolean[] preFlag = hooks.available ? hooks.openFlag.clone() : null;

        Oracle oracle = new Oracle(engine.map());
        AuditResult r = new AuditResult(oracle);
        r.oracleACount = oracle.aCount;
        r.oracleGroupCount = oracle.groupCount;
        r.oracleOpenGroups = oracle.openGroups;
        r.oracleSealedGroups = oracle.sealedGroups;
        r.oracleOpenCells = oracle.openCells;
        r.oracleSealedCells = oracle.sealedCells;

        if (!hooks.available) {
            r.add("cannot read SealEngine private caches via reflection (openValid/openFlag/AIndex): "
                    + hooks.error + "; cached-verdict, A-index and c(p) checks are unavailable");
        }

        BinaryStarMap map = engine.map();
        long mapBarrier = map.barrierCount();
        long mapPassable = map.passableCount();
        r.mapCountersConsistent = mapBarrier == oracle.barrierCells && mapPassable == oracle.passableCells;
        if (!r.mapCountersConsistent) {
            r.add("map barrier/passable counters disagree with raw page bits: barrierCount=" + mapBarrier
                    + " expected=" + oracle.barrierCells + ", passableCount=" + mapPassable
                    + " expected=" + oracle.passableCells);
        }

        // --- engine public group view ---
        List<Integer> gids = engine.groupIds();
        int gn = gids.size();
        r.engineActiveGroups = engine.activeGroups();
        r.engineGroupCount = gn;
        r.engineACount = engine.aCount();
        if (r.engineACount != oracle.aCount) {
            r.add("engine A count mismatch: aCount()=" + r.engineACount
                    + " but independent oracle A=" + oracle.aCount);
        }
        if (r.engineActiveGroups != gn) {
            r.add("activeGroups()=" + r.engineActiveGroups + " but groupIds() has " + gn + " entries");
        }
        if (oracle.groupCount != gn) {
            r.add("group count mismatch: independent oracle groups=" + oracle.groupCount
                    + " but engine groupIds()=" + gn);
        }

        long[][] membersByGroup = new long[gn][];
        long totalMembers = 0;
        for (int i = 0; i < gn; i++) {
            int g = gids.get(i);
            long[] m = engine.groupMembers(g);
            membersByGroup[i] = m;
            totalMembers += m.length;
        }

        LongLongMap cellToEngine = new LongLongMap(Math.max(16, (int) Math.min(totalMembers, 1L << 26)));
        for (int i = 0; i < gn; i++) {
            int g = gids.get(i);
            long[] m = membersByGroup[i];
            int sz = engine.sizeOf(g);
            if (sz != m.length) {
                r.memberMismatches++;
                r.add("engine.groupMembers(" + g + ").length=" + m.length + " but sizeOf(" + g + ")=" + sz);
            }
            if (sz <= 0) {
                r.memberMismatches++;
                r.add("groupIds() lists g" + g + " with sizeOf=" + sz);
            }
            for (long p : m) {
                if (!engine.isA(p)) {
                    r.memberMismatches++;
                    r.add("engine group g" + g + " member " + fmt(p) + " is not reported A by engine.isA");
                }
                int go = engine.groupOf(p);
                if (go != g) {
                    r.memberMismatches++;
                    r.add("engine group g" + g + " member " + fmt(p) + " has groupOf=" + go);
                }
                long prev = cellToEngine.get(p, -1L);
                if (prev >= 0) {
                    r.memberMismatches++;
                    r.add("engine A cell " + fmt(p) + " appears in both g" + prev + " and g" + g);
                } else {
                    cellToEngine.put(p, g);
                }
            }
        }

        // --- A set: missing from engine groups / extra in engine groups ---
        LongList sample = new LongList(SAMPLE_CELLS);
        long missingA = 0;
        for (int og = 0; og < oracle.groupCount; og++) {
            for (long p : oracle.groupCells[og]) {
                if (cellToEngine.get(p, -1L) < 0) {
                    missingA++;
                    if (sample.size() < SAMPLE_CELLS) {
                        sample.add(p);
                    }
                }
            }
        }
        r.missingACells = missingA;
        if (missingA > 0) {
            r.add("independent oracle A cells missing from engine groups: " + missingA
                    + " (samples: " + cellSample(sample) + ")");
        }
        sample.clear();
        long extraA = 0;
        for (int i = 0; i < gn; i++) {
            for (long p : membersByGroup[i]) {
                if (!oracle.isA(p)) {
                    extraA++;
                    if (sample.size() < SAMPLE_CELLS) {
                        sample.add(p);
                    }
                }
            }
        }
        r.extraACells = extraA;
        if (extraA > 0) {
            r.add("engine group A members absent from independent map oracle: " + extraA
                    + " (samples: " + cellSample(sample) + ")");
        }

        // --- map oracle groups <-> engine group ids ---
        int[] oracleToEngine = new int[oracle.groupCount];
        Arrays.fill(oracleToEngine, -1);
        for (int og = 0; og < oracle.groupCount; og++) {
            int first = -1;
            boolean multiple = false;
            for (long p : oracle.groupCells[og]) {
                int eg = (int) cellToEngine.get(p, -1L);
                if (eg < 0) {
                    continue;
                }
                if (first < 0) {
                    first = eg;
                } else if (first != eg) {
                    multiple = true;
                    break;
                }
            }
            if (first < 0) {
                oracleToEngine[og] = -1;
                r.missingOracleGroups++;
                if (r.missingOracleGroups <= MAX_MESSAGES_PER_CATEGORY) {
                    r.add("independent oracle group #" + og + " (size=" + oracle.sizeOf(og)
                            + ", first=" + fmt(oracle.groupCells[og][0]) + ") has no engine group covering its A cells");
                }
            } else if (multiple) {
                oracleToEngine[og] = -2;
                r.splitOracleGroups++;
                if (r.splitOracleGroups <= MAX_MESSAGES_PER_CATEGORY) {
                    r.add("independent oracle group #" + og + " (size=" + oracle.sizeOf(og)
                            + ", first=" + fmt(oracle.groupCells[og][0])
                            + ") is split across multiple engine groups");
                }
            } else {
                oracleToEngine[og] = first;
            }
        }

        int[] engineToOracle = new int[gn];
        Arrays.fill(engineToOracle, -1);
        for (int i = 0; i < gn; i++) {
            int g = gids.get(i);
            long[] m = membersByGroup[i];
            int first = -1;
            boolean multiple = false;
            for (long p : m) {
                int og = oracle.groupOf(p);
                if (og < 0) {
                    continue;
                }
                if (first < 0) {
                    first = og;
                } else if (first != og) {
                    multiple = true;
                    break;
                }
            }
            if (first < 0) {
                engineToOracle[i] = -1;
                r.extraEngineGroups++;
                if (r.extraEngineGroups <= MAX_MESSAGES_PER_CATEGORY) {
                    r.add("engine group g" + g + " (size=" + m.length
                            + ") contains no independent oracle A cells");
                }
            } else if (multiple) {
                engineToOracle[i] = -2;
                r.spanningEngineGroups++;
                if (r.spanningEngineGroups <= MAX_MESSAGES_PER_CATEGORY) {
                    r.add("engine group g" + g + " (size=" + m.length
                            + ") spans multiple independent oracle groups");
                }
            } else {
                engineToOracle[i] = first;
                int oracleSize = oracle.sizeOf(first);
                if (oracleToEngine[first] != g || m.length != oracleSize) {
                    r.groupSizeMismatches++;
                    if (r.groupSizeMismatches <= MAX_MESSAGES_PER_CATEGORY) {
                        r.add("engine group g" + g + " does not match independent oracle group #" + first
                                + ": groupMembers=" + m.length + ", sizeOf=" + engine.sizeOf(g)
                                + ", oracleSize=" + oracleSize + ", oracleCoversEngineGroup="
                                + (oracleToEngine[first] == g));
                    }
                }
            }
        }

        // --- per-group verdicts + verdict cache snapshot ---
        for (int i = 0; i < gn; i++) {
            int g = gids.get(i);
            long[] m = membersByGroup[i];
            int og = engineToOracle[i];
            boolean expected = og >= 0 ? oracle.open[og] : boundaryOpenForMembers(oracle, m);
            r.verdictsChecked++;

            if (hooks.available && preValid != null) {
                if (g >= preValid.length || g >= preFlag.length) {
                    r.cachedVerdictMismatches++;
                    if (r.cachedVerdictMismatches <= MAX_MESSAGES_PER_CATEGORY) {
                        r.add("verdict cache arrays are shorter than engine group id g" + g);
                    }
                } else {
                    r.cachedVerdictsChecked++;
                    boolean valid = preValid[g];
                    boolean flag = preFlag[g];
                    if (valid && flag != expected) {
                        r.cachedVerdictMismatches++;
                        if (r.cachedVerdictMismatches <= MAX_MESSAGES_PER_CATEGORY) {
                            r.add("cached verdict mismatch at g" + g + ": openValid=true openFlag=" + flag
                                    + " but independent BFS verdict is " + (expected ? "OPEN" : "SEALED")
                                    + " (groupMembers=" + m.length + ")");
                        }
                    }
                    if (!valid && flag) {
                        r.cachedVerdictMismatches++;
                        if (r.cachedVerdictMismatches <= MAX_MESSAGES_PER_CATEGORY) {
                            r.add("stale verdict cache flag at g" + g + ": openValid=false but openFlag=true");
                        }
                    }
                    boolean publicCached = engine.verdictCached(g);
                    if (publicCached != valid) {
                        r.cachedVerdictMismatches++;
                        if (r.cachedVerdictMismatches <= MAX_MESSAGES_PER_CATEGORY) {
                            r.add("verdictCached(" + g + ")=" + publicCached
                                    + " disagrees with cached openValid=" + valid);
                        }
                    }
                }
            }

            boolean actual = engine.isOpen(g);
            if (actual != expected) {
                r.verdictMismatches++;
                if (r.verdictMismatches <= 20) {
                    r.add("engine.isOpen(g=" + g + ")=" + actual + " but independent BFS says "
                            + (expected ? "OPEN" : "SEALED") + " (groupMembers=" + m.length
                            + ", engineSize=" + engine.sizeOf(g) + ")");
                }
            } else if (hooks.available && g < hooks.openValid.length && g < hooks.openFlag.length) {
                // isOpen must have produced (or preserved) a valid, correct cache entry.
                if (!hooks.openValid[g] || hooks.openFlag[g] != expected) {
                    r.cachedVerdictMismatches++;
                    if (r.cachedVerdictMismatches <= MAX_MESSAGES_PER_CATEGORY) {
                        r.add("engine.isOpen(g=" + g + ") left an invalid/incorrect cache: openValid="
                                + hooks.openValid[g] + " openFlag=" + hooks.openFlag[g]
                                + " expected openValid=true openFlag=" + expected);
                    }
                }
            }
        }

        // --- currentPartition() canonical encoding ---
        long[] cur = engine.currentPartition();
        r.enginePartitionLength = cur.length;
        r.oraclePartitionLength = oracle.partition.length;
        r.currentPartitionEqual = Arrays.equals(cur, oracle.partition);
        if (!r.currentPartitionEqual) {
            int lim = Math.min(cur.length, oracle.partition.length);
            int firstDiff = -1;
            for (int i = 0; i < lim; i++) {
                if (cur[i] != oracle.partition[i]) {
                    firstDiff = i;
                    break;
                }
            }
            r.add("engine.currentPartition() differs from independent map oracle: engineLen=" + cur.length
                    + ", oracleLen=" + oracle.partition.length + ", firstDiffIndex=" + firstDiff
                    + (firstDiff >= 0 ? " (engine=" + cur[firstDiff] + ", oracle=" + oracle.partition[firstDiff] + ")" : ""));
        }

        // --- private AIndex membership + dense-page c(p) contribution cache ---
        if (hooks.available) {
            AIndex idx = hooks.index;
            r.engineIndexACount = idx.size();
            if (r.engineIndexACount != r.engineACount) {
                r.add("AIndex.size()=" + r.engineIndexACount + " but aCount()=" + r.engineACount);
            }
            final long[] idxCounts = new long[3]; // entries, extra vs oracle, oracle-A but ungrouped
            final LongList extraIdx = new LongList(SAMPLE_CELLS);
            final LongList ungroupedIdx = new LongList(SAMPLE_CELLS);
            final int[] contribMessages = {0};
            idx.forEach((p, v) -> {
                idxCounts[0]++;
                boolean oracleA = oracle.isA(p);
                if (!oracleA) {
                    idxCounts[1]++;
                    if (extraIdx.size() < SAMPLE_CELLS) {
                        extraIdx.add(p);
                    }
                } else {
                    long eg = cellToEngine.get(p, -1L);
                    if (eg < 0) {
                        idxCounts[2]++;
                        if (ungroupedIdx.size() < SAMPLE_CELLS) {
                            ungroupedIdx.add(p);
                        }
                    }
                    int page = idx.pageOf(p);
                    if (idx.hasContribCache(page)) {
                        int cached = idx.getContrib(p);
                        if (cached < 0) {
                            r.contribCacheUnknown++;
                        } else {
                            r.contribCacheChecked++;
                            int expectedC = expectedContribution(oracle, p);
                            if (cached != expectedC) {
                                r.contribCacheMismatches++;
                                if (contribMessages[0]++ < MAX_MESSAGES_PER_CATEGORY) {
                                    r.add("stale c(p) contribution cache at " + fmt(p) + " (g=" + eg
                                            + "): cached=" + cached + " expected=" + expectedC);
                                }
                            }
                        }
                    }
                }
                return true;
            });
            r.extraIndexACells = idxCounts[1];
            if (r.extraIndexACells > 0) {
                r.add("AIndex entries absent from independent map oracle: " + r.extraIndexACells
                        + " (samples: " + cellSample(extraIdx) + ")");
            }
            r.ungroupedIndexACells = idxCounts[2];
            if (r.ungroupedIndexACells > 0) {
                r.add("AIndex cells that belong to no live engine group: " + r.ungroupedIndexACells
                        + " (samples: " + cellSample(ungroupedIdx) + ")");
            }
            if (idxCounts[0] != r.engineACount) {
                r.add("AIndex.forEach visited " + idxCounts[0] + " entries but aCount()=" + r.engineACount);
            }

            // Non-A slots of dense pages must not retain a computed c(p) value.
            int nonAMessages = 0;
            for (int page = 0; page < oracle.pagesTotal; page++) {
                if (!idx.hasContribCache(page)) {
                    continue;
                }
                long[] dense = idx.densePage(page);
                if (dense == null) {
                    continue;
                }
                r.contribCachePagesChecked++;
                int bx = (page % oracle.pagesX) << 4;
                int rest = page / oracle.pagesX;
                int bz = (rest % oracle.pagesZ) << 4;
                int by = (rest / oracle.pagesZ) << 4;
                for (int li = 0; li < 4096; li++) {
                    if (dense[li] != -1L) {
                        continue;
                    }
                    long p = BinaryStarMap.pack(bx + (li & 15), by + ((li >>> 8) & 15),
                            bz + ((li >>> 4) & 15));
                    int cached = idx.getContrib(p);
                    if (cached != -1) {
                        r.staleContribNonACells++;
                        if (nonAMessages++ < MAX_MESSAGES_PER_CATEGORY) {
                            r.add("stale c(p) contribution cache on non-A cell " + fmt(p)
                                    + ": cached=" + cached + " expected=-1");
                        }
                    }
                }
            }
        }

        r.elapsedNanos = System.nanoTime() - t0;
        return r;
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    /**
     * Necessary page-level filter for the A scan: for a page to contain a star-closed passable
     * cell, each of its axis-line families must have at least one line with a barrier strictly on
     * both sides of the page's coordinate interval. Purely derived from the independently computed
     * extrema; it only skips pages that provably cannot contain A.
     */
    private static boolean pageMayContainA(int bx, int by, int bz, int sx, int sy, int sz,
                                           short[] minX, short[] maxX, short[] minY, short[] maxY,
                                           short[] minZ, short[] maxZ) {
        boolean ok = false;
        for (int ly = 0; ly < 16 && !ok; ly++) {
            int y = by + ly;
            for (int lz = 0; lz < 16; lz++) {
                int z = bz + lz;
                int idx = y * sz + z;
                if (minX[idx] < bx + 15 && maxX[idx] > bx) {
                    ok = true;
                    break;
                }
            }
        }
        if (!ok) {
            return false;
        }
        ok = false;
        for (int lx = 0; lx < 16 && !ok; lx++) {
            int x = bx + lx;
            for (int lz = 0; lz < 16; lz++) {
                int z = bz + lz;
                int idx = x * sz + z;
                if (minY[idx] < by + 15 && maxY[idx] > by) {
                    ok = true;
                    break;
                }
            }
        }
        if (!ok) {
            return false;
        }
        ok = false;
        for (int lx = 0; lx < 16 && !ok; lx++) {
            int x = bx + lx;
            for (int ly = 0; ly < 16; ly++) {
                int y = by + ly;
                int idx = x * sy + y;
                if (minZ[idx] < bz + 15 && maxZ[idx] > bz) {
                    ok = true;
                    break;
                }
            }
        }
        return ok;
    }

    private static boolean isStarClosedByExtrema(int x, int y, int z, int sy, int sz,
                                                 short[] minX, short[] maxX, short[] minY, short[] maxY,
                                                 short[] minZ, short[] maxZ) {
        int ix = y * sz + z;
        if (!(x > minX[ix] && x < maxX[ix])) {
            return false;
        }
        int iy = x * sz + z;
        if (!(y > minY[iy] && y < maxY[iy])) {
            return false;
        }
        int iz = x * sy + y;
        return z > minZ[iz] && z < maxZ[iz];
    }

    private static int compareGroupCells(long[] x, long[] y) {
        int c = Integer.compare(x.length, y.length);
        if (c != 0) {
            return c;
        }
        for (int i = 0; i < x.length; i++) {
            c = Long.compare(x[i], y[i]);
            if (c != 0) {
                return c;
            }
        }
        return 0;
    }

    /** Exact copy of SealEngine.encodeCanonical's encoding. */
    private static long[] encodeCanonical(long[][] groups) {
        long[][] sorted = groups.clone();
        Arrays.sort(sorted, SealEngineAudit::compareGroupCells);
        int total = 0;
        for (long[] g : sorted) {
            total += g.length;
        }
        long[] out = new long[total + sorted.length];
        int n = 0;
        for (long[] g : sorted) {
            out[n++] = g.length;
            System.arraycopy(g, 0, out, n, g.length);
            n += g.length;
        }
        return out;
    }

    /**
     * Independent B_G test for an arbitrary engine group member list: any 6-neighbour that is
     * out of domain or raw-PASSABLE and not an oracle A cell makes the group OPEN.
     */
    private static boolean boundaryOpenForMembers(Oracle oracle, long[] members) {
        for (long p : members) {
            int x = BinaryStarMap.px(p);
            int y = BinaryStarMap.py(p);
            int z = BinaryStarMap.pz(p);
            for (int d = 0; d < 6; d++) {
                int nx = x + DX[d];
                int ny = y + DY[d];
                int nz = z + DZ[d];
                if (nx < 0 || ny < 0 || nz < 0 || nx >= oracle.sizeX || ny >= oracle.sizeY || nz >= oracle.sizeZ) {
                    return true;
                }
                long n = BinaryStarMap.pack(nx, ny, nz);
                if (oracle.isPassable(n) && !oracle.isA(n)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Engine c(p) meaning: number of out-of-domain or raw-PASSABLE non-A 6-neighbours. */
    private static int expectedContribution(Oracle oracle, long p) {
        int x = BinaryStarMap.px(p);
        int y = BinaryStarMap.py(p);
        int z = BinaryStarMap.pz(p);
        int c = 0;
        if (x == 0) {
            c++;
        } else if (oracle.isPassable(p - 1L) && !oracle.isA(p - 1L)) {
            c++;
        }
        if (x + 1 >= oracle.sizeX) {
            c++;
        } else if (oracle.isPassable(p + 1L) && !oracle.isA(p + 1L)) {
            c++;
        }
        if (y == 0) {
            c++;
        } else if (oracle.isPassable(p - (1L << 20)) && !oracle.isA(p - (1L << 20))) {
            c++;
        }
        if (y + 1 >= oracle.sizeY) {
            c++;
        } else if (oracle.isPassable(p + (1L << 20)) && !oracle.isA(p + (1L << 20))) {
            c++;
        }
        if (z == 0) {
            c++;
        } else if (oracle.isPassable(p - (1L << 10)) && !oracle.isA(p - (1L << 10))) {
            c++;
        }
        if (z + 1 >= oracle.sizeZ) {
            c++;
        } else if (oracle.isPassable(p + (1L << 10)) && !oracle.isA(p + (1L << 10))) {
            c++;
        }
        return c;
    }

    private static String fmt(long p) {
        return "(" + BinaryStarMap.px(p) + "," + BinaryStarMap.py(p) + "," + BinaryStarMap.pz(p) + ")";
    }

    private static String cellSample(LongList cells) {
        if (cells.size() == 0) {
            return "none";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(fmt(cells.get(i)));
        }
        return sb.toString();
    }
}
