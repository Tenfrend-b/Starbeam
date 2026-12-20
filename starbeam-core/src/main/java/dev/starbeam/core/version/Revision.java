package dev.starbeam.core.version;

/**
 * Logical snapshot revision: one increment per committed change batch, not a Minecraft tick.
 */
public record Revision(long value) implements Comparable<Revision> {

    public static final Revision ZERO = new Revision(0);

    public Revision {
        if (value < 0) {
            throw new IllegalArgumentException("revision must be non-negative: " + value);
        }
    }

    public static Revision of(long value) {
        return new Revision(value);
    }

    public Revision next() {
        if (value == Long.MAX_VALUE) {
            throw new ArithmeticException("revision overflow");
        }
        return new Revision(value + 1);
    }

    public boolean isOlderThan(Revision other) {
        return value < other.value;
    }

    @Override
    public int compareTo(Revision other) {
        return Long.compare(value, other.value);
    }

    @Override
    public String toString() {
        return "r" + value;
    }
}
