package dev.starbeam.engine.brick;

/**
 * Entry point for the Starbeam brick-HDT airtightness backend benchmarks and self-tests.
 *
 * <pre>
 *   java -cp ... dev.starbeam.engine.brick.BrickMain selftest
 *   java -cp ... dev.starbeam.engine.brick.BrickMain benchmark --quick
 *   java -cp ... dev.starbeam.engine.brick.BrickMain batchbench --quick
 * </pre>
 */
public final class BrickMain {
    private BrickMain() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.err.println("usage: BrickMain selftest|benchmark|batchbench [options]");
            return;
        }
        String[] rest = new String[args.length - 1];
        System.arraycopy(args, 1, rest, 0, rest.length);
        switch (args[0]) {
            case "selftest" -> BrickSelfTest.main(rest);
            case "benchmark" -> BrickBenchmarkRunner.run(rest);
            case "batchbench" -> BrickBatchBenchmarkRunner.run(rest);
            default -> throw new IllegalArgumentException("Unknown brick command: " + args[0]);
        }
    }
}
