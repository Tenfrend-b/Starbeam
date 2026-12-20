package dev.starbeam.engine;

/**
 * Open-addressed long hash set with tombstones. Keys are expected to be non-negative
 * packed positions; -1 is EMPTY and -2 is TOMBSTONE.
 */
public final class LongSet {
    private static final long EMPTY = -1L;
    private static final long TOMBSTONE = -2L;
    private long[] keys;
    private int size;
    private int used; // live + tombstones

    public LongSet() {
        this(16);
    }

    public LongSet(int expected) {
        int cap = 16;
        while (cap < expected * 2) {
            cap <<= 1;
        }
        keys = new long[cap];
        java.util.Arrays.fill(keys, EMPTY);
    }

    public int size() {
        return size;
    }

    public boolean isEmpty() {
        return size == 0;
    }

    public boolean contains(long key) {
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

    public boolean add(long key) {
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
                size++;
                return true;
            }
            if (k == key) {
                return false;
            }
            if (k == TOMBSTONE && firstTomb < 0) {
                firstTomb = i;
            }
            i = (i + 1) & mask;
        }
    }

    public boolean remove(long key) {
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
                keys[i] = TOMBSTONE;
                size--;
                return true;
            }
            i = (i + 1) & mask;
        }
    }

    public void clear() {
        java.util.Arrays.fill(keys, EMPTY);
        size = 0;
        used = 0;
    }

    public long[] toArray() {
        long[] out = new long[size];
        int n = 0;
        for (long k : keys) {
            if (k >= 0) {
                out[n++] = k;
            }
        }
        return out;
    }

    /**
     * Visits every key. The visitor returns true to continue, false to stop early.
     */
    public boolean forEach(java.util.function.LongPredicate visitor) {
        for (long k : keys) {
            if (k >= 0 && !visitor.test(k)) {
                return false;
            }
        }
        return true;
    }

    private void rehash(int newCap) {
        long[] old = keys;
        keys = new long[newCap];
        java.util.Arrays.fill(keys, EMPTY);
        size = 0;
        used = 0;
        for (long k : old) {
            if (k >= 0) {
                add(k);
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
