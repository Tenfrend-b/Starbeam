package dev.starbeam.engine;

import java.util.ArrayList;
import java.util.List;

/**
 * Independent group archive, Starbeam 1.1 format (v2). Deliberately NOT compatible with the 1.0
 * tree archive (v1): there are no arm directions, no root/anchor and no tree. The archive stores
 *
 * <ul>
 *   <li>metadata (world, origin, revision, epoch, policy, island, domain size);</li>
 *   <li>one GROUP record per A group with its member positions (and optionally B boundary cells with
 *       block types, only when the caller supplies a {@link BTypeLookup});</li>
 *   <li>one PAGE record per non-empty 16<sup>3</sup> page with the lazily maintained local topology:
 *       {@code SINGLE} (one local component), {@code MULTI} (2..8 local components with sizes and
 *       per-component local cell indices), {@code COMPLEX} (&gt;=9 local components; no local
 *       topology is persisted), {@code SKIPPED} (all A cells belong to small/skip groups) or
 *       {@code DIRTY} (nothing maintained yet; lazy rebuild on demand);</li>
 *   <li>canonical {@code EDGE} records: undirected cross-page adjacency between clean local
 *       components ({@code pageA < pageB}); complex / skipped / dirty pages expose no graph nodes
 *       and therefore have no EDGE records.</li>
 * </ul>
 *
 * <p>B is derived and optional: the topology never depends on B. {@link #loadInto} restores and
 * validates A groups, page topologies and cross-page edges (and optional B consistency) and leaves
 * the engine's lazy B verdict cache unpopulated.</p>
 *
 * <p>Text layout (one record per line):</p>
 * <pre>
 * #STARBEAM-GROUP-ARCHIVE v2
 * #engine 1.1 format 1.1 topology pages16
 * #world &lt;name&gt; origin x y z revision r epoch e policy p domain sx sy sz island &lt;rest&gt;
 * GROUP &lt;id&gt; size &lt;n&gt; bsize &lt;m&gt;
 * A x y z
 * B x y z P|B &lt;type&gt;                       (optional; only when a BTypeLookup was supplied)
 * END
 * PAGE &lt;page&gt; SINGLE &lt;aCount&gt;
 * PAGE &lt;page&gt; MULTI &lt;aCount&gt; &lt;k&gt; &lt;size0&gt; ... &lt;sizek-1&gt;
 * C &lt;compIndex&gt; &lt;localIndex&gt; &lt;localIndex&gt; ...
 * PAGE &lt;page&gt; COMPLEX &lt;aCount&gt;
 * PAGE &lt;page&gt; SKIPPED &lt;aCount&gt;
 * PAGE &lt;page&gt; DIRTY &lt;aCount&gt;
 * EDGE &lt;pageA&gt; &lt;compA&gt; &lt;pageB&gt; &lt;compB&gt;
 * </pre>
 * <p>{@code page} is the compact AIndex/BinaryStarMap page index (x-page fastest, then z, then y).
 * {@code localIndex} is the 12-bit in-page local index {@code x | z<<4 | y<<8} (0..4095), NOT an
 * index into a page's A list. Local components are numbered 0..k-1 in archive order.</p>
 */
public final class GroupArchive {
    public static final String MAGIC = "#STARBEAM-GROUP-ARCHIVE v2";
    public static final String ENGINE_VERSION = "1.1";
    public static final int FORMAT_VERSION = 2;

    public static final String PAGE_SINGLE = "SINGLE";
    public static final String PAGE_MULTI = "MULTI";
    public static final String PAGE_COMPLEX = "COMPLEX";
    public static final String PAGE_SKIPPED = "SKIPPED";
    public static final String PAGE_DIRTY = "DIRTY";

    private GroupArchive() {
    }

    @FunctionalInterface
    public interface BTypeLookup {
        /** @return a material/type name for a boundary cell, or "-" when unavailable */
        String typeAt(long localPos);
    }

    /** A group member position (no arm direction in 1.1). */
    public static final class AEntry {
        public int x, y, z;
    }

    /** Optional boundary cell with its map class and material type. */
    public static final class BEntry {
        public int x, y, z;
        public String type;
        /** true = PASSABLE, false = BARRIER */
        public boolean passable;
    }

    /** Undirected cross-page edge between clean local components; canonical: pageA &lt; pageB. */
    public static final class Edge {
        public int pageA, compA, pageB, compB;
    }

