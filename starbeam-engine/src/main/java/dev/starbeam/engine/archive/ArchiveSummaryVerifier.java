package dev.starbeam.engine.archive;

import dev.starbeam.engine.BinaryStarMap;

/**
 * Defense-in-depth checks for the derived data of a loaded map. Summaries are never read from the
 * archive; {@link BinaryStarMap#installPages(byte[], long[][])} rebuilds them from validated pages.
 * This verifier re-derives counts and probes the claimed min/max endpoints of every axis line so a
 * broken summary cannot silently escape the archive layer.
 */
final class ArchiveSummaryVerifier {
    private ArchiveSummaryVerifier() {
    }

    static void verify(BinaryStarMap map) throws ArchiveCorruptedException {
        long passable = 0;
        long barrier = 0;
        for (int page = 0; page < map.pagesTotal(); page++) {
            byte state = map.pageStateAt(page);
            if (state == BinaryStarMap.ALL_BARRIER) {
                barrier += 4096;
            } else if (state == BinaryStarMap.ALL_PASSABLE) {
                passable += 4096;
            } else if (state == BinaryStarMap.MIXED) {
                long[] words = map.mixedWordsReadOnly(page);
                if (words == null || words.length != 64) {
                    throw new ArchiveCorruptedException("summary check: MIXED page " + page
                            + " has no 64-word bitmap");
                }
                int pagePassable = 0;
                for (long word : words) {
                    pagePassable += Long.bitCount(word);
                }
                if (pagePassable == 0 || pagePassable == 4096) {
                    throw new ArchiveCorruptedException("summary check: page " + page
                            + " is non-canonical MIXED (passableCount=" + pagePassable + ")");
                }
                passable += pagePassable;
                barrier += 4096 - pagePassable;
            } else {
                throw new ArchiveCorruptedException("summary check: invalid page state " + state
                        + " at page " + page);
            }
        }
        if (passable != map.passableCount() || barrier != map.barrierCount()) {
            throw new ArchiveCorruptedException("summary check: page counts (" + passable + "/"
                    + barrier + ") disagree with map counts (" + map.passableCount() + "/"
                    + map.barrierCount() + ")");
        }

        for (int axis = 0; axis < 3; axis++) {
            int uMax = axis == 1 || axis == 2 ? map.sizeX() : map.sizeY();
            int vMax = axis == 0 ? map.sizeZ() : (axis == 1 ? map.sizeZ() : map.sizeY());
            int coordMax = axis == 0 ? map.sizeX() : (axis == 1 ? map.sizeY() : map.sizeZ());
            for (int u = 0; u < uMax; u++) {
                for (int v = 0; v < vMax; v++) {
                    int lo = map.lineMin(axis, u, v);
                    int hi = map.lineMax(axis, u, v);
                    if (lo == 1024) {
                        if (hi != -1) {
                            throw new ArchiveCorruptedException("summary check: axis " + axis
                                    + " line (" + u + "," + v + ") has empty min but max " + hi);
                        }
                        continue;
                    }
                    if (lo < 0 || lo >= coordMax || hi < 0 || hi >= coordMax
                            || lo > hi) {
                        throw new ArchiveCorruptedException("summary check: axis " + axis
                                + " line (" + u + "," + v + ") has invalid extrema " + lo + ".."
                                + hi);
                    }
                    if (!isBarrierOnLine(map, axis, u, v, lo)
                            || !isBarrierOnLine(map, axis, u, v, hi)) {
                        throw new ArchiveCorruptedException("summary check: axis " + axis
                                + " line (" + u + "," + v + ") extrema " + lo + ".." + hi
                                + " do not point at BARRIER cells");
                    }
                }
            }
        }
    }

    private static boolean isBarrierOnLine(BinaryStarMap map, int axis, int u, int v, int coord) {
        return switch (axis) {
            case 0 -> map.isBarrier(coord, u, v);
            case 1 -> map.isBarrier(u, coord, v);
            case 2 -> map.isBarrier(u, v, coord);
            default -> throw new IllegalArgumentException("bad axis " + axis);
        };
    }
}
