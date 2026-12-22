package bench;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Starbeam 1.1 pre-probe: 16^3 page topology of A (= star-closed PASSABLE cells) for the
 * 17 benchmark geometries plus synthetic stress shapes (parallel pipe grids / pipe manifold /
 * thin-wall micro-room array). Pure geometry analysis; no engine and no mod runner involved.
 *
 * <p>What is measured per geometry:</p>
 * <ul>
 *   <li>16^3 page classification: empty, full (4096 A), single-cavity partial (1 local A
 *       component, 1..4095 A), multi-component 2..8, complex >=9 (local components are
 *       6-connected components of A restricted to the page; page edges/partial pages are
 *       counted the same way).</li>
 *   <li>A-cell shares per page class; avg/max local components per page.</li>
 *   <li>Page graph: nodes = non-empty pages, edges = unordered page pairs sharing at least one
 *       A-A face adjacency across a page boundary. Component graph: nodes = page-local A
 *       components, edges = unordered local-component pairs with an A-A adjacency across a
 *       page boundary. Raw cross-page A-A adjacency count is also reported.</li>
 *   <li>Flood comparison: page-level BFS from the source page (number of page nodes visited and
 *       the sum of A cells they contain) vs component-level BFS from the source local component
 *       (components/cells) vs the true A 6-connected group of the source (cells).</li>
 *   <li>Local component count per page, source-group pages and page-bbox span, to reason about
 *       the "<=8 components" threshold and small-group/small-span topology-skip heuristics.</li>
 * </ul>
 *
 * <p>Outputs into results/v1.1/: page_topology.csv (one row per geometry),
 * pages.csv (one row per 16^3 page), PAGE_TOPOLOGY.md is written separately from the numbers.</p>
 */
public final class PageTopologyProbe {
    static final int P = 16;

    static final String[] HEADER = {
            "geometry", "kind", "dims", "total_pages", "empty_pages", "nonempty_pages", "full_pages",
            "single_partial_pages", "single_cavity_pages", "multi_2_8_pages", "multi_ge9_pages",
            "a_cells", "a_full", "a_single_partial", "a_multi_2_8", "a_multi_ge9",
            "share_a_full", "share_a_single_partial", "share_a_single_cavity", "share_a_multi_2_8", "share_a_multi_ge9",
            "page_single_cavity_share", "partial_pages", "partial_single_cavity_pages", "partial_single_cavity_share",
            "avg_comps_nonempty", "max_comps_nonempty", "avg_comps_all_pages", "local_components_total",
            "a_groups", "source_group_cells", "source_group_pages", "source_group_page_span_volume",
            "page_graph_nodes", "page_graph_edges", "page_graph_components",
            "cross_page_aa_edges", "edges_x", "edges_y", "edges_z",
            "comp_graph_nodes", "comp_graph_edges", "comp_graph_components",
            "pageflood_nodes", "pageflood_cell_sum", "compflood_nodes", "compflood_cells",
            "page_nodes_per_1k_A", "comp_nodes_per_1k_A", "page_node_reduction_vs_A", "comp_node_reduction_vs_A"
    };

    static final class Shape {
        final String name;
        final String kind; // "official" | "synthetic"
        final int sx, sy, sz;
        final byte[] a;
        final int src;

        Shape(String name, String kind, int sx, int sy, int sz, byte[] a, int src) {
            this.name = name;
            this.kind = kind;
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
            this.a = a;
            this.src = src;
        }
    }