    /** Local page topology record. */
    public static final class PageRecord {
        public int page;
        /** One of {@link #PAGE_SINGLE}, {@link #PAGE_MULTI}, {@link #PAGE_COMPLEX},
         *  {@link #PAGE_SKIPPED}, {@link #PAGE_DIRTY}. */
        public String state;
        public int aCount;
        /** MULTI: 2..8. SINGLE: 1. COMPLEX/SKIPPED/DIRTY: 0. */
        public int compCount;
        /** MULTI only: declared size of each local component. */
        public int[] componentSizes;
        /** MULTI only: local indices (0..4095) of the cells of each local component. */
        public final List<int[]> components = new ArrayList<>();
    }

    public static final class GroupRecord {
        /** Diagnostic id; group ids are not stable across revisions/loads. */
        public int id;
        /** Declared member count (validated against {@link #a}); -1 if not declared. */
        public int size = -1;
        /** Declared optional B count; -1 if not declared. */
        public int bsize = -1;
        public final List<AEntry> a = new ArrayList<>();
        public final List<BEntry> b = new ArrayList<>();
    }

    public static final class Archive {
        public String world = "?";
        public int originX, originY, originZ;
        public long revision;
        public long epoch;
        public String policyVersion = "-";
        public String island = "-";
        /** Domain extents recorded at export; 0 = unspecified (any map domain accepted). */
        public int sizeX, sizeY, sizeZ;
        public final List<GroupRecord> groups = new ArrayList<>();
        public final List<PageRecord> pages = new ArrayList<>();
        public final List<Edge> edges = new ArrayList<>();
    }

    /** Exports the current engine state without B data (topology is warmed lazily by the engine). */
    public static Archive export(SealEngine engine) {
        return engine.exportArchive(null);
    }

    /** Exports groups + topology and, when {@code types != null}, optional B boundary cells/types. */
    public static Archive export(SealEngine engine, BTypeLookup types) {
        return engine.exportArchive(types);
    }

