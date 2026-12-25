package dev.starbeam.engine.brick;

import java.util.Arrays;

/**
 * Lazy two-level brick summaries for the brick-HDT backend.
 *
 * <p>The top-level bricks (32^3) are unchanged: they are labelled directly once at startup and
 * feed the dynamic graph. When a small edit touches a top brick, a 2x2x2 (or 4x4x4) grid of
 * sub-brick summaries is materialised lazily; later edits only relabel the touched sub-bricks and
 * recombine the eight (or sixty-four) signatures. Port ids in sub summaries are local to the
 * sub-brick; the combiner maps the outer top-brick ports back to top-level port ids.</p>
 *
 * <p>Component numbering in a composed summary follows the minimum local cell of each component,
 * matching the direct top-brick labeller's scan order. This allows the summary equality test to
 * stay exact and avoids needless dynamic-graph churn.</p>
 */
final class SubBrickSupport {
    static final int[] DIR_X = {-1, 1, 0, 0, 0, 0};
    static final int[] DIR_Y = {0, 0, -1, 1, 0, 0};
    static final int[] DIR_Z = {0, 0, 0, 0, -1, 1};
    private static final int NEG_X = 0;
    private static final int POS_X = 1;
    private static final int NEG_Y = 2;
    private static final int POS_Y = 3;
    private static final int NEG_Z = 4;
    private static final int POS_Z = 5;

    static final class SubSummary {
        final BrickSummary summary;
        final int[] minTopCell;

        SubSummary(BrickSummary summary, int[] minTopCell) {
            this.summary = summary;
            this.minTopCell = minTopCell;
        }
    }

    private final int topSize;
    private final int subSize;
    private final int perAxis;
    private final int subCount;
    private final int subCells;
    private final int subFaceArea;
    private final int subTotalPorts;
    private final int topFaceArea;
    private final int[][] topFaceCells;
    private final PortSet fullSubPorts;

    private final int[][] neighbors;
    private final int[][] faceCells;
    private final byte[] faceMask;
    private final int[] scratchLabels;
    private final int[] scratchQueue;
    private final byte[] scratchExterior;
    private final int[] scratchCounts;
    private final int[] scratchOffsets;
    private final int[] scratchMinCell;

    private final int[] dsuParent;
    // Reusable combine buffers: the hot single-cell path must not allocate a fresh
    // graph-worth of arrays on every edit (that caused GC tail outliers).
    private final int[][] ownersBuf;
    private final int[] baseBuf;
    private final int[] rootMinBuf;
    private final boolean[] rootExtBuf;
    private final int[] rootToCompBuf;
    private final long[] orderBuf;
    private final int[] rootOrderBuf;
    private final int[] countsBuf;
    private final int[] offsetsBuf;
    private final int[] cursorBuf;
    private final int[] portBuf;
    private final int[] flatBuf;
    private final int[] portCursorBuf;

