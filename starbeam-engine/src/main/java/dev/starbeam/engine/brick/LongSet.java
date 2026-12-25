package dev.starbeam.engine.brick;

import java.util.Arrays;

/**
 * A small primitive open-addressing hash set with linear probing and tombstones.
 * It is used for edge identity and for deduplicating component pairs on a brick face.
 */
final class LongSet {
    private static final long EMPTY = -1L;
    private static final long TOMBSTONE = -2L;
    private static final double MAX_LOAD = 0.65;

    private long[] keys;
    private int size;
    private int usedSlots;

    LongSet(int expected) {
        int cap = 8;
        while (cap * MAX_LOAD < expected) {
            cap <<= 1;
        }
        keys = new long[cap];
        Arrays.fill(keys, EMPTY);
    }

    int size() {
        return size;
    }

    boolean contains(long key) {
        if (key < 0) {
            throw new IllegalArgumentException("Negative keys are not supported");
        }
        int mask = keys.length - 1;
        int slot = mix(key) & mask;
        while (true) {
            long cur = keys[slot];
            if (cur == EMPTY) {
                return false;
            }
            if (cur == key) {
                return true;
            }
            slot = (slot + 1) & mask;
        }
    }

    boolean add(long key) {
        if (key < 0) {
            throw new IllegalArgumentException("Negative keys are not supported");
        }
        if (usedSlots + 1 > keys.length * MAX_LOAD) {
            rehash(usedSlots * 2 + 1);
        }
        int mask = keys.length - 1;
        int slot = mix(key) & mask;
        int firstTombstone = -1;
        while (true) {
            long cur = keys[slot];
            if (cur == EMPTY) {
                int target = firstTombstone >= 0 ? firstTombstone : slot;
                if (firstTombstone < 0) {
                    usedSlots++;
                }
                keys[target] = key;
                size++;
                return true;
            }
            if (cur == TOMBSTONE) {
                if (firstTombstone < 0) {
                    firstTombstone = slot;
                }
            } else if (cur == key) {
                return false;
            }
            slot = (slot + 1) & mask;
        }
    }

    boolean remove(long key) {
        if (key < 0) {
            throw new IllegalArgumentException("Negative keys are not supported");
        }
        int mask = keys.length - 1;
        int slot = mix(key) & mask;
        while (true) {
            long cur = keys[slot];
            if (cur == EMPTY) {
                return false;
            }
            if (cur == key) {
                keys[slot] = TOMBSTONE;
                size--;
                return true;
            }
            slot = (slot + 1) & mask;
        }
    }

    void clear() {
        Arrays.fill(keys, EMPTY);
        size = 0;
        usedSlots = 0;
    }

    /** Iterates occupied slots without allocating. */
    void forEach(LongConsumer consumer) {
        for (long key : keys) {
            if (key >= 0) {
                consumer.accept(key);
            }
        }
    }

    interface LongConsumer {
        void accept(long value);
    }

    private void rehash(int expected) {
        long[] old = keys;
        int cap = 8;
        while (cap * MAX_LOAD < expected) {
            cap <<= 1;
        }
        keys = new long[cap];
        Arrays.fill(keys, EMPTY);
        size = 0;
        usedSlots = 0;
        for (long key : old) {
            if (key >= 0) {
                add(key);
            }
        }
    }

    static int mix(long key) {
        long z = key + 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        z = z ^ (z >>> 31);
        return (int) z;
    }
}
