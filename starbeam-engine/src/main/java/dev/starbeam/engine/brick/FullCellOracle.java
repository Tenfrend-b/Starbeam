package dev.starbeam.engine.brick;

import java.util.Arrays;

/**
 * Independent quadratic-space, cell-by-cell flood fill used only for correctness checks.
 * It does not share any code or data structure with the brick/HDT engine.
 */
public final class FullCellOracle {
    private final int side;
    private final boolean[] solid;

    public FullCellOracle(int side) {
        if (side <= 0) {
            throw new IllegalArgumentException("side must be positive");
        }
        this.side = side;
        this.solid = new boolean[side * side * side];
    }

    public void setBlock(int x, int y, int z, boolean value) {
        solid[index(x, y, z)] = value;
    }

    public boolean getBlock(int x, int y, int z) {
        return solid[index(x, y, z)];
    }

    public Snapshot analyze() {
        int n = solid.length;
        int[] labels = new int[n];
        Arrays.fill(labels, -1);
        boolean[] exterior = new boolean[side * side * side];
        int[] queue = new int[n];
        int sealed = 0;
        long sealedVolume = 0;
        long solidCells = 0;
        for (boolean cell : solid) {
            if (cell) {
                solidCells++;
            }
        }
        int nextLabel = 0;
        for (int start = 0; start < n; start++) {
            if (solid[start] || labels[start] >= 0) {
                continue;
            }
            int c = nextLabel++;
            int head = 0;
            int tail = 0;
            labels[start] = c;
            queue[tail++] = start;
            boolean touches = false;
            while (head < tail) {
                int cur = queue[head++];
                int x = cur % side;
                int y = (cur / side) % side;
                int z = cur / (side * side);
                if (x == 0 || y == 0 || z == 0 || x == side - 1 || y == side - 1 || z == side - 1) {
                    touches = true;
                }
                tail = bump(tail, x > 0, cur - 1, c, labels, queue);
                tail = bump(tail, x + 1 < side, cur + 1, c, labels, queue);
                tail = bump(tail, y > 0, cur - side, c, labels, queue);
                tail = bump(tail, y + 1 < side, cur + side, c, labels, queue);
                tail = bump(tail, z > 0, cur - side * side, c, labels, queue);
                tail = bump(tail, z + 1 < side, cur + side * side, c, labels, queue);
            }
            exterior[c] = touches;
            if (!touches) {
                sealed++;
                sealedVolume += tail;
            }
        }
        return new Snapshot(side, labels, exterior, nextLabel, sealed, sealedVolume,
                solidCells, n - solidCells);
    }

    private int bump(int tail, boolean inBounds, int next, int label, int[] labels, int[] queue) {
        if (inBounds && !solid[next] && labels[next] == -1) {
            labels[next] = label;
            queue[tail++] = next;
        }
        return tail;
    }

    private int index(int x, int y, int z) {
        if (x < 0 || y < 0 || z < 0 || x >= side || y >= side || z >= side) {
            throw new IndexOutOfBoundsException("Coordinates outside oracle world");
        }
        return x + side * (y + side * z);
    }

    public static final class Snapshot {
        public final int side;
        public final int[] labels;
        public final boolean[] exterior;
        public final int componentCount;
        public final int sealedComponents;
        public final long sealedVolume;
        public final long solidCells;
        public final long airCells;

        Snapshot(int side, int[] labels, boolean[] exterior, int componentCount,
                 int sealedComponents, long sealedVolume, long solidCells, long airCells) {
            this.side = side;
            this.labels = labels;
            this.exterior = exterior;
            this.componentCount = componentCount;
            this.sealedComponents = sealedComponents;
            this.sealedVolume = sealedVolume;
            this.solidCells = solidCells;
            this.airCells = airCells;
        }

        public boolean isSolid(int x, int y, int z) {
            return labels[x + side * (y + side * z)] < 0;
        }

        public boolean isAirtightAt(int x, int y, int z) {
            int label = labels[x + side * (y + side * z)];
            return label >= 0 && !exterior[label];
        }
    }
}