    SubBrickSupport(int topSize, int subSize, int[][] topFaceCells, int topFaceArea) {
        if (topSize <= 0 || subSize <= 1 || subSize >= topSize
                || (subSize & (subSize - 1)) != 0 || topSize % subSize != 0) {
            throw new IllegalArgumentException("bad sub brick geometry: top=" + topSize
                    + " sub=" + subSize);
        }
        this.topSize = topSize;
        this.subSize = subSize;
        this.perAxis = topSize / subSize;
        this.subCount = perAxis * perAxis * perAxis;
        this.subCells = subSize * subSize * subSize;
        this.subFaceArea = subSize * subSize;
        this.subTotalPorts = 6 * subFaceArea;
        this.topFaceArea = topFaceArea;
        this.topFaceCells = topFaceCells;
        this.fullSubPorts = PortSet.full(subTotalPorts);
        this.neighbors = new int[6][subCells];
        this.faceCells = new int[6][subFaceArea];
        this.faceMask = new byte[subCells];
        buildLattice();
        this.scratchLabels = new int[subCells];
        this.scratchQueue = new int[subCells];
        this.scratchExterior = new byte[subCells];
        this.scratchCounts = new int[subCells];
        this.scratchOffsets = new int[subCells + 1];
        this.scratchMinCell = new int[subCells];
        this.dsuParent = new int[subCount * Math.max(1, subCells)];
        this.ownersBuf = new int[subCount][subTotalPorts];
        this.baseBuf = new int[subCount + 1];
        this.rootMinBuf = new int[subCount * subCells];
        this.rootExtBuf = new boolean[subCount * subCells];
        this.rootToCompBuf = new int[subCount * subCells];
        this.orderBuf = new long[subCount * subCells];
        this.rootOrderBuf = new int[subCount * subCells];
        this.countsBuf = new int[subCount * subCells];
        this.offsetsBuf = new int[subCount * subCells + 1];
        this.cursorBuf = new int[subCount * subCells];
        this.portBuf = new int[6 * topFaceArea];
        this.flatBuf = new int[subTotalPorts];
        this.portCursorBuf = new int[subCells];
    }

    int subCount() {
        return subCount;
    }

    int perAxis() {
        return perAxis;
    }

    private void buildLattice() {
        final int s = subSize;
        final int s2 = s * s;
        for (int z = 0; z < s; z++) {
            for (int y = 0; y < s; y++) {
                for (int x = 0; x < s; x++) {
                    int idx = x + s * (y + s * z);
                    int mask = 0;
                    neighbors[NEG_X][idx] = x > 0 ? idx - 1 : -1;
                    neighbors[POS_X][idx] = x + 1 < s ? idx + 1 : -1;
                    neighbors[NEG_Y][idx] = y > 0 ? idx - s : -1;
                    neighbors[POS_Y][idx] = y + 1 < s ? idx + s : -1;
                    neighbors[NEG_Z][idx] = z > 0 ? idx - s2 : -1;
                    neighbors[POS_Z][idx] = z + 1 < s ? idx + s2 : -1;
                    if (x == 0) mask |= 1 << NEG_X;
                    if (x == s - 1) mask |= 1 << POS_X;
                    if (y == 0) mask |= 1 << NEG_Y;
                    if (y == s - 1) mask |= 1 << POS_Y;
                    if (z == 0) mask |= 1 << NEG_Z;
                    if (z == s - 1) mask |= 1 << POS_Z;
                    faceMask[idx] = (byte) mask;
                }
            }
        }
        for (int z = 0; z < s; z++) {
            for (int y = 0; y < s; y++) {
                int p = y + s * z;
                faceCells[NEG_X][p] = y * s + z * s2;
                faceCells[POS_X][p] = (s - 1) + y * s + z * s2;
            }
        }
        for (int z = 0; z < s; z++) {
            for (int x = 0; x < s; x++) {
                int p = x + s * z;
                faceCells[NEG_Y][p] = x + z * s2;
                faceCells[POS_Y][p] = x + (s - 1) * s + z * s2;
            }
        }
        for (int y = 0; y < s; y++) {
            for (int x = 0; x < s; x++) {
                int p = x + s * y;
                faceCells[NEG_Z][p] = x + y * s;
                faceCells[POS_Z][p] = x + y * s + (s - 1) * s2;
            }
        }
    }

    private byte subOutsideMask(int topOutside, int sx, int sy, int sz) {
        int m = 0;
        if ((topOutside & (1 << NEG_X)) != 0 && sx == 0) m |= 1 << NEG_X;
        if ((topOutside & (1 << POS_X)) != 0 && sx == perAxis - 1) m |= 1 << POS_X;
        if ((topOutside & (1 << NEG_Y)) != 0 && sy == 0) m |= 1 << NEG_Y;
        if ((topOutside & (1 << POS_Y)) != 0 && sy == perAxis - 1) m |= 1 << POS_Y;
        if ((topOutside & (1 << NEG_Z)) != 0 && sz == 0) m |= 1 << NEG_Z;
        if ((topOutside & (1 << POS_Z)) != 0 && sz == perAxis - 1) m |= 1 << POS_Z;
        return (byte) m;
    }

