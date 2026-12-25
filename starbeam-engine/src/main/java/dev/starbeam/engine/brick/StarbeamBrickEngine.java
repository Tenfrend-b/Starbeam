package dev.starbeam.engine.brick;

import com.github.btrekkie.connectivity.Augmentation;
import com.github.btrekkie.connectivity.ConnGraph;
import com.github.btrekkie.connectivity.ConnVertex;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * Starbeam's compact Brick-HDT airtightness core for one cubic voxel world.
 *
 * <p>Adapted from the 2026-12-24 airtight-engine prototype and extended inside Starbeam with
 * lazy two-level sub-brick summaries (16^3 sub-bricks inside the 32^3 top bricks), allocation-free
 * hot-path composition buffers and parallel initial brick labelling. The top-level brick/HDT
 * design is credited to that prototype; the HDT libraries are MIT-licensed (see
 * {@code THIRD_PARTY_NOTICES-brick-hdt.md}).</p>
 *
 * <p>The world is partitioned into b^3 bricks. Each brick is replaced by an exact
 * "port connectivity" signature; a fully dynamic HDT graph maintains connectivity between those
 * signatures. A global counter tracks how many graph components do not touch the boundary of the
 * world. That counter is the answer to "does any airtight void exist?".</p>
 *
 * <p>This engine is single-threaded and mutable. A successful {@link #setBlock} is committed
 * before it returns; the version number changes only when the world actually changes. Queries
 * never rescan the world.</p>
 */
public final class StarbeamBrickEngine {
    public static final int DEFAULT_BRICK_SIZE = 32;
    /**
     * Default sub-brick edge for lazy two-level summaries. Set the system property
     * {@code starbeam.brick.subBrickSize=0} to use direct top-brick recomputation.
     */
    public static final int DEFAULT_SUB_BRICK_SIZE =
            Integer.getInteger("starbeam.brick.subBrickSize", 16);

    public static final int NEG_X = 0;
    public static final int POS_X = 1;
    public static final int NEG_Y = 2;
    public static final int POS_Y = 3;
    public static final int NEG_Z = 4;
    public static final int POS_Z = 5;
    private static final int[] DIR_X = {-1, 1, 0, 0, 0, 0};
    private static final int[] DIR_Y = {0, 0, -1, 1, 0, 0};
    private static final int[] DIR_Z = {0, 0, 0, 0, -1, 1};
    private static final int[] POSITIVE_DIRS = {POS_X, POS_Y, POS_Z};

    private static final Augmentation AUGMENTATION = ComponentState::combine;

    public static final class UpdateResult {
        public final boolean changed;
        public final boolean airtightBefore;
        public final boolean airtightAfter;
        public final long sealedComponentsBefore;
        public final long sealedComponentsAfter;
        public final long version;

        private UpdateResult(boolean changed, boolean airtightBefore, boolean airtightAfter,
                             long sealedComponentsBefore, long sealedComponentsAfter, long version) {
            this.changed = changed;
            this.airtightBefore = airtightBefore;
            this.airtightAfter = airtightAfter;
            this.sealedComponentsBefore = sealedComponentsBefore;
            this.sealedComponentsAfter = sealedComponentsAfter;
            this.version = version;
        }
    }

    /** One voxel change inside a batch transaction. */
    public record BlockEdit(int x, int y, int z, boolean solid) {
    }

    public static final class BatchResult {
        public final int changedCells;
        public final int affectedBricks;
        public final int summaryChangedBricks;
        public final boolean airtightBefore;
        public final boolean airtightAfter;
        public final long sealedComponentsBefore;
        public final long sealedComponentsAfter;
        public final long version;

        private BatchResult(int changedCells, int affectedBricks, int summaryChangedBricks,
                            boolean airtightBefore, boolean airtightAfter,
                            long sealedComponentsBefore, long sealedComponentsAfter, long version) {
            this.changedCells = changedCells;
            this.affectedBricks = affectedBricks;
            this.summaryChangedBricks = summaryChangedBricks;
            this.airtightBefore = airtightBefore;
            this.airtightAfter = airtightAfter;
            this.sealedComponentsBefore = sealedComponentsBefore;
            this.sealedComponentsAfter = sealedComponentsAfter;
            this.version = version;
        }
    }

    public record Stats(int side, int brickSize, int bricks, int bricksPerAxis,
                        long solidCells, long airCells, long localComponents,
                        long graphVertices, long graphEdges, long sealedComponents,
                        long version) {
        @Override
        public String toString() {
            return "Stats{side=" + side + ", brickSize=" + brickSize + ", bricks=" + bricks
                    + ", solidCells=" + solidCells + ", airCells=" + airCells
                    + ", localComponents=" + localComponents + ", graphVertices=" + graphVertices
                    + ", graphEdges=" + graphEdges + ", sealedComponents=" + sealedComponents
                    + ", version=" + version + '}';
        }
    }

    private final int side;
    private final int brickSize;
    private final int bricksPerAxis;
    private final int brickCount;
    private final int cellsPerBrick;
    private final int wordsPerBrick;
    private final int faceArea;
    private final int totalPorts;
    private final SolidBitmap bitmap;

    private final int[][] neighbors = new int[6][];
    private final int[][] faceCells = new int[6][];
    private final byte[] faceMask;
    private final byte[] outsideMask;

    private final int[] scratchLabels;
    private final int[] scratchQueue;
    private final byte[] scratchExterior;
    private final int[] scratchCounts;
    private final int[] scratchOffsets;
    private final int[] ownerScratchA;
    private final int[] ownerScratchB;
    private final LongSet pairScratch;

    private final PortSet fullPortSet;
    private final BrickSummary emptySummary = BrickSummary.empty();
    private final BrickSummary[] summaries;
    private final EngineVertex[][] vertices;
    private final ConnGraph graph = new ConnGraph(AUGMENTATION);
    private final LongSet edges = new LongSet(1024);
    private final int subBrickSize;
    private final SubBrickSupport subSupport;
    private SubBrickSupport.SubSummary[][] subSummaries;

    private long nextVertexId = 1L;
    private long activeVertexCount;
    private long sealedComponents;
    private long version;

    public StarbeamBrickEngine(int side) {
        this(side, DEFAULT_BRICK_SIZE, WorldInitializer.EMPTY);
    }

    public StarbeamBrickEngine(int side, int brickSize) {
        this(side, brickSize, WorldInitializer.EMPTY);
    }

    public static StarbeamBrickEngine create(int side, int brickSize, WorldInitializer initializer) {
        return new StarbeamBrickEngine(side, brickSize, defaultSubFor(brickSize), initializer);
    }

    /** Explicitly selects the sub-brick edge (pass 0 or brickSize to disable two-level updates). */
    public static StarbeamBrickEngine create(int side, int brickSize, int subBrickSize,
                                             WorldInitializer initializer) {
        return new StarbeamBrickEngine(side, brickSize, subBrickSize, initializer);
    }

    /** Explicit sub-brick factory that also enables two-level updates on tiny test worlds. */
    public static StarbeamBrickEngine createWithSubBricks(int side, int brickSize, int subBrickSize,
                                                          WorldInitializer initializer) {
        return new StarbeamBrickEngine(side, brickSize, subBrickSize, true, initializer);
    }

    public static StarbeamBrickEngine create(int side, WorldInitializer initializer) {
        return new StarbeamBrickEngine(side, DEFAULT_BRICK_SIZE,
                defaultSubFor(DEFAULT_BRICK_SIZE), initializer);
    }

    /** Edge length of the lazily materialised sub-bricks, or 0 when two-level updates are off. */
    public int subBrickSize() {
        return subBrickSize;
    }

    /**
     * Validation hook: every materialised sub-brick grid must compose to the exact current top
     * summary, and that composed summary must equal a direct top-brick relabelling. Intended for
     * tests and diagnostics; it never runs on the update path.
     */
    public synchronized boolean debugValidateSubSummaries() {
        if (subSupport == null) {
            return true;
        }
        for (int b = 0; b < brickCount; b++) {
            SubBrickSupport.SubSummary[] subs = subSummaries[b];
            if (subs == null) {
                continue;
            }
            BrickSummary composed = subSupport.compose(subs, outsideMask[b] & 0xff);
            if (!composed.equalsSummary(summaries[b])) {
                return false;
            }
            if (!composed.equalsSummary(computeSummary(b))) {
                return false;
            }
        }
        return true;
    }

    private static int defaultSubFor(int brickSize) {
        int configured = DEFAULT_SUB_BRICK_SIZE;
        if (configured <= 1 || configured >= brickSize || brickSize % configured != 0
                || (configured & (configured - 1)) != 0) {
            return 0;
        }
        return configured;
    }

    private StarbeamBrickEngine(int side, int brickSize, WorldInitializer initializer) {
        this(side, brickSize, defaultSubFor(brickSize), initializer);
    }

    private StarbeamBrickEngine(int side, int brickSize, int subBrickSize,
                                WorldInitializer initializer) {
        this(side, brickSize, subBrickSize, false, initializer);
    }

    private StarbeamBrickEngine(int side, int brickSize, int subBrickSize, boolean forceSub,
                                WorldInitializer initializer) {
        validateGeometry(side, brickSize);
        this.side = side;
        this.brickSize = brickSize;
        this.bricksPerAxis = side / brickSize;
        this.brickCount = bricksPerAxis * bricksPerAxis * bricksPerAxis;
        this.cellsPerBrick = brickSize * brickSize * brickSize;
        this.wordsPerBrick = (cellsPerBrick + 63) >>> 6;
        this.faceArea = brickSize * brickSize;
        this.totalPorts = 6 * faceArea;

        this.bitmap = new SolidBitmap(side, brickSize);
        Objects.requireNonNull(initializer, "initializer");
        initializer.initialize(bitmap);

        this.faceMask = new byte[cellsPerBrick];
        this.outsideMask = new byte[brickCount];
        buildLattice();
        // Tiny worlds (<= 4x4x4 top bricks, e.g. the 128^3 many-small batch scenario) are cheaper
        // with direct top-brick relabelling; the two-level tax only pays off at scale.
        this.subBrickSize = (forceSub || brickCount >= 256) ? subBrickSize : 0;
        this.subSupport = this.subBrickSize > 1 && this.subBrickSize < brickSize
                ? new SubBrickSupport(brickSize, this.subBrickSize, faceCells, faceArea) : null;
        this.subSummaries = subSupport == null ? null : new SubBrickSupport.SubSummary[brickCount][];

        this.scratchLabels = new int[cellsPerBrick];
        this.scratchQueue = new int[cellsPerBrick];
        this.scratchExterior = new byte[cellsPerBrick];
        this.scratchCounts = new int[cellsPerBrick];
        this.scratchOffsets = new int[cellsPerBrick + 1];
        this.ownerScratchA = new int[totalPorts];
        this.ownerScratchB = new int[totalPorts];
        this.pairScratch = new LongSet(16);
        this.fullPortSet = PortSet.full(totalPorts);

        this.summaries = new BrickSummary[brickCount];
        this.vertices = new EngineVertex[brickCount][];
        buildInitialGraph();
    }

    private static void validateGeometry(int side, int brickSize) {
        if (side <= 0 || brickSize < 2 || (brickSize & (brickSize - 1)) != 0 || side % brickSize != 0) {
            throw new IllegalArgumentException(
                    "side must be a positive multiple of power-of-two brickSize >= 2; got side="
                            + side + ", brickSize=" + brickSize);
        }
        if (((long) side * side * side + 63L) / 64L > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("World too large for this prototype's array sizing");
        }
    }

    private void buildLattice() {
        for (int d = 0; d < 6; d++) {
            neighbors[d] = new int[cellsPerBrick];
            faceCells[d] = new int[faceArea];
        }
        final int b2 = brickSize * brickSize;
        for (int z = 0; z < brickSize; z++) {
            for (int y = 0; y < brickSize; y++) {
                for (int x = 0; x < brickSize; x++) {
                    int idx = x + brickSize * (y + brickSize * z);
                    int mask = 0;
                    neighbors[NEG_X][idx] = x > 0 ? idx - 1 : -1;
                    neighbors[POS_X][idx] = x + 1 < brickSize ? idx + 1 : -1;
                    neighbors[NEG_Y][idx] = y > 0 ? idx - brickSize : -1;
                    neighbors[POS_Y][idx] = y + 1 < brickSize ? idx + brickSize : -1;
                    neighbors[NEG_Z][idx] = z > 0 ? idx - b2 : -1;
                    neighbors[POS_Z][idx] = z + 1 < brickSize ? idx + b2 : -1;
                    if (x == 0) mask |= 1 << NEG_X;
                    if (x == brickSize - 1) mask |= 1 << POS_X;
                    if (y == 0) mask |= 1 << NEG_Y;
                    if (y == brickSize - 1) mask |= 1 << POS_Y;
                    if (z == 0) mask |= 1 << NEG_Z;
                    if (z == brickSize - 1) mask |= 1 << POS_Z;
                    faceMask[idx] = (byte) mask;
                }
            }
        }
        for (int z = 0; z < brickSize; z++) {
            for (int y = 0; y < brickSize; y++) {
                int p = y + brickSize * z;
                faceCells[NEG_X][p] = y * brickSize + z * b2;
                faceCells[POS_X][p] = (brickSize - 1) + y * brickSize + z * b2;
            }
        }
        for (int z = 0; z < brickSize; z++) {
            for (int x = 0; x < brickSize; x++) {
                int p = x + brickSize * z;
                faceCells[NEG_Y][p] = x + z * b2;
                faceCells[POS_Y][p] = x + (brickSize - 1) * brickSize + z * b2;
            }
        }
        for (int y = 0; y < brickSize; y++) {
            for (int x = 0; x < brickSize; x++) {
                int p = x + brickSize * y;
                faceCells[NEG_Z][p] = x + y * brickSize;
                faceCells[POS_Z][p] = x + y * brickSize + (brickSize - 1) * b2;
            }
        }
        for (int bz = 0; bz < bricksPerAxis; bz++) {
            for (int by = 0; by < bricksPerAxis; by++) {
                for (int bx = 0; bx < bricksPerAxis; bx++) {
                    int b = brickIndex(bx, by, bz);
                    int m = 0;
                    if (bx == 0) m |= 1 << NEG_X;
                    if (bx == bricksPerAxis - 1) m |= 1 << POS_X;
                    if (by == 0) m |= 1 << NEG_Y;
                    if (by == bricksPerAxis - 1) m |= 1 << POS_Y;
                    if (bz == 0) m |= 1 << NEG_Z;
                    if (bz == bricksPerAxis - 1) m |= 1 << POS_Z;
                    outsideMask[b] = (byte) m;
                }
            }
        }
    }

    private void buildInitialGraph() {
        long profileStart = System.nanoTime();
        boolean parallelInit = false;
        int[] solidCounts = null;
        if (brickCount >= 512) {
            solidCounts = new int[brickCount];
            int mixed = 0;
            for (int b = 0; b < brickCount; b++) {
                int sc = countSolids(b);
                solidCounts[b] = sc;
                if (sc > 0 && sc < cellsPerBrick) {
                    mixed++;
                }
            }
            // Worlds dominated by homogeneous bricks (the local-random scenario) initialise faster
            // sequentially; wall/partition worlds with many mixed bricks use the common pool.
            parallelInit = mixed >= Math.max(256, brickCount / 8)
                    && !Boolean.getBoolean("starbeam.brick.noParallelInit");
        }
        if (parallelInit) {
            // Initial brick summaries are independent read-only views of the bitmap; parallelising
            // them cuts cold-build time on multi-core hosts while the dynamic graph installation
            // stays sequential below.
            ThreadLocal<TopScratch> scratch = ThreadLocal.withInitial(() -> new TopScratch(cellsPerBrick));
            final int[] solids = solidCounts;
            java.util.stream.IntStream.range(0, brickCount).parallel()
                    .forEach(b -> {
                        summaries[b] = computeSummaryScratch(b, scratch.get(), solids[b]);
                        scratch.remove();
                    });
        } else {
            for (int b = 0; b < brickCount; b++) {
                summaries[b] = computeSummary(b);
            }
        }
        for (int b = 0; b < brickCount; b++) {
            BrickSummary s = summaries[b];
            EngineVertex[] vs = new EngineVertex[s.ncomp];
            for (int c = 0; c < s.ncomp; c++) {
                vs[c] = activate(s.exterior[c] ? ComponentState.EXTERNAL : ComponentState.SEALED);
            }
            vertices[b] = vs;
        }
        long profileSummaries = System.nanoTime();
        int nb = bricksPerAxis;
        for (int bz = 0; bz < nb; bz++) {
            for (int by = 0; by < nb; by++) {
                for (int bx = 0; bx < nb; bx++) {
                    int b = brickIndex(bx, by, bz);
                    fillOwner(summaries[b], ownerScratchA);
                    if (bx + 1 < nb) {
                        connectInitialFace(b, brickIndex(bx + 1, by, bz), POS_X);
                    }
                    if (by + 1 < nb) {
                        connectInitialFace(b, brickIndex(bx, by + 1, bz), POS_Y);
                    }
                    if (bz + 1 < nb) {
                        connectInitialFace(b, brickIndex(bx, by, bz + 1), POS_Z);
                    }
                }
            }
        }
        if (Boolean.getBoolean("starbeam.brick.profile")) {
            System.err.printf(java.util.Locale.ROOT,
                    "[brick init] bricks=%d summaries+vertices=%.1fms edges=%.1fms total=%.1fms sub=%d%n",
                    brickCount, (profileSummaries - profileStart) / 1e6,
                    (System.nanoTime() - profileSummaries) / 1e6,
                    (System.nanoTime() - profileStart) / 1e6, subBrickSize);
        }
    }

    /** Per-thread scratch for the parallel initial brick labelling. */
    private static final class TopScratch {
        final int[] labels;
        final int[] queue;
        final byte[] exterior;
        final int[] counts;
        final int[] offsets;

        TopScratch(int cells) {
            this.labels = new int[cells];
            this.queue = new int[cells];
            this.exterior = new byte[cells];
            this.counts = new int[cells];
            this.offsets = new int[cells + 1];
        }
    }

    private BrickSummary computeSummaryScratch(int brick, TopScratch sc, int solid) {
        TopScratch s = sc;
        if (solid == cellsPerBrick) {
            return emptySummary;
        }
        if (solid == 0) {
            boolean[] ext = {(outsideMask[brick] & 0xff) != 0};
            return new BrickSummary(1, ext, new PortSet[]{fullPortSet});
        }
        int[] labels = s.labels;
        int[] queue = s.queue;
        byte[] exterior = s.exterior;
        Arrays.fill(labels, -1);
        Arrays.fill(exterior, (byte) 0);
        int ncomp = 0;
        int outside = outsideMask[brick] & 0xff;
        long base = (long) brick * cellsPerBrick;
        for (int start = 0; start < cellsPerBrick; start++) {
            if (labels[start] != -1) {
                continue;
            }
            long bit = base + start;
            if (((bitmap.words[(int) (bit >>> 6)] >>> (int) (bit & 63)) & 1L) != 0L) {
                continue;
            }
            int c = ncomp++;
            labels[start] = c;
            int head = 0;
            int tail = 0;
            queue[tail++] = start;
            byte touchesOutside = 0;
            while (head < tail) {
                int cur = queue[head++];
                if ((faceMask[cur] & outside) != 0) {
                    touchesOutside = 1;
                }
                for (int d = 0; d < 6; d++) {
                    int nxt = neighbors[d][cur];
                    if (nxt >= 0 && labels[nxt] == -1) {
                        long nbit = base + nxt;
                        if (((bitmap.words[(int) (nbit >>> 6)] >>> (int) (nbit & 63)) & 1L) == 0L) {
                            labels[nxt] = c;
                            queue[tail++] = nxt;
                        }
                    }
                }
            }
            exterior[c] = touchesOutside;
        }
        int[] counts = s.counts;
        int[] offsets = s.offsets;
        Arrays.fill(counts, 0, ncomp, 0);
        for (int d = 0; d < 6; d++) {
            int[] fc = faceCells[d];
            for (int p = 0; p < faceArea; p++) {
                int c = labels[fc[p]];
                if (c >= 0) {
                    counts[c]++;
                }
            }
        }
        offsets[0] = 0;
        for (int c = 0; c < ncomp; c++) {
            offsets[c + 1] = offsets[c] + counts[c];
        }
        int total = offsets[ncomp];
        int[] flat = new int[total];
        int[] cursor = Arrays.copyOf(offsets, ncomp);
        for (int d = 0; d < 6; d++) {
            int[] fc = faceCells[d];
            int basePort = d * faceArea;
            for (int p = 0; p < faceArea; p++) {
                int c = labels[fc[p]];
                if (c >= 0) {
                    flat[cursor[c]++] = basePort + p;
                }
            }
        }
        boolean[] ext = new boolean[ncomp];
        PortSet[] ps = new PortSet[ncomp];
        for (int c = 0; c < ncomp; c++) {
            ext[c] = exterior[c] != 0;
            ps[c] = PortSet.fromRange(flat, offsets[c], counts[c], totalPorts);
        }
        return new BrickSummary(ncomp, ext, ps);
    }

    private void connectInitialFace(int b, int nb, int direction) {
        fillOwner(summaries[nb], ownerScratchB);
        collectAndAddPairs(b, nb, direction);
    }

    /**
     * Adds the unique pairs of local components that meet across one brick face.
     * A face may contain hundreds of open ports between the same two components; those collapse
     * to one connectivity edge.
     */
    private void collectAndAddPairs(int b, int nb, int direction) {
        int baseA = direction * faceArea;
        int baseB = (direction ^ 1) * faceArea;
        pairScratch.clear();
        for (int p = 0; p < faceArea; p++) {
            int ca = ownerScratchA[baseA + p];
            int cb = ownerScratchB[baseB + p];
            if (ca >= 0 && cb >= 0) {
                pairScratch.add(((long) ca << 32) | (cb & 0xffffffffL));
            }
        }
        EngineVertex[] va = vertices[b];
        EngineVertex[] vb = vertices[nb];
        pairScratch.forEach(key -> {
            int ca = (int) (key >>> 32);
            int cb = (int) key;
            addGraphEdge(va[ca], vb[cb]);
        });
    }

    private int countSolids(int brick) {
        long baseWord = (long) brick * wordsPerBrick;
        int solid = 0;
        for (int w = 0; w < wordsPerBrick; w++) {
            solid += Long.bitCount(bitmap.words[(int) baseWord + w]);
        }
        return solid;
    }

    /**
     * Labels all air cells of one mixed brick, in scan order. The component numbering is identical
     * to the numbering used when the brick's summary was produced.
     */
    private int labelGeneralBrick(int brick) {
        Arrays.fill(scratchLabels, -1);
        Arrays.fill(scratchExterior, (byte) 0);
        int ncomp = 0;
        int outside = outsideMask[brick] & 0xff;
        long base = (long) brick * cellsPerBrick;
        for (int start = 0; start < cellsPerBrick; start++) {
            if (scratchLabels[start] != -1) {
                continue;
            }
            long bit = base + start;
            if (((bitmap.words[(int) (bit >>> 6)] >>> (int) (bit & 63)) & 1L) != 0L) {
                continue; // solid
            }
            int c = ncomp++;
            scratchLabels[start] = c;
            int head = 0;
            int tail = 0;
            scratchQueue[tail++] = start;
            byte touchesOutside = 0;
            while (head < tail) {
                int cur = scratchQueue[head++];
                if ((faceMask[cur] & outside) != 0) {
                    touchesOutside = 1;
                }
                for (int d = 0; d < 6; d++) {
                    int nxt = neighbors[d][cur];
                    if (nxt >= 0 && scratchLabels[nxt] == -1) {
                        long nbit = base + nxt;
                        if (((bitmap.words[(int) (nbit >>> 6)] >>> (int) (nbit & 63)) & 1L) == 0L) {
                            scratchLabels[nxt] = c;
                            scratchQueue[tail++] = nxt;
                        }
                    }
                }
            }
            scratchExterior[c] = touchesOutside;
        }
        return ncomp;
    }

    private BrickSummary computeSummary(int brick) {
        int solid = countSolids(brick);
        if (solid == cellsPerBrick) {
            return emptySummary;
        }
        if (solid == 0) {
            boolean[] ext = {(outsideMask[brick] & 0xff) != 0};
            return new BrickSummary(1, ext, new PortSet[]{fullPortSet});
        }
        int ncomp = labelGeneralBrick(brick);
        Arrays.fill(scratchCounts, 0, ncomp, 0);
        for (int d = 0; d < 6; d++) {
            int[] fc = faceCells[d];
            for (int p = 0; p < faceArea; p++) {
                int c = scratchLabels[fc[p]];
                if (c >= 0) {
                    scratchCounts[c]++;
                }
            }
        }
        scratchOffsets[0] = 0;
        for (int c = 0; c < ncomp; c++) {
            scratchOffsets[c + 1] = scratchOffsets[c] + scratchCounts[c];
        }
        int total = scratchOffsets[ncomp];
        int[] flat = new int[total];
        int[] cursor = Arrays.copyOf(scratchOffsets, ncomp);
        for (int d = 0; d < 6; d++) {
            int[] fc = faceCells[d];
            int base = d * faceArea;
            for (int p = 0; p < faceArea; p++) {
                int c = scratchLabels[fc[p]];
                if (c >= 0) {
                    flat[cursor[c]++] = base + p;
                }
            }
        }
        boolean[] ext = new boolean[ncomp];
        PortSet[] ps = new PortSet[ncomp];
        for (int c = 0; c < ncomp; c++) {
            ext[c] = scratchExterior[c] != 0;
            ps[c] = PortSet.fromRange(flat, scratchOffsets[c], scratchCounts[c], totalPorts);
        }
        return new BrickSummary(ncomp, ext, ps);
    }

    private void fillOwner(BrickSummary s, int[] owner) {
        Arrays.fill(owner, -1);
        for (int c = 0; c < s.ncomp; c++) {
            s.ports[c].fillOwner(owner, c);
        }
    }

    /** Resolves a port id to a local component, or -1 if the port is solid/absent. */
    private int componentAtPort(BrickSummary s, int port) {
        if (s.ncomp == 0) {
            return -1;
        }
        for (int c = 0; c < s.ncomp; c++) {
            if (s.ports[c].contains(port)) {
                return c;
            }
        }
        return -1;
    }

    private EngineVertex activate(ComponentState state) {
        EngineVertex v = new EngineVertex(nextVertexId++);
        graph.setVertexAugmentation(v, state);
        activeVertexCount++;
        if (state == ComponentState.SEALED) {
            sealedComponents++;
        }
        return v;
    }

    /**
     * Removes an isolated, active vertex. It first accounts for the vertex's singleton sealed
     * contribution, if any.
     */
    private void deactivate(EngineVertex v) {
        if (!graph.adjacentVertices(v).isEmpty()) {
            throw new IllegalStateException("Attempted to deactivate a non-isolated graph vertex");
        }
        ComponentState state = (ComponentState) graph.getComponentAugmentation(v);
        if (state == ComponentState.SEALED) {
            sealedComponents--;
        }
        graph.removeVertexAugmentation(v);
        activeVertexCount--;
    }

    private ComponentState stateOf(EngineVertex v) {
        Object value = graph.getComponentAugmentation(v);
        if (value == null) {
            throw new IllegalStateException("Active vertex has no augmentation");
        }
        return (ComponentState) value;
    }

    private static long edgeKey(EngineVertex a, EngineVertex b) {
        long x = a.id;
        long y = b.id;
        if (x > y) {
            long t = x;
            x = y;
            y = t;
        }
        return (x << 32) | y;
    }

    private void addGraphEdge(EngineVertex a, EngineVertex b) {
        if (a == b) {
            throw new IllegalStateException("Brick-level graph must not contain self loops");
        }
        long key = edgeKey(a, b);
        if (!edges.add(key)) {
            return;
        }
        if (graph.connected(a, b)) {
            graph.addEdge(a, b);
            return;
        }
        ComponentState sa = stateOf(a);
        ComponentState sb = stateOf(b);
        int oldContribution = (sa == ComponentState.SEALED ? 1 : 0)
                + (sb == ComponentState.SEALED ? 1 : 0);
        graph.addEdge(a, b);
        ComponentState merged = stateOf(a);
        int newContribution = merged == ComponentState.SEALED ? 1 : 0;
        sealedComponents += newContribution - oldContribution;
    }

    private void removeGraphEdge(EngineVertex a, EngineVertex b) {
        long key = edgeKey(a, b);
        if (!edges.remove(key)) {
            return;
        }
        ComponentState oldState = stateOf(a);
        int oldContribution = oldState == ComponentState.SEALED ? 1 : 0;
        boolean removed = graph.removeEdge(a, b);
        if (!removed) {
            throw new IllegalStateException("Edge set and dynamic graph disagree");
        }
        boolean connected = graph.connected(a, b);
        int newContribution;
        if (connected) {
            newContribution = stateOf(a) == ComponentState.SEALED ? 1 : 0;
        } else {
            newContribution = (stateOf(a) == ComponentState.SEALED ? 1 : 0)
                    + (stateOf(b) == ComponentState.SEALED ? 1 : 0);
        }
        sealedComponents += newContribution - oldContribution;
    }

    /**
     * Changes one voxel and synchronously commits the resulting topology.
     * The player-visible answer is current as soon as this method returns.
     */
    public UpdateResult setBlock(int x, int y, int z, boolean solid) {
        checkCoordinate(x, y, z);
        boolean old = bitmap.getFast(x, y, z);
        if (old == solid) {
            return new UpdateResult(false, sealedComponents > 0, sealedComponents > 0,
                    sealedComponents, sealedComponents, version);
        }
        boolean airtightBefore = sealedComponents > 0;
        long sealedBefore = sealedComponents;
        int bx = x / brickSize;
        int by = y / brickSize;
        int bz = z / brickSize;
        int b = brickIndex(bx, by, bz);
        BrickSummary oldSummary = summaries[b];

        bitmap.set(x, y, z, solid);
        BrickSummary newSummary;
        if (subSupport != null) {
            int local = (x - bx * brickSize) + brickSize * ((y - by * brickSize)
                    + brickSize * (z - bz * brickSize));
            newSummary = updateSingleWithSubs(b, bx, by, bz, local);
        } else {
            newSummary = computeSummary(b);
        }

        if (newSummary.equalsSummary(oldSummary)) {
            // The edit was invisible to the brick's boundary-connectivity signature. Internal
            // voxels changed, but the global graph and the sealed-component count cannot change.
            summaries[b] = newSummary;
        } else {
            EngineVertex[] oldVertices = vertices[b];
            for (EngineVertex v : oldVertices) {
                Collection<ConnVertex> adjacent = new ArrayList<>(graph.adjacentVertices(v));
                for (ConnVertex cv : adjacent) {
                    removeGraphEdge(v, (EngineVertex) cv);
                }
            }
            for (EngineVertex v : oldVertices) {
                deactivate(v);
            }
            summaries[b] = newSummary;
            EngineVertex[] newVertices = new EngineVertex[newSummary.ncomp];
            for (int c = 0; c < newSummary.ncomp; c++) {
                newVertices[c] = activate(newSummary.exterior[c]
                        ? ComponentState.EXTERNAL : ComponentState.SEALED);
            }
            vertices[b] = newVertices;
            reconnectBrick(b, bx, by, bz);
        }
        version++;
        boolean airtightAfter = sealedComponents > 0;
        return new UpdateResult(true, airtightBefore, airtightAfter, sealedBefore, sealedComponents, version);
    }

    /**
     * Applies a batch atomically from the engine's point of view: one version bump, at most one
     * brick-signature recomputation per touched brick, and all old graph vertices of changed bricks
     * are removed before any new vertices/edges are installed. This makes adjacent-brick changes in
     * the same batch safe without intermediate inconsistent graph states.
     */
    public BatchResult setBlocks(List<BlockEdit> edits) {
        Objects.requireNonNull(edits, "edits");
        for (BlockEdit edit : edits) {
            Objects.requireNonNull(edit, "edit");
            checkCoordinate(edit.x(), edit.y(), edit.z());
        }
        boolean airtightBefore = sealedComponents > 0;
        long sealedBefore = sealedComponents;
        if (edits.isEmpty()) {
            return new BatchResult(0, 0, 0, airtightBefore, airtightBefore,
                    sealedBefore, sealedBefore, version);
        }

        boolean[] dirtyMark = new boolean[brickCount];
        int[] dirtyBricks = new int[Math.min(brickCount, edits.size())];
        int[] subMask = subSupport == null || subSupport.subCount() > 32
                ? null : new int[brickCount];
        long[] subMask64 = subSupport != null && subSupport.subCount() > 32
                ? new long[brickCount] : null;
        int dirtyCount = 0;
        int changedCells = 0;
        for (BlockEdit edit : edits) {
            int x = edit.x();
            int y = edit.y();
            int z = edit.z();
            if (bitmap.getFast(x, y, z) == edit.solid()) {
                continue;
            }
            bitmap.set(x, y, z, edit.solid());
            int b = brickIndex(x / brickSize, y / brickSize, z / brickSize);
            if (subSupport != null) {
                int local = (x % brickSize) + brickSize * ((y % brickSize)
                        + brickSize * (z % brickSize));
                int k = subSupport.perAxis();
                int si = (local % brickSize) / subBrickSize
                        + k * (((local / brickSize) % brickSize) / subBrickSize
                        + k * ((local / (brickSize * brickSize)) / subBrickSize));
                if (subMask != null) {
                    subMask[b] |= 1 << si;
                } else {
                    subMask64[b] |= 1L << si;
                }
            }
            changedCells++;
            if (!dirtyMark[b]) {
                dirtyMark[b] = true;
                dirtyBricks[dirtyCount++] = b;
            }
        }
        if (changedCells == 0) {
            return new BatchResult(0, 0, 0, airtightBefore, airtightBefore,
                    sealedBefore, sealedBefore, version);
        }

        int[] changedBrickIds = new int[dirtyCount];
        BrickSummary[] changedSummaries = new BrickSummary[dirtyCount];
        BrickSummary[] nextSummaries = new BrickSummary[dirtyCount];
        boolean[] directFlags = new boolean[dirtyCount];
        int directCount = 0;
        int changedBrickCount = 0;
        for (int i = 0; i < dirtyCount; i++) {
            int b = dirtyBricks[i];
            BrickSummary next;
            if (subSupport == null) {
                directFlags[i] = true;
                directCount++;
                next = null;
            } else {
                int bx = b % bricksPerAxis;
                int by = (b / bricksPerAxis) % bricksPerAxis;
                int bz = b / (bricksPerAxis * bricksPerAxis);
                int k = subSupport.perAxis();
                int maxDense = (subSupport.subCount() * 3) / 4;
                int distinctSubs = subMask != null ? Integer.bitCount(subMask[b])
                        : Long.bitCount(subMask64[b]);
                boolean dense = distinctSubs > maxDense;
                int[] rawMask = subMask;
                long[] rawMask64 = subMask64;
                if (dense) {
                    // A large batch spanning many sub-bricks in one top brick is cheaper as one
                    // direct top-brick labelling; drop the cached grid so a later sparse edit
                    // rebuilds it from the bitmap.
                    directFlags[i] = true;
                    directCount++;
                    next = null;
                } else {
                    SubBrickSupport.SubSummary[] subs = ensureSubs(b, bx, by, bz);
                    int outside = outsideMask[b] & 0xff;
                    if (rawMask != null) {
                        int m = rawMask[b];
                        while (m != 0) {
                            int si = Integer.numberOfTrailingZeros(m);
                            m &= m - 1;
                            relabelSub(subs, b, bx, by, bz, k, si, outside);
                        }
                    } else {
                        long m = rawMask64[b];
                        while (m != 0) {
                            int si = Long.numberOfTrailingZeros(m);
                            m &= m - 1;
                            relabelSub(subs, b, bx, by, bz, k, si, outside);
                        }
                    }
                    next = subSupport.compose(subs, outside);
                }
            }
            nextSummaries[i] = next;
        }
        // Scattered/direct batches relabel independent top bricks; run those labellings on the
        // common pool when there are enough of them, then install graph changes sequentially.
        if (directCount >= 4) {
            ThreadLocal<TopScratch> scratch = ThreadLocal.withInitial(() -> new TopScratch(cellsPerBrick));
            java.util.stream.IntStream.range(0, dirtyCount).parallel().forEach(i -> {
                if (directFlags[i]) {
                    nextSummaries[i] = computeSummaryScratch(dirtyBricks[i], scratch.get(),
                            countSolids(dirtyBricks[i]));
                    scratch.remove();
                }
            });
        } else {
            for (int i = 0; i < dirtyCount; i++) {
                if (directFlags[i]) {
                    nextSummaries[i] = computeSummary(dirtyBricks[i]);
                }
            }
        }
        for (int i = 0; i < dirtyCount; i++) {
            int b = dirtyBricks[i];
            if (directFlags[i] && subSupport != null) {
                subSummaries[b] = null;
            }
            BrickSummary next = nextSummaries[i];
            if (next.equalsSummary(summaries[b])) {
                summaries[b] = next;
            } else {
                changedBrickIds[changedBrickCount] = b;
                changedSummaries[changedBrickCount] = next;
                changedBrickCount++;
            }
        }

        // Phase 1: detach every old vertex of every changed brick. This includes edges between two
        // changed bricks; edge identity deduplication makes the second attempt harmless.
        for (int i = 0; i < changedBrickCount; i++) {
            EngineVertex[] oldVertices = vertices[changedBrickIds[i]];
            for (EngineVertex v : oldVertices) {
                Collection<ConnVertex> adjacent = new ArrayList<>(graph.adjacentVertices(v));
                for (ConnVertex cv : adjacent) {
                    removeGraphEdge(v, (EngineVertex) cv);
                }
            }
        }
        // Phase 2: old vertices are isolated now, so they can be deactivated safely.
        for (int i = 0; i < changedBrickCount; i++) {
            for (EngineVertex v : vertices[changedBrickIds[i]]) {
                deactivate(v);
            }
        }
        // Phase 3: install all new summaries/vertices before reconnecting any face.
        for (int i = 0; i < changedBrickCount; i++) {
            int b = changedBrickIds[i];
            BrickSummary s = changedSummaries[i];
            summaries[b] = s;
            EngineVertex[] vs = new EngineVertex[s.ncomp];
            for (int c = 0; c < s.ncomp; c++) {
                vs[c] = activate(s.exterior[c] ? ComponentState.EXTERNAL : ComponentState.SEALED);
            }
            vertices[b] = vs;
        }
        // Phase 4: connect each changed brick to the final summaries of all six neighbours.
        for (int i = 0; i < changedBrickCount; i++) {
            int b = changedBrickIds[i];
            int bx = b % bricksPerAxis;
            int by = (b / bricksPerAxis) % bricksPerAxis;
            int bz = b / (bricksPerAxis * bricksPerAxis);
            reconnectBrick(b, bx, by, bz);
        }
        version++;
        boolean airtightAfter = sealedComponents > 0;
        return new BatchResult(changedCells, dirtyCount, changedBrickCount,
                airtightBefore, airtightAfter, sealedBefore, sealedComponents, version);
    }

    public BatchResult setBlocks(BlockEdit... edits) {
        return setBlocks(Arrays.asList(edits));
    }

    /** Builds the full lazily-maintained sub-brick grid for one top brick from the bitmap. */
    private SubBrickSupport.SubSummary[] buildSubs(int b, int bx, int by, int bz) {
        SubBrickSupport.SubSummary[] subs = new SubBrickSupport.SubSummary[subSupport.subCount()];
        int k = subSupport.perAxis();
        int outside = outsideMask[b] & 0xff;
        for (int sz = 0; sz < k; sz++) {
            for (int sy = 0; sy < k; sy++) {
                for (int sx = 0; sx < k; sx++) {
                    subs[sx + k * (sy + k * sz)] =
                            subSupport.label(bitmap, b, bx, by, bz, outside, sx, sy, sz);
                }
            }
        }
        return subs;
    }

    private SubBrickSupport.SubSummary[] ensureSubs(int b, int bx, int by, int bz) {
        SubBrickSupport.SubSummary[] subs = subSummaries[b];
        if (subs == null) {
            subs = buildSubs(b, bx, by, bz);
            subSummaries[b] = subs;
        }
        return subs;
    }

    private void relabelSub(SubBrickSupport.SubSummary[] subs, int b, int bx, int by, int bz,
                            int k, int si, int outside) {
        int sx = si % k;
        int sy = (si / k) % k;
        int sz = si / (k * k);
        subs[si] = subSupport.label(bitmap, b, bx, by, bz, outside, sx, sy, sz);
    }

    /** Builds/updates the sub-brick grid for a single cell change and returns the top summary. */
    private BrickSummary updateSingleWithSubs(int b, int bx, int by, int bz, int localCell) {
        SubBrickSupport.SubSummary[] subs = ensureSubs(b, bx, by, bz);
        int s = subBrickSize;
        int k = subSupport.perAxis();
        int lx = localCell % brickSize;
        int ly = (localCell / brickSize) % brickSize;
        int lz = localCell / (brickSize * brickSize);
        int sx = lx / s;
        int sy = ly / s;
        int sz = lz / s;
        int si = sx + k * (sy + k * sz);
        subs[si] = subSupport.label(bitmap, b, bx, by, bz, outsideMask[b] & 0xff, sx, sy, sz);
        return subSupport.compose(subs, outsideMask[b] & 0xff);
    }

    private void reconnectBrick(int b, int bx, int by, int bz) {
        fillOwner(summaries[b], ownerScratchA);
        for (int d = 0; d < 6; d++) {
            int nx = bx + DIR_X[d];
            int ny = by + DIR_Y[d];
            int nz = bz + DIR_Z[d];
            if (nx < 0 || ny < 0 || nz < 0
                    || nx >= bricksPerAxis || ny >= bricksPerAxis || nz >= bricksPerAxis) {
                continue;
            }
            int nb = brickIndex(nx, ny, nz);
            fillOwner(summaries[nb], ownerScratchB);
            collectAndAddPairs(b, nb, d);
        }
    }

    /** O(1): reads the maintained global counter. */
    public boolean isAnyAirtight() {
        return sealedComponents > 0;
    }

    /** Number of connected air components that do not reach the boundary of the world. */
    public long sealedComponentCount() {
        return sealedComponents;
    }

    /** O(1) when the brick is uniform; otherwise at most one brick of local labeling work. */
    public boolean isCellAirtight(int x, int y, int z) {
        checkCoordinate(x, y, z);
        if (bitmap.getFast(x, y, z)) {
            return false;
        }
        int bx = x / brickSize;
        int by = y / brickSize;
        int bz = z / brickSize;
        int b = brickIndex(bx, by, bz);
        BrickSummary s = summaries[b];
        if (s.ncomp == 0) {
            return false;
        }
        int lx = x & (brickSize - 1);
        int ly = y & (brickSize - 1);
        int lz = z & (brickSize - 1);
        int c;
        if (s.ncomp == 1) {
            c = 0;
        } else {
            int local = bitmap.localIndex(lx, ly, lz);
            int port = portIdForCell(lx, ly, lz);
            if (port >= 0) {
                c = componentAtPort(s, port);
            } else {
                labelGeneralBrick(b);
                c = scratchLabels[local];
            }
        }
        if (c < 0) {
            return false;
        }
        return stateOf(vertices[b][c]) == ComponentState.SEALED;
    }

    private int portIdForCell(int lx, int ly, int lz) {
        if (lx == 0) return NEG_X * faceArea + ly + lz * brickSize;
        if (lx == brickSize - 1) return POS_X * faceArea + ly + lz * brickSize;
        if (ly == 0) return NEG_Y * faceArea + lx + lz * brickSize;
        if (ly == brickSize - 1) return POS_Y * faceArea + lx + lz * brickSize;
        if (lz == 0) return NEG_Z * faceArea + lx + ly * brickSize;
        if (lz == brickSize - 1) return POS_Z * faceArea + lx + ly * brickSize;
        return -1;
    }

    public boolean isSolid(int x, int y, int z) {
        checkCoordinate(x, y, z);
        return bitmap.getFast(x, y, z);
    }

    public int side() {
        return side;
    }

    public int brickSize() {
        return brickSize;
    }

    public int bricksPerAxis() {
        return bricksPerAxis;
    }

    public int brickCount() {
        return brickCount;
    }

    public long version() {
        return version;
    }

    public long solidCells() {
        return bitmap.solidCount();
    }

    public long airCells() {
        return (long) side * side * side - bitmap.solidCount();
    }

    public int brickOf(int x, int y, int z) {
        checkCoordinate(x, y, z);
        return brickIndex(x / brickSize, y / brickSize, z / brickSize);
    }

    /** Mostly for diagnostics: reports active graph counters without touching the HDT internals. */
    public Stats stats() {
        long localComponents = 0;
        for (BrickSummary s : summaries) {
            localComponents += s.ncomp;
        }
        return new Stats(side, brickSize, brickCount, bricksPerAxis, bitmap.solidCount(),
                (long) side * side * side - bitmap.solidCount(), localComponents,
                activeVertexCount, edges.size(), sealedComponents, version);
    }

    private int brickIndex(int bx, int by, int bz) {
        return bx + bricksPerAxis * (by + bricksPerAxis * bz);
    }

    private void checkCoordinate(int x, int y, int z) {
        if (x < 0 || y < 0 || z < 0 || x >= side || y >= side || z >= side) {
            throw new IndexOutOfBoundsException(
                    "Coordinate outside " + side + "^3 world: (" + x + "," + y + "," + z + ")");
        }
    }
}
