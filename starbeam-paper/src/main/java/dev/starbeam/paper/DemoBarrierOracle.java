package dev.starbeam.paper;

import dev.starbeam.paper.api.BlockClassification;
import dev.starbeam.paper.api.BlockStateOracle;
import org.bukkit.Material;
import org.bukkit.World;

/**
 * Built-in acceptance/demo oracle: only STONE is dense (BARRIER); every other material (including
 * air and decorative solids) is PASSABLE. Exposed through /starbeam oracle demo on|off so the
 * takeover path and same-class decoration replacement can be exercised without an external plugin.
 * Production deployments register their own oracle through StarbeamAPI.registerBlockStateOracle.
 */
final class DemoBarrierOracle implements BlockStateOracle {
    @Override
    public BlockClassification classify(World world, int x, int y, int z, Material material) {
        return material == Material.STONE ? BlockClassification.BARRIER : BlockClassification.PASSABLE;
    }

    @Override
    public int priority() {
        return 0;
    }
}