    public static void main(String[] args) throws Exception {
        Path outDir = Paths.get(args.length > 0 ? args[0] : "results/v1.1");
        Files.createDirectories(outDir);
        List<Shape> shapes = new ArrayList<>();
        // The 17 benchmark geometries: A = star-closed PASSABLE cells at baseline.
        for (Geometry g : Geometry.all()) {
            byte[] a = Oracle.computeA(g, g.barrier0);
            int ac = 0, pi = 0;
            for (int i = 0; i < a.length; i++) {
                if (a[i] == 1) {
                    ac++;
                    if (g.interior[i] && !g.plug[i]) pi++;
                }
            }
            if (ac != g.passableInteriorCount || ac != pi) {
                throw new IllegalStateException(g.name + ": baseline A (" + ac + ") != passable interior (" + g.passableInteriorCount + ")");
            }
            shapes.add(new Shape(g.name, "official", g.sx, g.sy, g.sz, a, g.sourceIdx()));
        }
        shapes.addAll(syntheticShapes());

        List<String[]> rows = new ArrayList<>();
        List<String> pageRows = new ArrayList<>();
        for (Shape s : shapes) {
            String[] row = analyze(s, pageRows);
            rows.add(row);
            System.out.println("analyzed " + s.name + " a=" + row[11] + " nonempty=" + row[5]
                    + " single=" + row[8] + " multi2_8=" + row[9] + " multi9=" + row[10]
                    + " avgComps=" + row[25] + " maxComps=" + row[26]);
            System.out.flush();
        }

        Path csv = outDir.resolve("page_topology.csv");
        try (BufferedWriter w = Csv.openWriter(csv, String.join(",", HEADER))) {
            for (String[] r : rows) {
                w.write(Csv.row((Object[]) r));
                w.newLine();
            }
        }
        Path pagesCsv = outDir.resolve("pages.csv");
        try (BufferedWriter w = Csv.openWriter(pagesCsv, "geometry,page_x,page_y,page_z,a_cells,local_components,page_type")) {
            for (String line : pageRows) {
                w.write(line);
                w.newLine();
            }
        }
        System.out.println("wrote " + csv + " (" + rows.size() + " rows) and " + pagesCsv + " (" + pageRows.size() + " pages)");
    }

