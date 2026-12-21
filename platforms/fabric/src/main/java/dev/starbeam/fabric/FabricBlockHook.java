package dev.starbeam.fabric;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

/**
 * Entry point called from the {@code LevelChunk#setBlockState} Mixin (the single funnel through
 * which every server-side block-state write passes: player placement/breaking, pistons,
 * explosions, fluid flow, dispensers, commands, worldgen edits, other mods' direct
 * {@code setBlock} calls, ...).
 *
 * <p>The Mixin injects at {@code RETURN} of {@code LevelChunk.setBlockState} so the world already
 * holds the new state. Only writes in a {@link ServerLevel} are forwarded; the Fabric session
 * routes the world position to every configured region that contains it and records the cell as
 * pending in that region's host. The host then diffs it against its applied map on the next server
 * tick (the normal notification path — identical to an event-driven notification).
 *
 * <p>This class lives in the common source set; the Mixin itself has a legacy (1.20.x,
 * {@code boolean} flag) and a modern (26.x, {@code int} flags) variant under {@code src/legacy} and
 * {@code src/modern}.
 */
public final class FabricBlockHook {
    private FabricBlockHook() {
    }

    /** Called by the Mixin after a block state was written. Must be cheap and never throw. */
    public static void onBlockStateChanged(Level level, BlockPos pos) {
        if (level == null || pos == null) {
            return;
        }
        try {
            StarbeamFabric.onWorldBlockChanged(level, pos.getX(), pos.getY(), pos.getZ());
        } catch (Throwable ignored) {
            // A notification must never break the world write. The host's tick retries the diff.
        }
    }
}
