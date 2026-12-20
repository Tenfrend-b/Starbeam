package dev.starbeam.engine.archive;

import java.util.Arrays;
import java.util.HexFormat;

/**
 * The archive's policyHash / blockStateMappingHash do not match the expected
 * {@link PolicyFingerprint}. The archive is rejected before any map is built; the caller must
 * rebuild/reclassify from the authoritative world.
 */
public class PolicyMismatchException extends ArchiveFormatException {
    private static final long serialVersionUID = 1L;

    private final byte[] expectedPolicyHash;
    private final byte[] expectedBlockStateMappingHash;
    private final byte[] actualPolicyHash;
    private final byte[] actualBlockStateMappingHash;

    public PolicyMismatchException(byte[] expectedPolicyHash,
                                   byte[] expectedBlockStateMappingHash,
                                   byte[] actualPolicyHash,
                                   byte[] actualBlockStateMappingHash) {
        super(message(expectedPolicyHash, expectedBlockStateMappingHash, actualPolicyHash,
                actualBlockStateMappingHash));
        this.expectedPolicyHash = expectedPolicyHash == null ? null : expectedPolicyHash.clone();
        this.expectedBlockStateMappingHash =
                expectedBlockStateMappingHash == null ? null : expectedBlockStateMappingHash.clone();
        this.actualPolicyHash = actualPolicyHash == null ? null : actualPolicyHash.clone();
        this.actualBlockStateMappingHash =
                actualBlockStateMappingHash == null ? null : actualBlockStateMappingHash.clone();
    }

    private static String message(byte[] expectedPolicy, byte[] expectedMapping,
                                  byte[] actualPolicy, byte[] actualMapping) {
        boolean policyDiffers = !Arrays.equals(expectedPolicy, actualPolicy);
        boolean mappingDiffers = !Arrays.equals(expectedMapping, actualMapping);
        String what;
        if (policyDiffers && mappingDiffers) {
            what = "policyHash and blockStateMappingHash differ";
        } else if (policyDiffers) {
            what = "policyHash differs";
        } else {
            what = "blockStateMappingHash differs";
        }
        return "archive policy/mapping binding mismatch: " + what
                + " (expected policyHash=" + hex(expectedPolicy)
                + ", blockStateMappingHash=" + hex(expectedMapping)
                + "; archive policyHash=" + hex(actualPolicy)
                + ", blockStateMappingHash=" + hex(actualMapping) + ")";
    }

    private static String hex(byte[] value) {
        return value == null ? "<null>" : HexFormat.of().formatHex(value);
    }

    public byte[] expectedPolicyHash() {
        return expectedPolicyHash == null ? null : expectedPolicyHash.clone();
    }

    public byte[] expectedBlockStateMappingHash() {
        return expectedBlockStateMappingHash == null ? null : expectedBlockStateMappingHash.clone();
    }

    public byte[] actualPolicyHash() {
        return actualPolicyHash == null ? null : actualPolicyHash.clone();
    }

    public byte[] actualBlockStateMappingHash() {
        return actualBlockStateMappingHash == null ? null : actualBlockStateMappingHash.clone();
    }

    public boolean policyHashDiffers() {
        return !Arrays.equals(expectedPolicyHash, actualPolicyHash);
    }

    public boolean blockStateMappingHashDiffers() {
        return !Arrays.equals(expectedBlockStateMappingHash, actualBlockStateMappingHash);
    }
}