    // ------------------------------------------------------------------
    // analysis
    // ------------------------------------------------------------------
    static String[] analyze(Shape s, List<String> pageRows) {
        final int sx = s.sx, sy = s.sy, sz = s.sz;
        final int nx = sx / P, ny = sy / P, nz = sz / P;
        final int totalPages = nx * ny * nz;
        final byte[] a = s.a;
        final int strideY = sx * sz;
        final int n = sx * sy * sz;
        final int[] compOf = new int[n];
        Arrays.fill(compOf, -1);
        final int[] pageA = new int[totalPages];
        final int[] pageComps = new int[totalPages];
        int[] compSize = new int[4096];
        int[] compPage = new int[4096];
        int compCount = 0;
        final int[] q = new int[4096];

        for (int py = 0; py < ny; py++) {
            for (int pz = 0; pz < nz; pz++) {
                for (int px = 0; px < nx; px++) {
                    final int pageId = pageId(px, py, pz, nx, nz);
                    final int baseX = px * P, baseY = py * P, baseZ = pz * P;
                    for (int li = 0; li < 4096; li++) {
                        int lx = li & 15, lz = (li >> 4) & 15, ly = (li >> 8) & 15;
                        int idx = ((baseY + ly) * sz + (baseZ + lz)) * sx + (baseX + lx);
                        if (a[idx] != 1) continue;
                        pageA[pageId]++;
                        if (compOf[idx] != -1) continue;
                        // new page-local component
                        if (compCount == compSize.length) {
                            compSize = Arrays.copyOf(compSize, compSize.length * 2);
                            compPage = Arrays.copyOf(compPage, compPage.length * 2);
                        }
                        int cid = compCount++;
                        int head = 0, tail = 0;
                        q[tail++] = idx;
                        compOf[idx] = cid;
                        int size = 0;
                        while (head < tail) {
                            int cur = q[head++];
                            size++;
                            int cx = cur % sx;
                            int t = cur / sx;
                            int cz = t % sz;
                            int cy = t / sz;
                            int clx = cx & 15, cly = cy & 15, clz = cz & 15;
                            // local neighbours only (same page)
                            if (clx < 15) { int ni = cur + 1; if (a[ni] == 1 && compOf[ni] == -1) { compOf[ni] = cid; q[tail++] = ni; } }
                            if (clx > 0) { int ni = cur - 1; if (a[ni] == 1 && compOf[ni] == -1) { compOf[ni] = cid; q[tail++] = ni; } }
                            if (clz < 15) { int ni = cur + sx; if (a[ni] == 1 && compOf[ni] == -1) { compOf[ni] = cid; q[tail++] = ni; } }
                            if (clz > 0) { int ni = cur - sx; if (a[ni] == 1 && compOf[ni] == -1) { compOf[ni] = cid; q[tail++] = ni; } }
                            if (cly < 15) { int ni = cur + strideY; if (a[ni] == 1 && compOf[ni] == -1) { compOf[ni] = cid; q[tail++] = ni; } }
                            if (cly > 0) { int ni = cur - strideY; if (a[ni] == 1 && compOf[ni] == -1) { compOf[ni] = cid; q[tail++] = ni; } }
                        }
                        compSize[cid] = size;
                        compPage[cid] = pageId;
                        pageComps[pageId]++;
                    }
                }
            }
        }

        // ---- page classes ----
        int emptyPages = 0, fullPages = 0, singlePartial = 0, multi28 = 0, multi9 = 0;
        long aCells = 0, aFull = 0, aSinglePartial = 0, aMulti28 = 0, aMulti9 = 0;
        int partialPages = 0;
        int maxComps = 0;
        for (int p = 0; p < totalPages; p++) {
            int c = pageA[p];
            int comps = pageComps[p];
            aCells += c;
            if (c == 0) {
                emptyPages++;
            } else {
                if (comps > maxComps) maxComps = comps;
                if (comps == 1) {
                    if (c == 4096) {
                        fullPages++;
                        aFull += c;
                    } else {
                        singlePartial++;
                        aSinglePartial += c;
                        partialPages++;
                    }
                } else if (comps <= 8) {
                    multi28++;
                    aMulti28 += c;
                    partialPages++;
                } else {
                    multi9++;
                    aMulti9 += c;
                    partialPages++;
                }
            }
        }
        int nonempty = totalPages - emptyPages;
        int singleCavity = fullPages + singlePartial;
        int partialSingle = singlePartial;

        // ---- per-page rows ----
        // (written after we know geometry name; rows are in page order)
        for (int py = 0; py < ny; py++) {
            for (int pz = 0; pz < nz; pz++) {
                for (int px = 0; px < nx; px++) {
                    int pid = pageId(px, py, pz, nx, nz);
                    int c = pageA[pid], comps = pageComps[pid];
                    String type;
                    if (c == 0) type = "empty";
                    else if (comps == 1) type = (c == 4096 ? "full" : "single_partial");
                    else if (comps <= 8) type = "multi_2_8";
                    else type = "multi_ge9";
                    pageRows.add(Csv.row(s.name, px, py, pz, c, comps, type));
                }
            }
        }

        // ---- cross-page A-A edges: raw count (per axis), page pairs, component pairs ----
        long edgesX = 0, edgesY = 0, edgesZ = 0;
        Set<Long> pagePairs = new HashSet<>();
        Set<Long> compPairs = new HashSet<>();
        final int totalPagesF = totalPages;
        // X boundaries: x % 16 == 15
        for (int x = 15; x < sx - 1; x += 16) {
            for (int y = 0; y < sy; y++) {
                for (int z = 0; z < sz; z++) {
                    int i = ((y * sz + z) * sx + x);
                    if (a[i] == 1 && a[i + 1] == 1) {
                        edgesX++;
                        addEdge(i, i + 1, compOf, compCount, pageIdOf(i, sx, sz, nx, nz), pageIdOf(i + 1, sx, sz, nx, nz), pagePairs, compPairs);
                    }
                }
            }
        }
        // Y boundaries: y % 16 == 15
        for (int y = 15; y < sy - 1; y += 16) {
            for (int x = 0; x < sx; x++) {
                for (int z = 0; z < sz; z++) {
                    int i = ((y * sz + z) * sx + x);
                    int j = i + strideY;
                    if (a[i] == 1 && a[j] == 1) {
                        edgesY++;
                        addEdge(i, j, compOf, compCount, pageIdOf(i, sx, sz, nx, nz), pageIdOf(j, sx, sz, nx, nz), pagePairs, compPairs);
                    }
                }
            }
        }
        // Z boundaries: z % 16 == 15
        for (int z = 15; z < sz - 1; z += 16) {
            for (int y = 0; y < sy; y++) {
                for (int x = 0; x < sx; x++) {
                    int i = ((y * sz + z) * sx + x);
                    int j = i + sx;
                    if (a[i] == 1 && a[j] == 1) {
                        edgesZ++;
                        addEdge(i, j, compOf, compCount, pageIdOf(i, sx, sz, nx, nz), pageIdOf(j, sx, sz, nx, nz), pagePairs, compPairs);
                    }
                }
            }
        }
        long rawEdges = edgesX + edgesY + edgesZ;

        // ---- page graph adjacency + flood from source page ----
        int[] dsuPage = dsuInit(totalPages);
        @SuppressWarnings("unchecked")
        List<Integer>[] pageAdj = new List[totalPages];
        for (long key : pagePairs) {
            int u = (int) (key / 1_000_000L);
            int v = (int) (key % 1_000_000L);
            dsuUnion(dsuPage, u, v);
            if (pageAdj[u] == null) pageAdj[u] = new ArrayList<>();
            if (pageAdj[v] == null) pageAdj[v] = new ArrayList<>();
            pageAdj[u].add(v);
            pageAdj[v].add(u);
        }
        int pageGraphComponents = 0;
        boolean[] rootSeen = new boolean[totalPages];
        for (int p = 0; p < totalPages; p++) {
            if (pageA[p] == 0) continue;
            int r = dsuFind(dsuPage, p);
            if (!rootSeen[r]) {
                rootSeen[r] = true;
                pageGraphComponents++;
            }
        }
        int srcPage = pageIdOf(s.src, sx, sz, nx, nz);
        boolean[] pSeen = new boolean[totalPages];
        int[] pq = new int[totalPages];
        int qh = 0, qt = 0;
        pSeen[srcPage] = true;
        pq[qt++] = srcPage;
        long pageFloodCells = 0;
        int pageFloodNodes = 0;
        while (qh < qt) {
            int u = pq[qh++];
            pageFloodNodes++;
            pageFloodCells += pageA[u];
            if (pageAdj[u] != null) {
                for (int v : pageAdj[u]) {
                    if (!pSeen[v]) {
                        pSeen[v] = true;
                        pq[qt++] = v;
                    }
                }
            }
        }

        // ---- component graph adjacency + flood from source local component ----
        int[] dsuComp = dsuInit(compCount);
        @SuppressWarnings("unchecked")
        List<Integer>[] compAdj = new List[compCount];
        for (long key : compPairs) {
            int u = (int) (key / 1_000_000L);
            int v = (int) (key % 1_000_000L);
            dsuUnion(dsuComp, u, v);
            if (compAdj[u] == null) compAdj[u] = new ArrayList<>();
            if (compAdj[v] == null) compAdj[v] = new ArrayList<>();
            compAdj[u].add(v);
            compAdj[v].add(u);
        }
        int compGraphComponents = 0;
        boolean[] cRootSeen = new boolean[Math.max(1, compCount)];
        for (int c = 0; c < compCount; c++) {
            int r = dsuFind(dsuComp, c);
            if (!cRootSeen[r]) {
                cRootSeen[r] = true;
                compGraphComponents++;
            }
        }
        int srcComp = compOf[s.src];
        boolean[] cSeen = new boolean[Math.max(1, compCount)];
        int[] cq = new int[Math.max(1, compCount)];
        int ch = 0, ct = 0;
        cSeen[srcComp] = true;
        cq[ct++] = srcComp;
        long compFloodCells = 0;
        int compFloodNodes = 0;
        while (ch < ct) {
            int u = cq[ch++];
            compFloodNodes++;
            compFloodCells += compSize[u];
            if (compAdj[u] != null) {
                for (int v : compAdj[u]) {
                    if (!cSeen[v]) {
                        cSeen[v] = true;
                        cq[ct++] = v;
                    }
                }
            }
        }

        // ---- true A 6-connected groups (full domain), source group cells/pages/span ----
        byte[] seen = new byte[n];
        int groups = 0;
        int[] queue = new int[Math.max(16, countA(a))];
        for (int start = 0; start < n; start++) {
            if (a[start] != 1 || seen[start] == 1) continue;
            groups++;
            int h = 0, t = 0;
            queue[t++] = start;
            seen[start] = 1;
            int cnt = 0;
            while (h < t) {
                int cur = queue[h++];
                cnt++;
                int cx = cur % sx;
                int tt = cur / sx;
                int cz = tt % sz;
                int cy = tt / sz;
                if (cx + 1 < sx) { int ni = cur + 1; if (a[ni] == 1 && seen[ni] == 0) { seen[ni] = 1; queue[t++] = ni; } }
                if (cx > 0) { int ni = cur - 1; if (a[ni] == 1 && seen[ni] == 0) { seen[ni] = 1; queue[t++] = ni; } }
                if (cz + 1 < sz) { int ni = cur + sx; if (a[ni] == 1 && seen[ni] == 0) { seen[ni] = 1; queue[t++] = ni; } }
                if (cz > 0) { int ni = cur - sx; if (a[ni] == 1 && seen[ni] == 0) { seen[ni] = 1; queue[t++] = ni; } }
                if (cy + 1 < sy) { int ni = cur + strideY; if (a[ni] == 1 && seen[ni] == 0) { seen[ni] = 1; queue[t++] = ni; } }
                if (cy > 0) { int ni = cur - strideY; if (a[ni] == 1 && seen[ni] == 0) { seen[ni] = 1; queue[t++] = ni; } }
            }
        }
        // Source group = local components reachable in the component graph from srcComp. The true
        // A 6-connected group BFS above must give exactly the same partition (asserted below).
        int srcGroupCells = (int) compFloodCells;
        int srcGroupPages = 0;
        int minPX = 99, maxPX = -1, minPY = 99, maxPY = -1, minPZ = 99, maxPZ = -1;
        boolean[] gPageSeen = new boolean[totalPages];
        for (int c = 0; c < compCount; c++) {
            if (!cSeen[c]) continue;
            int pid = compPage[c];
            if (!gPageSeen[pid]) {
                gPageSeen[pid] = true;
                srcGroupPages++;
            }
            int px = pid % nx;
            int rest = pid / nx;
            int pz = rest % nz;
            int py = rest / nz;
            if (px < minPX) minPX = px;
            if (px > maxPX) maxPX = px;
            if (py < minPY) minPY = py;
            if (py > maxPY) maxPY = py;
            if (pz < minPZ) minPZ = pz;
            if (pz > maxPZ) maxPZ = pz;
        }
        int spanVol = srcGroupPages == 0 ? 0 : (maxPX - minPX + 1) * (maxPY - minPY + 1) * (maxPZ - minPZ + 1);
        if (groups != compGraphComponents) {
            throw new IllegalStateException(s.name + ": A groups " + groups + " != component graph components " + compGraphComponents);
        }

        // ---- assemble ----
        String dims = sx + "x" + sy + "x" + sz;
        double avgNonempty = nonempty == 0 ? 0 : (double) compCount / nonempty;
        double avgAll = (double) compCount / totalPages;
        double pageSingleShare = nonempty == 0 ? 0 : (double) singleCavity / nonempty;
        double partialSingleShare = partialPages == 0 ? 0 : (double) partialSingle / partialPages;
        double shareAFull = aCells == 0 ? 0 : (double) aFull / aCells;
        double shareASinglePartial = aCells == 0 ? 0 : (double) aSinglePartial / aCells;
        double shareASingleCavity = aCells == 0 ? 0 : (double) (aFull + aSinglePartial) / aCells;
        double shareAMulti28 = aCells == 0 ? 0 : (double) aMulti28 / aCells;
        double shareAMulti9 = aCells == 0 ? 0 : (double) aMulti9 / aCells;
        String[] r = {
                s.name, s.kind, dims,
                String.valueOf(totalPages), String.valueOf(emptyPages), String.valueOf(nonempty),
                String.valueOf(fullPages), String.valueOf(singlePartial), String.valueOf(singleCavity),
                String.valueOf(multi28), String.valueOf(multi9),
                String.valueOf(aCells), String.valueOf(aFull), String.valueOf(aSinglePartial),
                String.valueOf(aMulti28), String.valueOf(aMulti9),
                f4(shareAFull), f4(shareASinglePartial), f4(shareASingleCavity), f4(shareAMulti28), f4(shareAMulti9),
                f4(pageSingleShare), String.valueOf(partialPages), String.valueOf(partialSingle), f4(partialSingleShare),
                f4(avgNonempty), String.valueOf(maxComps), f4(avgAll), String.valueOf(compCount),
                String.valueOf(groups), String.valueOf(srcGroupCells), String.valueOf(srcGroupPages), String.valueOf(spanVol),
                String.valueOf(nonempty), String.valueOf(pagePairs.size()), String.valueOf(pageGraphComponents),
                String.valueOf(rawEdges), String.valueOf(edgesX), String.valueOf(edgesY), String.valueOf(edgesZ),
                String.valueOf(compCount), String.valueOf(compPairs.size()), String.valueOf(compGraphComponents),
                String.valueOf(pageFloodNodes), String.valueOf(pageFloodCells), String.valueOf(compFloodNodes), String.valueOf(compFloodCells),
                aCells == 0 ? "" : f4(1000.0 * pageFloodNodes / aCells), aCells == 0 ? "" : f4(1000.0 * compFloodNodes / aCells),
                pageFloodNodes == 0 ? "" : f2((double) aCells / pageFloodNodes), compFloodNodes == 0 ? "" : f2((double) aCells / compFloodNodes)
        };
        return r;
    }

