package dev.starbeam.engine.archive;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.security.MessageDigest;
import java.util.Objects;

/** Bounded random-access byte abstraction shared by file and byte[] readers. */
interface ByteSource {
    long size();

    void readFully(long position, byte[] dst, int dstOffset, int length) throws IOException;

    void updateDigest(long position, long length, MessageDigest digest) throws IOException;
}

final class ArrayByteSource implements ByteSource {
    private final byte[] data;

    ArrayByteSource(byte[] data) {
        this.data = Objects.requireNonNull(data, "data");
    }

    @Override
    public long size() {
        return data.length;
    }

    @Override
    public void readFully(long position, byte[] dst, int dstOffset, int length) throws IOException {
        Objects.requireNonNull(dst, "dst");
        if (position < 0 || length < 0 || dstOffset < 0 || dstOffset > dst.length - length
                || position > data.length - (long) length) {
            throw new ArchiveCorruptedException("archive truncated: need " + length
                    + " bytes at offset " + position + ", archive size " + data.length);
        }
        System.arraycopy(data, (int) position, dst, dstOffset, length);
    }

    @Override
    public void updateDigest(long position, long length, MessageDigest digest) throws IOException {
        Objects.requireNonNull(digest, "digest");
        if (position < 0 || length < 0 || position > data.length - length) {
            throw new ArchiveCorruptedException("archive truncated while hashing: need " + length
                    + " bytes at offset " + position + ", archive size " + data.length);
        }
        digest.update(data, (int) position, (int) length);
    }
}

final class ChannelByteSource implements ByteSource {
    private static final int DIGEST_CHUNK = 64 * 1024;

    private final FileChannel channel;
    private final long size;

    ChannelByteSource(FileChannel channel, long size) {
        this.channel = Objects.requireNonNull(channel, "channel");
        this.size = size;
    }

    @Override
    public long size() {
        return size;
    }

    @Override
    public void readFully(long position, byte[] dst, int dstOffset, int length) throws IOException {
        Objects.requireNonNull(dst, "dst");
        if (position < 0 || length < 0 || dstOffset < 0 || dstOffset > dst.length - length
                || position > size - (long) length) {
            throw new ArchiveCorruptedException("archive truncated: need " + length
                    + " bytes at offset " + position + ", file size " + size);
        }
        ByteBuffer buffer = ByteBuffer.wrap(dst, dstOffset, length);
        long at = position;
        int idle = 0;
        while (buffer.hasRemaining()) {
            int n = channel.read(buffer, at);
            if (n < 0) {
                throw new ArchiveCorruptedException("unexpected end of file while reading "
                        + length + " bytes at offset " + position + " (file size " + size + ")");
            }
            if (n == 0) {
                if (++idle > 1000) {
                    throw new IOException("file channel made no progress at offset " + at);
                }
                continue;
            }
            idle = 0;
            at += n;
        }
    }

    @Override
    public void updateDigest(long position, long length, MessageDigest digest) throws IOException {
        Objects.requireNonNull(digest, "digest");
        if (position < 0 || length < 0 || position > size - length) {
            throw new ArchiveCorruptedException("archive truncated while hashing: need " + length
                    + " bytes at offset " + position + ", file size " + size);
        }
        ByteBuffer buffer = ByteBuffer.allocate(DIGEST_CHUNK);
        long at = position;
        long remaining = length;
        while (remaining > 0) {
            int chunk = (int) Math.min(DIGEST_CHUNK, remaining);
            buffer.clear();
            buffer.limit(chunk);
            int n = channel.read(buffer, at);
            if (n <= 0) {
                throw new ArchiveCorruptedException("unexpected end of file while hashing "
                        + length + " bytes at offset " + position);
            }
            buffer.flip();
            digest.update(buffer);
            at += n;
            remaining -= n;
        }
    }
}
