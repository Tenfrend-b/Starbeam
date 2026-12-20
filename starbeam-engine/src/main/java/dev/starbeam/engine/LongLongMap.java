package dev.starbeam.engine;

/**
 * Open-addressed long -> long map with tombstones, used for the A index
 * (packed position -> group/dir/member-index). Keys are non-negative.
 */
public final class LongLongMap {
    private static final long EMPTY = -1L;
    private static final long TOMBSTONE = -2L;
    private long[] keys;
    private long[] values;
    private int size;
    private int used;

    public LongLongMap() {
        this(16);
    }

    public LongLongMap(int expected) {
        int cap = 16;
        while (cap < expected * 2) {
            cap <<= 1;
        }
        keys = new long[cap];
        values = new long[cap];
        java.util.Arrays.fill(keys, EMPTY);
    }

    public int size() {
        return size;
    }

    public boolean containsKey(long key) {
        if (key < 0) {
            return false;
        }
        int mask = keys.length - 1;
        int i = mix(key) & mask;
        while (true) {
            long k = keys[i];
            if (k == EMPTY) {
                return false;
            }
            if (k == key) {
                return true;
            }
            i = (i + 1) & mask;
        }
    }

    public long get(long key, long missing) {
        if (key < 0) {
            return missing;
        }
        int mask = keys.length - 1;
        int i = mix(key) & mask;
        while (true) {
            long k = keys[i];
            if (k == EMPTY) {
                return missing;
            }
            if (k == key) {
                return values[i];
            }
            i = (i + 1) & mask;
        }
    }

    public void put(long key, long value) {
        if (key < 0) {
            throw new IllegalArgumentException("negative key");
        }
        if ((used + 1) * 10 >= keys.length * 7) {
            rehash(keys.length * 2);
        }
        int mask = keys.length - 1;
        int i = mix(key) & mask;
        int firstTomb = -1;
        while (true) {
            long k = keys[i];
            if (k == EMPTY) {
                int at = firstTomb >= 0 ? firstTomb : i;
                if (firstTomb < 0) {
                    used++;
                }
                keys[at] = key;
                values[at] = value;
                size++;
                return;
            }
            if (k == key) {
                values[i] = value;
                return;
            }
            if (k == TOMBSTONE && firstTomb < 0) {
                firstTomb = i;
            }
            i = (i + 1) & mask;
        }
    }

    public long remove(long key) {
        if (key < 0) {
            return Long.MIN_VALUE;
        }
        int mask = keys.length - 1;
        int i = mix(key) & mask;
        while (true) {
            long k = keys[i];
            if (k == EMPTY) {
                return Long.MIN_VALUE;
            }
            if (k == key) {
                long old = values[i];
                keys[i] = TOMBSTONE;
                size--;
                return old;
            }
            i = (i + 1) & mask;
        }
    }

    public void clear() {
        java.util.Arrays.fill(keys, EMPTY);
        size = 0;
        used = 0;
    }

    /**
     * Visits entries. The visitor returns true to continue.
     * The visitor must not structurally modify this map.
     */
    public boolean forEach(EntryVisitor visitor) {
        for (int i = 0; i < keys.length; i++) {
            long k = keys[i];
            if (k >= 0 && !visitor.visit(k, values[i])) {
                return false;
            }
        }
        return true;
    }

    @FunctionalInterface
    public interface EntryVisitor {
        boolean visit(long key, long value);
    }

    private void rehash(int newCap) {
        long[] oldK = keys;
        long[] oldV = values;
        keys = new long[newCap];
        values = new long[newCap];
        java.util.Arrays.fill(keys, EMPTY);
        size = 0;
        used = 0;
        for (int i = 0; i < oldK.length; i++) {
            if (oldK[i] >= 0) {
                put(oldK[i], oldV[i]);
            }
        }
    }

    private static int mix(long x) {
        x ^= (x >>> 33);
        x *= 0xff51afd7ed558ccdL;
        x ^= (x >>> 33);
        x *= 0xc4ceb9fe1a85ec53L;
        x ^= (x >>> 33);
        return (int) x;
    }
}
