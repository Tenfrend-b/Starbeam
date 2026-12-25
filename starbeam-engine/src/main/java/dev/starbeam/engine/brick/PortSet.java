package dev.starbeam.engine.brick;

import java.util.Arrays;

/**
 * The set of brick-face ports belonging to one local air component.
 * Sparse sets are stored as int lists; dense sets (common in open space) are stored as bitsets.
 */
final class PortSet {
    private static final int DENSE_THRESHOLD = 192;

    private final int[] list;
    private final long[] bits;
    private final int size;

    private PortSet(int[] list, long[] bits, int size) {
        this.list = list;
        this.bits = bits;
        this.size = size;
    }

    static PortSet empty() {
        return new PortSet(new int[0], null, 0);
    }

    static PortSet full(int totalPorts) {
        long[] bits = new long[(totalPorts + 63) >>> 6];
        Arrays.fill(bits, -1L);
        int spare = bits.length * 64 - totalPorts;
        if (spare != 0) {
            bits[bits.length - 1] >>>= spare;
        }
        return new PortSet(null, bits, totalPorts);
    }

    static PortSet fromRange(int[] flat, int from, int length, int totalPorts) {
        if (length == 0) {
            return empty();
        }
        if (length < DENSE_THRESHOLD) {
            return new PortSet(Arrays.copyOfRange(flat, from, from + length), null, length);
        }
        long[] bits = new long[(totalPorts + 63) >>> 6];
        for (int i = from; i < from + length; i++) {
            int port = flat[i];
            bits[port >>> 6] |= 1L << (port & 63);
        }
        return new PortSet(null, bits, length);
    }

    int size() {
        return size;
    }

    boolean contains(int port) {
        if (bits != null) {
            return port >= 0 && (port >>> 6) < bits.length
                    && ((bits[port >>> 6] >>> (port & 63)) & 1L) != 0L;
        }
        for (int value : list) {
            if (value == port) {
                return true;
            }
        }
        return false;
    }

    /** Writes owner[port] = component for every port in this set. */
    void fillOwner(int[] owner, int component) {
        if (bits != null) {
            for (int w = 0; w < bits.length; w++) {
                long word = bits[w];
                while (word != 0L) {
                    int bit = Long.numberOfTrailingZeros(word);
                    owner[(w << 6) + bit] = component;
                    word &= word - 1;
                }
            }
        } else {
            for (int port : list) {
                owner[port] = component;
            }
        }
    }

    boolean equalsSet(PortSet other) {
        if (this == other) {
            return true;
        }
        if (size != other.size) {
            return false;
        }
        if (bits != null) {
            if (other.bits != null) {
                return Arrays.equals(bits, other.bits);
            }
            for (int port : other.list) {
                if (!contains(port)) {
                    return false;
                }
            }
            return true;
        }
        if (other.bits == null) {
            return Arrays.equals(list, other.list);
        }
        for (int port : list) {
            if (!other.contains(port)) {
                return false;
            }
        }
        return true;
    }

    int hash() {
        int h = size;
        if (bits != null) {
            for (long word : bits) {
                h = 31 * h + (int) (word ^ (word >>> 32));
            }
        } else {
            for (int port : list) {
                h = 31 * h + port;
            }
        }
        return h;
    }
}
