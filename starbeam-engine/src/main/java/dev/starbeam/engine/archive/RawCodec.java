package dev.starbeam.engine.archive;

import java.util.Objects;

/** Built-in codec id 0: stored bytes are the raw frame payload. */
final class RawCodec implements CompressionCodec {
    static final RawCodec INSTANCE = new RawCodec();

    private RawCodec() {
    }

    @Override
    public int id() {
        return SbmV2Format.CODEC_RAW;
    }

    @Override
    public byte[] encode(byte[] raw, int level) {
        Objects.requireNonNull(raw, "raw");
        return raw.clone();
    }

    @Override
    public byte[] decode(byte[] stored, int rawLength) {
        Objects.requireNonNull(stored, "stored");
        if (rawLength < 0 || stored.length != rawLength) {
            throw new IllegalArgumentException("RAW frame must store exactly rawLen bytes: expected "
                    + rawLength + ", got " + stored.length);
        }
        return stored.clone();
    }
}
