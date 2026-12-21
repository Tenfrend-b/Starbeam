package dev.starbeam.engine;

/**
 * Two-level ownership partition of one 16×16×16 page (Path B prototype).
 *
 * <p>A page's A cells are partitioned into its 6-connected <em>local components</em>. Each local
 * component is owned by one <em>block</em> (the ownership unit stored in the high 32 bits of the
 * {@link AIndex} value; the low 32 bits are the cell's index inside the block's cell list). A block
 * belongs to exactly one group ({@code SealEngine.blockOwner[block]}).</p>
 *
 * <p>Only the block ids are kept here; the cells themselves live in the block's {@code LongList}
 * (so the per-cell memory is the same as the 1.1 flat member lists). The component order is the
 * canonical local-component discovery order (ascending local-index scan + BFS), which is also the
 * order {@link SealEngine}'s page topology builder uses.</p>
 *
 * <p>Splits and merges only re-point {@code blockOwner} / splice block lists: no per-cell owner
 * value is rewritten. A page is re-partitioned (and its cells' block ids/indexes rewritten, at most
 * 4096 cells) only when the A set inside that page changes.</p>
 */
final class PageBlocks {
    /** Block id for each local component, in canonical local-component order. */
    final int[] blockIds;
    /**
     * Number of A cells in the page. Updated on re-partition and decremented by the fast-negation
     * path when a single cell is detached without re-partitioning the page.
     */
    int aCount;

    PageBlocks(int[] blockIds, int aCount) {
        this.blockIds = blockIds;
        this.aCount = aCount;
    }

    int compCount() {
        return blockIds.length;
    }
}
