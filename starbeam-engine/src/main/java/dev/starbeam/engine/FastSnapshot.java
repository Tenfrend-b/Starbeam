package dev.starbeam.engine;

import java.nio.charset.StandardCharsets;

/**
 * Self-contained fast snapshot: raw StarMap pages plus the complete A/group/block layout in one
 * binary file. It is the cold-load path for region archives: unlike the SBM + GroupArchive pair it
 * needs no baseline re-index, no text parse, no per-A validation BFS and no CRC-per-page framing.
 * Page-local topology is derived state and is rebuilt lazily after load.
 *
 * <p>File layout (big-endian, CRC32C trailer over all preceding bytes):</p>
 * <pre>
 *   magic "SBSNAP01" | version=1
 *   sizeX sizeY sizeZ | pagesX pagesY pagesZ pagesTotal
 *   revision epoch | originX originY originZ
 *   aCount groupCount blockCount pageSectionCount
 *   world(string) policy(string) island(string)
 *   pageState[pagesTotal]
 *   mixedCount { page:int, passableWords: long[64] }
 *   page sections: { page int, aCount int, blockCount int,
 *                    { ownerGroup int, cellCount int, localIndex u16[cellCount] } }
 *   CRC32C (long)
 * </pre>
 */
public final class FastSnapshot {
    public static final byte[] MAGIC = "SBSNAP01".getBytes(StandardCharsets.US_ASCII);
    public static final int VERSION = 1;
    public static final int PAGE_CELLS = 4096;
    public static final int MIXED_WORDS = 64;
    public static final int MIXED_BYTES = 512;
    public static final int MIN_PAGE_A_FOR_DENSE = 24;
    /** Last load phase timings: [read, crc+parse header, map install, engine fill]. Diagnostics. */
    public static volatile long[] lastLoadPhaseNanos = new long[5];

    private FastSnapshot() {
    }

    /** Metadata stored in the snapshot header and validated by the host before installing it. */
    public static final class Meta {
        public String world = "?";
        public int originX;
        public int originY;
        public int originZ;
        public int sizeX;
        public int sizeY;
        public int sizeZ;
        public long revision;
        public long epoch;
        public String policy = "-";
        public String island = "-";
        public int groupCount;
        public int blockCount;
        public long aCount;

        public Meta copy() {
            Meta m = new Meta();
            m.world = world;
            m.originX = originX;
            m.originY = originY;
            m.originZ = originZ;
            m.sizeX = sizeX;
            m.sizeY = sizeY;
            m.sizeZ = sizeZ;
            m.revision = revision;
            m.epoch = epoch;
            m.policy = policy;
            m.island = island;
            m.groupCount = groupCount;
            m.blockCount = blockCount;
            m.aCount = aCount;
            return m;
        }

        @Override
        public String toString() {
            return "FastSnapshot.Meta[world=" + world + ", origin=" + originX + "," + originY + "," + originZ
                    + ", size=" + sizeX + "x" + sizeY + "x" + sizeZ + ", rev=" + revision + ", epoch=" + epoch
                    + ", policy=" + policy + ", A=" + aCount + ", groups=" + groupCount + ", blocks=" + blockCount + "]";
        }
    }

    public record Loaded(SealEngine engine, Meta meta) {
    }
}
