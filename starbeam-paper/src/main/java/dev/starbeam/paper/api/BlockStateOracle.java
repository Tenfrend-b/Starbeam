package dev.starbeam.paper.api;

import org.bukkit.Material;
import org.bukkit.World;

/**
 * Takeover-mode block classifier. While at least one oracle is registered, Starbeam stops deciding
 * passable/barrier from its own material policy and asks the registered oracle for every coordinate
 * it classifies (baseline/resync scan and every block-change event batch). The oracle must answer
 * quickly (it runs on the server main thread in the normal event path) with the state the
 * coordinate should now have; the plugin compares that answer with its current map and only
 * submits actual barrier&lt;-&gt;passable transitions to the region's engine.
 *
 * <p>This lets an external gameplay plugin distinguish an airtight shell from interior decoration
 * that uses ordinary solid materials: return PASSABLE for decoration even if the block is not air.
 * Return null (or throw) to defer to the next lower-priority oracle / local policy; exceptions are
 * logged and never crash the event bridge.</p>
 *
 * <p>Register with {@link StarbeamAPI#registerBlockStateOracle(BlockStateOracle)}. Clean up with
 * {@link StarbeamAPI#unregisterBlockStateOracle(BlockStateOracle)} when your plugin disables.</p>
 */
@FunctionalInterface
public interface BlockStateOracle {
    /**
     * @param world   world of the coordinate
     * @param x       world block X
     * @param y       world block Y
     * @param z       world block Z
     * @param material current material at the coordinate (read by Starbeam just before this call)
     * @return classification, or null to defer/degrade
     */
    BlockClassification classify(World world, int x, int y, int z, Material material);

    /** Higher priority is consulted first; equal priorities keep registration order. */
    default int priority() {
        return 0;
    }
}