    /**
     * Labels one sub-brick. The bitmap is addressed by top-brick bit base (topBrick * topCells)
     * plus top-local cell index; the caller supplies the top brick's base and outside mask.
     */
    SubSummary label(SolidBitmap bitmap, int topBrick, int topBx, int topBy, int topBz,
                     int topOutside, int sx, int sy, int sz) {
        final int s = subSize;
        final long topBase = (long) topBrick * topSize * topSize * topSize;
        final int sxCell = sx * s;
        final int syCell = sy * s;
        final int szCell = sz * s;
        Arrays.fill(scratchLabels, -1);
        Arrays.fill(scratchExterior, (byte) 0);
        int ncomp = 0;
        byte outside = subOutsideMask(topOutside, sx, sy, sz);
        for (int start = 0; start < subCells; start++) {
            if (scratchLabels[start] != -1) {
                continue;
            }
            int lx = start % s;
            int ly = (start / s) % s;
            int lz = start / (s * s);
            int tx = sxCell + lx;
            int ty = syCell + ly;
            int tz = szCell + lz;
            int topLocal = tx + topSize * (ty + topSize * tz);
            long bit = topBase + topLocal;
            if (((bitmap.words[(int) (bit >>> 6)] >>> (int) (bit & 63)) & 1L) != 0L) {
                continue;
            }
            int c = ncomp++;
            scratchLabels[start] = c;
            scratchMinCell[c] = topLocal;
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
                        int nlx = nxt % s;
                        int nly = (nxt / s) % s;
                        int nlz = nxt / (s * s);
                        int ntx = sxCell + nlx;
                        int nty = syCell + nly;
                        int ntz = szCell + nlz;
                        int nTopLocal = ntx + topSize * (nty + topSize * ntz);
                        long nbit = topBase + nTopLocal;
                        if (((bitmap.words[(int) (nbit >>> 6)] >>> (int) (nbit & 63)) & 1L) == 0L) {
                            scratchLabels[nxt] = c;
                            scratchQueue[tail++] = nxt;
                        }
                    }
                }
            }
            scratchExterior[c] = touchesOutside;
        }
        if (ncomp == 0) {
            return new SubSummary(BrickSummary.empty(), new int[0]);
        }
        if (ncomp == 1) {
            // Still need the exact port set; a full all-air sub-brick uses the shared bitset.
            boolean allAir = scratchQueue[0] >= 0 && countAir(bitmap, topBase, sxCell, syCell, szCell) == subCells;
            if (allAir) {
                return new SubSummary(new BrickSummary(1, new boolean[]{outside != 0},
                        new PortSet[]{fullSubPorts}), new int[]{scratchMinCell[0]});
            }
        }
        Arrays.fill(scratchCounts, 0, ncomp, 0);
        for (int d = 0; d < 6; d++) {
            int[] fc = faceCells[d];
            for (int p = 0; p < subFaceArea; p++) {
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
        int[] flat = flatBuf;
        int[] cursor = portCursorBuf;
        System.arraycopy(scratchOffsets, 0, cursor, 0, ncomp);
        for (int d = 0; d < 6; d++) {
            int[] fc = faceCells[d];
            int base = d * subFaceArea;
            for (int p = 0; p < subFaceArea; p++) {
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
            ps[c] = PortSet.fromRange(flat, scratchOffsets[c], scratchCounts[c], subTotalPorts);
        }
        return new SubSummary(new BrickSummary(ncomp, ext, ps),
                Arrays.copyOf(scratchMinCell, ncomp));
    }

    private int countAir(SolidBitmap bitmap, long topBase, int sxCell, int syCell, int szCell) {
        // Only called for ncomp==1; all cells are in one air component, so the count can be
        // checked cheaply by scanning the sub brick's air bits.
        int air = 0;
        final int s = subSize;
        for (int z = 0; z < s; z++) {
            for (int y = 0; y < s; y++) {
                int topLocal = (sxCell) + topSize * ((syCell + y) + topSize * (szCell + z));
                for (int x = 0; x < s; x++) {
                    long bit = topBase + topLocal + x;
                    if (((bitmap.words[(int) (bit >>> 6)] >>> (int) (bit & 63)) & 1L) == 0L) {
                        air++;
                    }
                }
            }
        }
        return air;
    }

    private int find(int x) {
        int r = x;
        while (dsuParent[r] != r) {
            r = dsuParent[r];
        }
        while (dsuParent[x] != x) {
            int p = dsuParent[x];
            dsuParent[x] = r;
            x = p;
        }
        return r;
    }

    private void union(int a, int b) {
        int ra = find(a);
        int rb = find(b);
        if (ra != rb) {
            dsuParent[rb] = ra;
        }
    }

    /** Combines a complete grid of sub-brick summaries into the exact top-brick summary. */
    BrickSummary compose(SubSummary[] subs, int topOutside) {
        final int k = perAxis;
        int totalComps = 0;
        int[] base = baseBuf;
        int[][] owners = ownersBuf;
        for (int si = 0; si < subCount; si++) {
            BrickSummary s = subs[si].summary;
            base[si] = totalComps;
            totalComps += s.ncomp;
            int[] own = owners[si];
            Arrays.fill(own, -1);
            for (int c = 0; c < s.ncomp; c++) {
                s.ports[c].fillOwner(own, c);
            }
        }
        for (int i = 0; i < totalComps; i++) {
            dsuParent[i] = i;
        }
        // union across internal faces
        for (int sz = 0; sz < k; sz++) {
            for (int sy = 0; sy < k; sy++) {
                for (int sx = 0; sx < k; sx++) {
                    int si = subIndex(sx, sy, sz);
                    if (sx + 1 < k) {
                        unionFace(si, subIndex(sx + 1, sy, sz), owners, base, POS_X);
                    }
                    if (sy + 1 < k) {
                        unionFace(si, subIndex(sx, sy + 1, sz), owners, base, POS_Y);
                    }
                    if (sz + 1 < k) {
                        unionFace(si, subIndex(sx, sy, sz + 1), owners, base, POS_Z);
                    }
                }
            }
        }
        // roots and min cells (buffers are reused; only [0,totalComps) is live)
        int[] rootMin = rootMinBuf;
        Arrays.fill(rootMin, 0, totalComps, Integer.MAX_VALUE);
        boolean[] rootExt = rootExtBuf;
        Arrays.fill(rootExt, 0, totalComps, false);
        for (int si = 0; si < subCount; si++) {
            BrickSummary s = subs[si].summary;
            for (int c = 0; c < s.ncomp; c++) {
                int g = base[si] + c;
                int r = find(g);
                if (subs[si].minTopCell[c] < rootMin[r]) {
                    rootMin[r] = subs[si].minTopCell[c];
                }
                if (s.exterior[c]) {
                    rootExt[r] = true;
                }
            }
        }
        // assign top component ids in min-cell order (matches direct scan order)
        long[] packed = orderBuf;
        int no = 0;
        for (int g = 0; g < totalComps; g++) {
            if (find(g) == g && rootMin[g] != Integer.MAX_VALUE) {
                packed[no++] = ((long) rootMin[g] << 32) | (g & 0xffffffffL);
            }
        }
        Arrays.sort(packed, 0, no);
        int[] rootToComp = rootToCompBuf;
        Arrays.fill(rootToComp, 0, totalComps, -1);
        int[] order = rootOrderBuf;
        for (int i = 0; i < no; i++) {
            int r = (int) packed[i];
            order[i] = r;
            rootToComp[r] = i;
        }
        final int topPorts = 6 * topFaceArea;
        int[] counts = countsBuf;
        Arrays.fill(counts, 0, no, 0);
        int[] ports = portBuf;
        // First pass: count top ports per top comp via top face cells.
        for (int d = 0; d < 6; d++) {
            int[] tfc = topFaceCells[d];
            for (int p = 0; p < topFaceArea; p++) {
                int topLocal = tfc[p];
                int tx = topLocal % topSize;
                int ty = (topLocal / topSize) % topSize;
                int tz = topLocal / (topSize * topSize);
                int sx = tx / subSize;
                int sy = ty / subSize;
                int sz = tz / subSize;
                int lx = tx % subSize;
                int ly = ty % subSize;
                int lz = tz % subSize;
                int pSub = portFor(d, lx, ly, lz);
                int si = subIndex(sx, sy, sz);
                int c = owners[si][d * subFaceArea + pSub];
                if (c < 0) {
                    continue;
                }
                int g = base[si] + c;
                int r = find(g);
                int tc = rootToComp[r];
                if (tc >= 0) {
                    counts[tc]++;
                }
            }
        }
        int[] offsets = offsetsBuf;
        offsets[0] = 0;
        for (int i = 0; i < no; i++) {
            offsets[i + 1] = offsets[i] + counts[i];
        }
        int[] cursor = cursorBuf;
        System.arraycopy(offsets, 0, cursor, 0, no);
        for (int d = 0; d < 6; d++) {
            int[] tfc = topFaceCells[d];
            for (int p = 0; p < topFaceArea; p++) {
                int topLocal = tfc[p];
                int tx = topLocal % topSize;
                int ty = (topLocal / topSize) % topSize;
                int tz = topLocal / (topSize * topSize);
                int sx = tx / subSize;
                int sy = ty / subSize;
                int sz = tz / subSize;
                int lx = tx % subSize;
                int ly = ty % subSize;
                int lz = tz % subSize;
                int pSub = portFor(d, lx, ly, lz);
                int si = subIndex(sx, sy, sz);
                int c = owners[si][d * subFaceArea + pSub];
                if (c < 0) {
                    continue;
                }
                int g = base[si] + c;
                int r = find(g);
                int tc = rootToComp[r];
                if (tc >= 0) {
                    ports[cursor[tc]++] = d * topFaceArea + p;
                }
            }
        }
        boolean[] ext = new boolean[no];
        PortSet[] ps = new PortSet[no];
        for (int i = 0; i < no; i++) {
            int r = order[i];
            ext[i] = rootExt[r];
            int len = counts[i];
            if (len == 0) {
                ps[i] = PortSet.empty();
            } else {
                ps[i] = PortSet.fromRange(ports, offsets[i], len, topPorts);
            }
        }
        return new BrickSummary(no, ext, ps);
    }

    private void unionFace(int a, int b, int[][] owners, int[] base, int direction) {
        int[] oa = owners[a];
        int[] ob = owners[b];
        int baseA = direction * subFaceArea;
        int baseB = (direction ^ 1) * subFaceArea;
        for (int p = 0; p < subFaceArea; p++) {
            int ca = oa[baseA + p];
            int cb = ob[baseB + p];
            if (ca >= 0 && cb >= 0) {
                union(base[a] + ca, base[b] + cb);
            }
        }
    }

    private int subIndex(int sx, int sy, int sz) {
        return sx + perAxis * (sy + perAxis * sz);
    }

    int portFor(int face, int lx, int ly, int lz) {
        return switch (face) {
            case NEG_X, POS_X -> ly + subSize * lz;
            case NEG_Y, POS_Y -> lx + subSize * lz;
            default -> lx + subSize * ly;
        };
    }
}
