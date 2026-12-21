package dev.starbeam.fabric;

import dev.starbeam.platform.PlatformService;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Tick-based fallback that does not depend on any Minecraft event or Mixin: every tick it re-reads
 * a small number of chunks (round-robin over the whole region) and compares raw block states with
 * the shadow snapshot captured by the baseline scan. Any differing cell is reported to the shared
 * {@link PlatformService} with world coordinates — the same notification path the Mixin uses.
 *
 * <p>The primary, complete block-change source is the {@code LevelChunk.setBlockState} Mixin (every
 * server-side block write). This watcher is a belt-and-braces fallback for anything that might
 * otherwise escape a notification (e.g. a future MC version changing the block-write funnel, a
 * chunk that unloaded and reloaded with different contents, or a mixin-disabled emergency run). It
 * is eventual: a full sweep of a 128x128x128 region is 64 chunks, i.e. 64 ticks (~3.2 s) at the
 * default one chunk per tick. Set {@code starbeam.fabric.chunkScanPerTick=0} to disable it.
 *
 * <p>Runs on the server thread only.
 */
final class FabricChunkWatcher {
    private final FabricPlatformWorld world;
    private final String worldName;
    private final int chunksPerTick;
    private final int[] chunkXs;
    private final int[] chunkZs;
    private int cursor;
    private long chunksScanned;
    private long sweeps;
    private long changedCells;

    FabricChunkWatcher(FabricPlatformWorld world, String worldName, int chunksPerTick) {
        this.world = world;
        this.worldName = worldName;
        this.chunksPerTick = Math.max(0, chunksPerTick);
        int cx0 = Math.floorDiv(world.originX(), 16);
        int cz0 = Math.floorDiv(world.originZ(), 16);
        int cx1 = Math.floorDiv(world.originX() + world.sizeX() - 1, 16);
        int cz1 = Math.floorDiv(world.originZ() + world.sizeZ() - 1, 16);
        int n = Math.max(0, (cx1 - cx0 + 1) * (cz1 - cz0 + 1));
        this.chunkXs = new int[n];
        this.chunkZs = new int[n];
        int i = 0;
        for (int cx = cx0; cx <= cx1; cx++) {
            for (int cz = cz0; cz <= cz1; cz++) {
                chunkXs[i] = cx;
                chunkZs[i] = cz;
                i++;
            }
        }
    }

    int chunkCount() {
        return chunkXs.length;
    }

    long sweeps() {
        return sweeps;
    }

    long changedCells() {
        return changedCells;
    }

    long chunksScanned() {
        return chunksScanned;
    }

    /**
     * Scan up to {@code chunksPerTick} chunks and notify the service of every differing cell.
     * Positions are converted from region-local to host-world coordinates before notifying.
     */
    void scan(PlatformService service) {
        if (chunksPerTick <= 0 || chunkXs.length == 0) {
            return;
        }
        BlockState[] shadow = world.shadow();
        if (shadow == null) {
            return;
        }
        int n = Math.min(chunksPerTick, chunkXs.length);
        for (int k = 0; k < n; k++) {
            int idx = cursor;
            cursor++;
            if (cursor >= chunkXs.length) {
                cursor = 0;
                sweeps++;
            }
            int cx = chunkXs[idx];
            int cz = chunkZs[idx];
            if (!world.isChunkLoaded(cx, cz)) {
                continue;
            }
            int lx0 = Math.max(0, (cx << 4) - world.originX());
            int lx1 = Math.min(world.sizeX() - 1, (cx << 4) + 15 - world.originX());
            int lz0 = Math.max(0, (cz << 4) - world.originZ());
            int lz1 = Math.min(world.sizeZ() - 1, (cz << 4) + 15 - world.originZ());
            if (lx0 > lx1 || lz0 > lz1) {
                continue;
            }
            chunksScanned++;
            for (int y = 0; y < world.sizeY(); y++) {
                for (int z = lz0; z <= lz1; z++) {
                    for (int x = lx0; x <= lx1; x++) {
                        int i = world.index(x, y, z);
                        BlockState now = world.rawStateInLoadedChunk(x, y, z);
                        BlockState old = shadow[i];
                        if (now != old) {
                            shadow[i] = now;
                            changedCells++;
                            service.notifyBlockChanged(worldName,
                                    world.originX() + x, world.originY() + y, world.originZ() + z);
                        }
                    }
                }
            }
        }
    }
}