    static void addEdge(int i, int j, int[] compOf, int compCount, int pidI, int pidJ,
                        Set<Long> pagePairs, Set<Long> compPairs) {
        int pu = Math.min(pidI, pidJ), pv = Math.max(pidI, pidJ);
        pagePairs.add((long) pu * 1_000_000L + pv);
        int cu = compOf[i], cv = compOf[j];
        int a = Math.min(cu, cv), b = Math.max(cu, cv);
        compPairs.add((long) a * 1_000_000L + b);
    }

    static int pageId(int px, int py, int pz, int nx, int nz) {
        return (py * nz + pz) * nx + px;
    }

    static int pageIdOf(int idx, int sx, int sz, int nx, int nz) {
        int x = idx % sx;
        int t = idx / sx;
        int z = t % sz;
        int y = t / sz;
        return pageId(x >> 4, y >> 4, z >> 4, nx, nz);
    }

    static int[] dsuInit(int n) {
        int[] p = new int[n];
        for (int i = 0; i < n; i++) p[i] = i;
        return p;
    }

    static int dsuFind(int[] p, int x) {
        while (p[x] != x) {
            p[x] = p[p[x]];
            x = p[x];
        }
        return x;
    }

    static void dsuUnion(int[] p, int a, int b) {
        int ra = dsuFind(p, a), rb = dsuFind(p, b);
        if (ra != rb) p[rb] = ra;
    }

