package dev.starbeam.engine.archive;

import java.io.ByteArrayOutputStream;
import java.util.Objects;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Built-in codec id 1: zlib/RFC 1950 stream (JDK {@link Deflater}/{@link Inflater}, zlib wrapper).
 */
final class DeflateCodec implements CompressionCodec {
    static final DeflateCodec INSTANCE = new DeflateCodec();

    private DeflateCodec() {
    }

    @Override
    public int id() {
        return SbmV2Format.CODEC_DEFLATE;
    }

    @Override
    public byte[] encode(byte[] raw, int level) {
        Objects.requireNonNull(raw, "raw");
        if (level < -1 || level > 9) {
            throw new IllegalArgumentException("DEFLATE level must be in [-1, 9], got " + level);
        }
        Deflater deflater = new Deflater(level, false);
        try {
            deflater.setInput(raw);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, raw.length / 2));
            byte[] buffer = new byte[8192];
            int idleRounds = 0;
            while (!deflater.finished()) {
                int n = deflater.deflate(buffer);
                if (n > 0) {
                    out.write(buffer, 0, n);
                    idleRounds = 0;
                } else if (++idleRounds > 1000) {
                    throw new IllegalStateException("DEFLATE encoder made no progress");
                }
            }
            return out.toByteArray();
        } finally {
            deflater.end();
        }
    }

    @Override
    public byte[] decode(byte[] stored, int rawLength) {
        Objects.requireNonNull(stored, "stored");
        if (rawLength < 0) {
            throw new IllegalArgumentException("rawLength must be non-negative, got " + rawLength);
        }
        Inflater inflater = new Inflater(false);
        try {
            inflater.setInput(stored);
            byte[] out = new byte[rawLength];
            int total = 0;
            while (total < rawLength) {
                int n;
                try {
                    n = inflater.inflate(out, total, rawLength - total);
                } catch (DataFormatException e) {
                    throw new IllegalArgumentException("invalid DEFLATE stream", e);
                }
                if (n > 0) {
                    total += n;
                    continue;
                }
                if (inflater.finished()) {
                    break;
                }
                if (inflater.needsInput()) {
                    throw new IllegalArgumentException("truncated DEFLATE stream");
                }
                if (inflater.needsDictionary()) {
                    throw new IllegalArgumentException("DEFLATE stream requires a preset dictionary");
                }
                throw new IllegalArgumentException("DEFLATE decoder made no progress");
            }
            if (total != rawLength) {
                throw new IllegalArgumentException("DEFLATE output length " + total
                        + " does not match declared rawLen " + rawLength);
            }
            if (!inflater.finished()) {
                // Probe one byte to distinguish "exactly rawLength then end" from "more output".
                byte[] probe = new byte[1];
                int n;
                try {
                    n = inflater.inflate(probe, 0, 1);
                } catch (DataFormatException e) {
                    throw new IllegalArgumentException("invalid DEFLATE stream tail", e);
                }
                if (n > 0) {
                    throw new IllegalArgumentException("DEFLATE output exceeds declared rawLen "
                            + rawLength);
                }
                if (!inflater.finished()) {
                    throw new IllegalArgumentException("truncated or invalid DEFLATE stream tail");
                }
            }
            if (inflater.getRemaining() != 0) {
                throw new IllegalArgumentException("trailing bytes after DEFLATE stream: "
                        + inflater.getRemaining());
            }
            return out;
        } finally {
            inflater.end();
        }
    }
}
