package dev.starbeam.engine.archive;

import java.util.HexFormat;
import java.util.Objects;
import java.util.zip.CRC32C;

/**
 * CRC-32C (Castagnoli) helpers using the JDK {@link CRC32C} implementation.
 */
public final class SbmCrc32c {
    private SbmCrc32c() {
    }

    /** CRC-32C of a whole byte array. */
    public static int of(byte[] data) {
        return of(data, 0, data.length);
    }

    /** CRC-32C of {@code data[offset, offset + length)}. */
    public static int of(byte[] data, int offset, int length) {
        Objects.requireNonNull(data, "data");
        if (offset < 0 || length < 0 || offset > data.length - length) {
            throw new IndexOutOfBoundsException("offset=" + offset + ", length=" + length
                    + ", arrayLength=" + data.length);
        }
        CRC32C crc = new CRC32C();
        crc.update(data, offset, length);
        return (int) crc.getValue();
    }

    /**
     * CRC-32C of a 320-byte .sbm v2 header, computed with the headerCrc32c field (bytes 16..19)
     * treated as zero. The passed array is not modified.
     */
    public static int headerCrc(byte[] header) {
        Objects.requireNonNull(header, "header");
        if (header.length < SbmV2Format.HEADER_BYTES) {
            throw new IllegalArgumentException("header buffer must be at least "
                    + SbmV2Format.HEADER_BYTES + " bytes");
        }
        CRC32C crc = new CRC32C();
        crc.update(header, 0, SbmV2Format.H_HEADER_CRC32C);
        crc.update(header, SbmV2Format.H_HEADER_CRC32C + 4,
                SbmV2Format.HEADER_BYTES - SbmV2Format.H_HEADER_CRC32C - 4);
        return (int) crc.getValue();
    }

    /** Converts a CRC int to its unsigned 32-bit value. */
    public static long unsigned(int crc) {
        return Integer.toUnsignedLong(crc);
    }

    /** Lowercase 8-digit hexadecimal form, e.g. {@code 0x1a2b3c4d}. */
    public static String toHex(int crc) {
        return "0x" + HexFormat.of().toHexDigits(crc);
    }
}