    public static String format(Archive ar) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append(MAGIC).append('\n');
        sb.append("#engine ").append(ENGINE_VERSION).append(" format 1.1 topology pages16\n");
        sb.append("#world ").append(sanitize(ar.world)).append(" origin ").append(ar.originX).append(' ')
                .append(ar.originY).append(' ').append(ar.originZ)
                .append(" revision ").append(ar.revision)
                .append(" epoch ").append(ar.epoch)
                .append(" policy ").append(sanitize(ar.policyVersion))
                .append(" domain ").append(ar.sizeX).append(' ').append(ar.sizeY).append(' ').append(ar.sizeZ)
                .append(" island ").append(ar.island == null ? "-" : ar.island.replace('\n', ' ').replace('\r', ' '))
                .append('\n');
        for (GroupRecord r : ar.groups) {
            sb.append("GROUP ").append(r.id)
                    .append(" size ").append(r.a.size())
                    .append(" bsize ").append(r.b.size()).append('\n');
            for (AEntry e : r.a) {
                sb.append("A ").append(e.x).append(' ').append(e.y).append(' ').append(e.z).append('\n');
            }
            for (BEntry e : r.b) {
                sb.append("B ").append(e.x).append(' ').append(e.y).append(' ').append(e.z).append(' ')
                        .append(e.passable ? 'P' : 'B').append(' ')
                        .append(e.type == null ? "-" : e.type.replace('\n', ' ').replace('\r', ' ')).append('\n');
            }
            sb.append("END\n");
        }
        for (PageRecord p : ar.pages) {
            sb.append("PAGE ").append(p.page).append(' ').append(p.state).append(' ').append(p.aCount);
            if (PAGE_MULTI.equals(p.state)) {
                int k = p.compCount;
                sb.append(' ').append(k);
                for (int c = 0; c < k; c++) {
                    int sz = p.componentSizes != null && c < p.componentSizes.length
                            ? p.componentSizes[c]
                            : (c < p.components.size() && p.components.get(c) != null ? p.components.get(c).length : 0);
                    sb.append(' ').append(sz);
                }
                sb.append('\n');
                for (int c = 0; c < k; c++) {
                    sb.append("C ").append(c);
                    int[] comp = c < p.components.size() ? p.components.get(c) : null;
                    if (comp != null) {
                        for (int li : comp) {
                            sb.append(' ').append(li);
                        }
                    }
                    sb.append('\n');
                }
            } else {
                sb.append('\n');
            }
        }
        for (Edge e : ar.edges) {
            sb.append("EDGE ").append(e.pageA).append(' ').append(e.compA).append(' ')
                    .append(e.pageB).append(' ').append(e.compB).append('\n');
        }
        return sb.toString();
    }

    private static String sanitize(String s) {
        if (s == null) {
            return "?";
        }
        return s.replace('\n', ' ').replace('\r', ' ').replace(' ', '_');
    }

    public static Archive parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("null archive text");
        }
        Archive ar = new Archive();
        String[] lines = text.split("\\R");
        int i = 0;
        while (i < lines.length && lines[i].trim().isEmpty()) {
            i++;
        }
        if (i >= lines.length || !MAGIC.equals(lines[i].trim())) {
            throw new IllegalArgumentException("not a Starbeam 1.1 group archive (missing v2 magic)");
        }
        i++;
        GroupRecord curGroup = null;
        PageRecord curPage = null;
        for (; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("#")) {
                if (line.startsWith("#engine")) {
                    String[] t = line.split("\\s+");
                    if (t.length < 2 || !ENGINE_VERSION.equals(t[1])) {
                        throw new IllegalArgumentException("unsupported archive engine version: " + line);
                    }
                } else if (line.startsWith("#world")) {
                    String[] t = line.split("\\s+");
                    if (t.length >= 2) {
                        ar.world = t[1];
                    }
                    int oi = indexOf(t, "origin");
                    if (oi >= 0) {
                        ar.originX = parseInt(t, oi + 1);
                        ar.originY = parseInt(t, oi + 2);
                        ar.originZ = parseInt(t, oi + 3);
                    }
                    int ri = indexOf(t, "revision");
                    if (ri >= 0) {
                        ar.revision = parseLong(t, ri + 1);
                    }
                    int ei = indexOf(t, "epoch");
                    if (ei >= 0) {
                        ar.epoch = parseLong(t, ei + 1);
                    }
                    int pi = indexOf(t, "policy");
                    if (pi >= 0) {
                        ar.policyVersion = t[pi + 1];
                    }
                    int di = indexOf(t, "domain");
                    if (di >= 0) {
                        ar.sizeX = parseInt(t, di + 1);
                        ar.sizeY = parseInt(t, di + 2);
                        ar.sizeZ = parseInt(t, di + 3);
                    }
                    int ii = indexOf(t, "island");
                    if (ii >= 0) {
                        ar.island = String.join(" ", java.util.Arrays.copyOfRange(t, ii + 1, t.length));
                    }
                }
                continue;
            }
            String[] t = line.split("\\s+");
            if (!t[0].equals("C")) {
                // PAGE/GROUP/END/EDGE all terminate a MULTI component section; only C belongs to it.
                curPage = null;
            }
            switch (t[0]) {
                case "GROUP": {
                    if (curGroup != null) {
                        throw new IllegalArgumentException("nested GROUP at line " + (i + 1));
                    }
                    if (t.length < 2) {
                        throw new IllegalArgumentException("bad GROUP line: " + line);
                    }
                    GroupRecord r = new GroupRecord();
                    r.id = parseInt(t, 1);
                    int si = indexOf(t, "size");
                    if (si >= 0) {
                        r.size = parseInt(t, si + 1);
                    }
                    int bi = indexOf(t, "bsize");
                    if (bi >= 0) {
                        r.bsize = parseInt(t, bi + 1);
                    }
                    ar.groups.add(r);
                    curGroup = r;
                    curPage = null;
                    break;
                }
                case "A": {
                    if (curGroup == null || t.length != 4) {
                        throw new IllegalArgumentException("bad A line: " + line);
                    }
                    AEntry e = new AEntry();
                    e.x = parseInt(t, 1);
                    e.y = parseInt(t, 2);
                    e.z = parseInt(t, 3);
                    curGroup.a.add(e);
                    break;
                }
                case "B": {
                    if (curGroup == null || t.length < 5) {
                        throw new IllegalArgumentException("bad B line: " + line);
                    }
                    BEntry e = new BEntry();
                    e.x = parseInt(t, 1);
                    e.y = parseInt(t, 2);
                    e.z = parseInt(t, 3);
                    if (t[4].equals("P")) {
                        e.passable = true;
                    } else if (t[4].equals("B")) {
                        e.passable = false;
                    } else {
                        throw new IllegalArgumentException("bad B class token: " + line);
                    }
                    e.type = t.length > 5 ? String.join(" ", java.util.Arrays.copyOfRange(t, 5, t.length)) : "-";
                    curGroup.b.add(e);
                    break;
                }
                case "END": {
                    if (curGroup == null) {
                        throw new IllegalArgumentException("END without GROUP at line " + (i + 1));
                    }
                    if (curGroup.size >= 0 && curGroup.size != curGroup.a.size()) {
                        throw new IllegalArgumentException("group " + curGroup.id + " declared size " + curGroup.size
                                + " but has " + curGroup.a.size() + " A entries");
                    }
                    if (curGroup.bsize >= 0 && curGroup.bsize != curGroup.b.size()) {
                        throw new IllegalArgumentException("group " + curGroup.id + " declared bsize " + curGroup.bsize
                                + " but has " + curGroup.b.size() + " B entries");
                    }
                    curGroup = null;
                    curPage = null;
                    break;
                }
                case "PAGE": {
                    if (curGroup != null) {
                        throw new IllegalArgumentException("PAGE inside GROUP at line " + (i + 1));
                    }
                    if (t.length < 4) {
                        throw new IllegalArgumentException("bad PAGE line: " + line);
                    }
                    PageRecord p = new PageRecord();
                    p.page = parseInt(t, 1);
                    p.state = t[2];
                    p.aCount = parseInt(t, 3);
                    if (PAGE_MULTI.equals(p.state)) {
                        if (t.length < 5) {
                            throw new IllegalArgumentException("bad MULTI PAGE line: " + line);
                        }
                        int k = parseInt(t, 4);
                        if (k < 2 || k > 8 || t.length != 5 + k) {
                            throw new IllegalArgumentException("bad MULTI component count/sizes: " + line);
                        }
                        p.compCount = k;
                        p.componentSizes = new int[k];
                        for (int c = 0; c < k; c++) {
                            p.componentSizes[c] = parseInt(t, 5 + c);
                            p.components.add(null);
                        }
                    } else if (PAGE_SINGLE.equals(p.state) || PAGE_COMPLEX.equals(p.state)
                            || PAGE_SKIPPED.equals(p.state) || PAGE_DIRTY.equals(p.state)) {
                        if (t.length != 4) {
                            throw new IllegalArgumentException("bad PAGE line: " + line);
                        }
                        p.compCount = PAGE_SINGLE.equals(p.state) ? 1 : 0;
                    } else {
                        throw new IllegalArgumentException("unknown page state: " + p.state);
                    }
                    ar.pages.add(p);
                    curPage = p;
                    break;
                }
                case "C": {
                    if (curPage == null || !PAGE_MULTI.equals(curPage.state) || t.length < 2) {
                        throw new IllegalArgumentException("bad C line: " + line);
                    }
                    if (curGroup != null) {
                        throw new IllegalArgumentException("C inside GROUP at line " + (i + 1));
                    }
                    int ci = parseInt(t, 1);
                    if (ci < 0 || ci >= curPage.compCount) {
                        throw new IllegalArgumentException("bad component index: " + line);
                    }
                    if (curPage.components.get(ci) != null) {
                        throw new IllegalArgumentException("duplicate C component " + ci + " for page " + curPage.page);
                    }
                    int[] comp = new int[t.length - 2];
                    for (int k = 0; k < comp.length; k++) {
                        comp[k] = parseInt(t, 2 + k);
                    }
                    curPage.components.set(ci, comp);
                    break;
                }
                case "EDGE": {
                    if (curPage != null || curGroup != null) {
                        throw new IllegalArgumentException("EDGE inside record at line " + (i + 1));
                    }
                    if (t.length != 5) {
                        throw new IllegalArgumentException("bad EDGE line: " + line);
                    }
                    Edge e = new Edge();
                    e.pageA = parseInt(t, 1);
                    e.compA = parseInt(t, 2);
                    e.pageB = parseInt(t, 3);
                    e.compB = parseInt(t, 4);
                    ar.edges.add(e);
                    break;
                }
                default:
                    throw new IllegalArgumentException("unknown archive line: " + line);
            }
        }
        if (curGroup != null) {
            throw new IllegalArgumentException("unterminated GROUP " + curGroup.id);
        }
        for (PageRecord p : ar.pages) {
            if (PAGE_MULTI.equals(p.state)) {
                for (int c = 0; c < p.compCount; c++) {
                    if (p.components.get(c) == null) {
                        throw new IllegalArgumentException("page " + p.page + " missing C line for component " + c);
                    }
                }
            }
        }
        return ar;
    }

    private static int parseInt(String[] t, int idx) {
        if (idx < 0 || idx >= t.length) {
            throw new IllegalArgumentException("missing integer field");
        }
        return Integer.parseInt(t[idx]);
    }

    private static long parseLong(String[] t, int idx) {
        if (idx < 0 || idx >= t.length) {
            throw new IllegalArgumentException("missing long field");
        }
        return Long.parseLong(t[idx]);
    }

    private static int indexOf(String[] a, String s) {
        for (int i = 0; i < a.length; i++) {
            if (a[i].equals(s)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Installs archive groups, maintained page topologies, cross-page edges and optional B state
     * into an engine whose StarMap already contains the matching baseline. Fail-closed: validation
     * precedes any live mutation.
     *
     * @throws IllegalArgumentException if the archive is structurally invalid or inconsistent with
     *                                  the current StarMap
     */
    public static void loadInto(SealEngine engine, Archive ar) {
        engine.importArchive(ar);
    }

    /** Compares an archive against the engine's current A partition, topology, edges and B. */
    public static void verifyAgainst(SealEngine engine, Archive ar) {
        engine.verifyArchiveAgainst(ar);
    }
}
