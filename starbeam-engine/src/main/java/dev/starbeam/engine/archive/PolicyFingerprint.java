package dev.starbeam.engine.archive;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Expected policy/mapping binding for a load. Both hashes are 32-byte SHA-256 values computed
 * by core/integration; the archive layer only compares bytes.
 */
public record PolicyFingerprint(byte[] policyHash, byte[] blockStateMappingHash) {
    public PolicyFingerprint {
        Objects.requireNonNull(policyHash, "policyHash");
        Objects.requireNonNull(blockStateMappingHash, "blockStateMappingHash");
        if (policyHash.length != SbmV2Format.POLICY_HASH_BYTES) {
            throw new IllegalArgumentException("policyHash must be "
                    + SbmV2Format.POLICY_HASH_BYTES + " bytes, got " + policyHash.length);
        }
        if (blockStateMappingHash.length != SbmV2Format.BLOCK_STATE_MAPPING_HASH_BYTES) {
            throw new IllegalArgumentException("blockStateMappingHash must be "
                    + SbmV2Format.BLOCK_STATE_MAPPING_HASH_BYTES + " bytes, got "
                    + blockStateMappingHash.length);
        }
        policyHash = policyHash.clone();
        blockStateMappingHash = blockStateMappingHash.clone();
    }

    @Override
    public byte[] policyHash() {
        return policyHash.clone();
    }

    @Override
    public byte[] blockStateMappingHash() {
        return blockStateMappingHash.clone();
    }

    /** Parses a pair of lowercase/uppercase hexadecimal strings (64 hex chars each). */
    public static PolicyFingerprint fromHex(String policyHashHex, String blockStateMappingHashHex) {
        Objects.requireNonNull(policyHashHex, "policyHashHex");
        Objects.requireNonNull(blockStateMappingHashHex, "blockStateMappingHashHex");
        HexFormat hex = HexFormat.of();
        return new PolicyFingerprint(hex.parseHex(policyHashHex), hex.parseHex(blockStateMappingHashHex));
    }

    public static PolicyFingerprint of(byte[] policyHash, byte[] blockStateMappingHash) {
        return new PolicyFingerprint(policyHash, blockStateMappingHash);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof PolicyFingerprint that)) {
            return false;
        }
        return Arrays.equals(policyHash, that.policyHash)
                && Arrays.equals(blockStateMappingHash, that.blockStateMappingHash);
    }

    @Override
    public int hashCode() {
        return 31 * Arrays.hashCode(policyHash) + Arrays.hashCode(blockStateMappingHash);
    }

    @Override
    public String toString() {
        HexFormat hex = HexFormat.of();
        return "PolicyFingerprint[policyHash=" + hex.formatHex(policyHash)
                + ", blockStateMappingHash=" + hex.formatHex(blockStateMappingHash) + "]";
    }
}
