package dev.starbeam.engine;

/**
 * Lazily maintained local topology of one 16×16×16 page (1.1 engine).
 *
 * <p>A page's local A cells are partitioned into 6-connected <em>local components</em> using only
 * in-page adjacency. The topology is independent of global group ids: a local component is always
 * a subset of exactly one global group, and its global group can be read from any of its cells.
 * Cross-page adjacency is not stored separately; it is derived from the labels of the two pages
 * while a flood expands a component, which keeps invalidation strictly page-local (an edit in page
 * P never requires relabelling page Q).</p>
 *
 * <p>States:</p>
 * <ul>
 *   <li>{@link #SINGLE}: the page's A is one local component (single cavity, including partial /
 *       edge pages). Labels are all 0 and one component cell list holds every A cell of the page.</li>
 *   <li>{@link #MULTI}: 2..8 local components. Per-cell local labels + per-component cell lists are
 *       persisted and exposed to the advanced flood as graph nodes.</li>
 *   <li>{@link #COMPLEX}: at least 9 local components. No labels / cell lists are persisted and no
 *       graph nodes are exposed; a flood reaching the page degrades to cell-level traversal in the
 *       page (and continues across its boundary).</li>
 * </ul>
 *
 * <p>{@link #UNBUILT} pages have no object at all. A dirty page is one whose previously built
 * topology was invalidated by an A-set change; it is rebuilt on demand by the next flood that needs
 * it. Pages belonging only to skipped small groups are never built (see
 * {@code SealEngine.TINY_GROUP_CELLS}).</p>
 *
 * <p>{@code visitStamp}/{@code visitClass} are transient scratch arrays used by the flood (a flood
 * token plus a union-find seed class); they are reset whenever the page is rebuilt.</p>
 */
final class PageTopology {
    static final byte UNBUILT = 0;
    static final byte SINGLE = 1;
    static final byte MULTI = 2;
    static final byte COMPLEX = 3;

    static final int PAGE_CELLS = 4096;

    byte state;
    /** Number of A cells in the page at build time. */
    int aCount;
    /** 1 for SINGLE, 2..8 for MULTI, 0 for COMPLEX (the count is not persisted). */
    int compCount;
    /** 4096 entries: 0..compCount-1 for A cells, -1 for non-A. Null for COMPLEX. */
    byte[] labels;
    /** Local indices (x | z<<4 | y<<8) of all A cells grouped by component. Null for COMPLEX. */
    int[] cells;
    /** Start offset of each component in {@link #cells}; length compCount+1. */
    int[] offsets;
    /** Size of each component; length compCount. */
    int[] sizes;

    int[] visitStamp;
    int[] visitClass;

    private PageTopology() {
    }

    static PageTopology single(byte[] labels, int[] cells, int aCount) {
        PageTopology t = new PageTopology();
        t.state = SINGLE;
        t.aCount = aCount;
        t.compCount = 1;
        t.labels = labels;
        t.cells = cells;
        t.offsets = new int[]{0, aCount};
        t.sizes = new int[]{aCount};
        t.visitStamp = new int[1];
        t.visitClass = new int[1];
        return t;
    }

    static PageTopology multi(byte[] labels, int[] cells, int[] offsets, int[] sizes, int aCount) {
        PageTopology t = new PageTopology();
        t.state = MULTI;
        t.aCount = aCount;
        t.compCount = sizes.length;
        t.labels = labels;
        t.cells = cells;
        t.offsets = offsets;
        t.sizes = sizes;
        t.visitStamp = new int[t.compCount];
        t.visitClass = new int[t.compCount];
        return t;
    }

    static PageTopology complex(int aCount) {
        PageTopology t = new PageTopology();
        t.state = COMPLEX;
        t.aCount = aCount;
        t.compCount = 0;
        return t;
    }

    /** A human-readable state name used by stats and archives. */
    static String stateName(byte state) {
        switch (state) {
            case SINGLE:
                return "SINGLE";
            case MULTI:
                return "MULTI";
            case COMPLEX:
                return "COMPLEX";
            default:
                return "UNBUILT";
        }
    }

    /** Number of local components in a clean page (1..8); 0 for COMPLEX. */
    int componentCount() {
        return state == COMPLEX ? 0 : compCount;
    }
}
