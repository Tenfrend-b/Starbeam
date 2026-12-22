import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.SealEngine;
import java.util.Locale;

/** Analysis-only probe: time full B_G = boundaryOf(g) from the A index. */
public final class BoundaryProbe {
    static BinaryStarMap makeShell(int side) {
        int origin = (1024 - side) / 2;
        BinaryStarMap map = new BinaryStarMap();
        map.resetAllPassable();
        for (int x = origin; x < origin + side; x++)
            for (int y = origin; y < origin + side; y++)
                for (int z = origin; z < origin + side; z++)
                    if (x == origin || x == origin + side - 1 || y == origin || y == origin + side - 1
                            || z == origin || z == origin + side - 1)
                        map.setBarrier(x, y, z, true);
        return map;
    }

    static void run(String name, int interiorSide) {
        BinaryStarMap map = makeShell(interiorSide + 2);
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        for (int i = 0; i < 2; i++) {
            long t = System.nanoTime();
            SealEngine.Boundary b = e.boundaryOf(0);
            double ms = (System.nanoTime() - t) / 1e6;
            System.out.printf(Locale.ROOT, "%s A=%d boundary=%d barrier=%d passable=%d boundaryOf=%.3f ms (%.1f ns/A, %.3f ms per B)%n",
                    name, e.aCount(), b.size, b.barrier, b.passable, ms,
                    ms * 1e6 / Math.max(1, e.aCount()), ms / Math.max(1, b.size));
        }
        long t = System.nanoTime();
        boolean open = e.isOpen(0);
        System.out.printf(Locale.ROOT, "  isOpen(cached after baseline)=%.4f ms open=%b%n", (System.nanoTime() - t) / 1e6, open);
    }

    public static void main(String[] args) {
        run("box10", 10);
        run("box16", 16);
        run("box18", 18);
        run("box32", 32);
        run("shell64", 62);
        run("shell128", 126);
        run("shell200", 198);
    }
}