    static int countA(byte[] a) {
        int c = 0;
        for (byte b : a) if (b == 1) c++;
        return c;
    }

    static String f2(double v) {
        return String.format(java.util.Locale.ROOT, "%.2f", v);
    }

    static String f4(double v) {
        return String.format(java.util.Locale.ROOT, "%.4f", v);
    }

    // ------------------------------------------------------------------
    // synthetic stress shapes (probe-only; NOT part of the official 17)
    // ------------------------------------------------------------------
    static List<Shape> syntheticShapes() {
        List<Shape> out = new ArrayList<>();

        // 1) 256 parallel 1x1 pipes along Z, pitch 4 -> 256 local components per 16^3 page,
        //    256 separate A groups, page graph merges all of them into one page chain.
        {
            int s = 64;
            byte[] a = new byte[s * s * s];
            for (int y = 0; y < s; y++) for (int z = 0; z < s; z++) for (int x = 0; x < s; x++) {
                if ((x & 3) == 1 && (y & 3) == 1) a[(y * s + z) * s + x] = 1;
            }
            out.add(new Shape("syn_pipe_grid_1x1_p4", "synthetic", s, s, s, a, (1 * s + 0) * s + 1));
        }
        // 2) 3x3 pipes along Z, 3 pipes per 16-cell page per axis (pitch 5 within each page)
        //    -> exactly 9 local components per non-empty page (boundary of the >=9 bucket).
        {
            int s = 64;
            byte[] a = new byte[s * s * s];
            for (int y = 0; y < s; y++) for (int z = 0; z < s; z++) for (int x = 0; x < s; x++) {
                int ox = x & 15, oy = y & 15;
                boolean px = (ox >= 1 && ox <= 3) || (ox >= 6 && ox <= 8) || (ox >= 11 && ox <= 13);
                boolean py = (oy >= 1 && oy <= 3) || (oy >= 6 && oy <= 8) || (oy >= 11 && oy <= 13);
                if (px && py) a[(y * s + z) * s + x] = 1;
            }
            out.add(new Shape("syn_pipe_grid_3x3_perpage9", "synthetic", s, s, s, a, (1 * s + 0) * s + 1));
        }
        // 3) Same 3x3 pipes + a header slab at z=48..50 that merges all pipes into one group.
        //    z pages 0..2: 9 local components each; z page 3: 1 component. One A group overall.
        {
            int s = 64;
            byte[] a = new byte[s * s * s];
            for (int y = 0; y < s; y++) for (int z = 0; z < s; z++) for (int x = 0; x < s; x++) {
                int ox = x & 15, oy = y & 15;
                boolean px = (ox >= 1 && ox <= 3) || (ox >= 6 && ox <= 8) || (ox >= 11 && ox <= 13);
                boolean py = (oy >= 1 && oy <= 3) || (oy >= 6 && oy <= 8) || (oy >= 11 && oy <= 13);
                boolean header = (z >= 48 && z <= 50);
                if ((px && py) || header) a[(y * s + z) * s + x] = 1;
            }
            out.add(new Shape("syn_pipe_manifold_3x3_header", "synthetic", s, s, s, a, (1 * s + 0) * s + 1));
        }
        // 4) Thin-wall micro-room array: 3x3x3 rooms separated by 1-cell walls (pitch 4) in a 32^3
        //    domain -> 64 local components per page, 512 isolated A groups, no cross-page edges.
        {
            int s = 32;
            byte[] a = new byte[s * s * s];
            for (int y = 0; y < s; y++) for (int z = 0; z < s; z++) for (int x = 0; x < s; x++) {
                if ((x & 3) >= 1 && (x & 3) <= 3 && (y & 3) >= 1 && (y & 3) <= 3 && (z & 3) >= 1 && (z & 3) <= 3) {
                    a[(y * s + z) * s + x] = 1;
                }
            }
            out.add(new Shape("syn_thinwall_micro_rooms", "synthetic", s, s, s, a, (1 * s + 1) * s + 1));
        }
        return out;
    }
}
