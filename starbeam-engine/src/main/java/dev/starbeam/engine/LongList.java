package dev.starbeam.engine;

import java.util.Arrays;

/** Minimal growable primitive long list used on hot paths. */
public final class LongList {
    private long[] data;
    private int size;

    public LongList() {
        this(16);
    }

    public LongList(int capacity) {
        this.data = new long[Math.max(4, capacity)];
    }

    public LongList(long[] initial, int size) {
        this.data = initial;
        this.size = size;
    }

    public int size() {
        return size;
    }

    public boolean isEmpty() {
        return size == 0;
    }

    public long get(int index) {
        if (index < 0 || index >= size) {
            throw new IndexOutOfBoundsException(index);
        }
        return data[index];
    }

    public void set(int index, long value) {
        data[index] = value;
    }

    public void add(long value) {
        ensure(size + 1);
        data[size++] = value;
    }

    public void addAll(LongList other) {
        ensure(size + other.size);
        System.arraycopy(other.data, 0, data, size, other.size);
        size += other.size;
    }

    public long removeLast() {
        if (size == 0) {
            throw new IllegalStateException("empty");
        }
        return data[--size];
    }

    /** O(1) swap-remove, order is not preserved. */
    public long removeSwap(int index) {
        if (index < 0 || index >= size) {
            throw new IndexOutOfBoundsException(index);
        }
        long old = data[index];
        int last = --size;
        if (index != last) {
            data[index] = data[last];
        }
        return old;
    }

    public int indexOf(long value) {
        for (int i = 0; i < size; i++) {
            if (data[i] == value) {
                return i;
            }
        }
        return -1;
    }

    public void clear() {
        size = 0;
    }

    /** Sets the logical size after in-place compaction (caller must have filled [0, newSize)). */
    public void setSize(int newSize) {
        if (newSize < 0 || newSize > data.length) {
            throw new IllegalArgumentException("size " + newSize + " > capacity " + data.length);
        }
        this.size = newSize;
    }

    public long[] raw() {
        return data;
    }

    public long[] toArray() {
        return Arrays.copyOf(data, size);
    }

    private void ensure(int needed) {
        if (needed > data.length) {
            data = Arrays.copyOf(data, Math.max(needed, data.length + (data.length >> 1) + 8));
        }
    }
}
