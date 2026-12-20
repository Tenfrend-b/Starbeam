package dev.starbeam.core.block;

/**
 * Maps an opaque block-state identifier to a {@link SealClass}.
 *
 * <p>The state identifier is assigned by the integration layer (for example a Minecraft block
 * state id plus a policy version). Starbeam itself never interprets its bits. The policy is part
 * of the snapshot's semantic version: changing it invalidates derived seal results and requires a
 * rebuild/reclassification.</p>
 */
@FunctionalInterface
public interface SealPolicy {

    /**
     * @param blockStateId opaque state identifier, non-negative in normal use
     * @return classification; must not be null
     */
    SealClass classify(int blockStateId);
}
