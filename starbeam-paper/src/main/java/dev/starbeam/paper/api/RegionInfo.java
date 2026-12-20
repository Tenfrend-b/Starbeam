package dev.starbeam.paper.api;

import java.util.UUID;

/**
 * Public immutable view of one world-coordinate region bound to an independent star map.
 * A region can be loaded (map/engine/runtime resident) or unloaded (only binding metadata).
 */
public record RegionInfo(
        String id,
        String world,
        int originX, int originY, int originZ,
        int sizeX, int sizeY, int sizeZ,
        UUID owner,
        String islandId,
        boolean loaded,
        String status,
        long revision,
        long epoch,
        int groupCount,
        int airCount
) {
    public boolean contains(int x, int y, int z) {
        return x >= originX && x < originX + sizeX
                && y >= originY && y < originY + sizeY
                && z >= originZ && z < originZ + sizeZ;
    }
}
