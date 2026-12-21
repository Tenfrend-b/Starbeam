package dev.starbeam.fabric.mixin;

import dev.starbeam.fabric.FabricBlockHook;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 1.20.x variant: {@code LevelChunk.setBlockState(BlockPos, BlockState, boolean moved)}.
 *
 * <p>{@code Level.setBlock(...)} (all flag variants), {@code ServerLevel} writes, piston moves,
 * explosions, fluid spread, command {@code setblock}, worldgen edits and other mods' direct
 * {@code setBlock}/{@code setBlockAndUpdate} calls all end in this method (the chunk is the only
 * place a block state is actually stored). Injecting at RETURN covers every block write without
 * depending on any Fabric event; the Fabric adapter's event callbacks and dirty-chunk watcher stay
 * as extra immediate/fallback paths.
 */
@Mixin(LevelChunk.class)
abstract class LevelChunkMixin {
    @Shadow
    public abstract Level getLevel();

    @Inject(
            method = "setBlockState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Z)Lnet/minecraft/world/level/block/state/BlockState;",
            at = @At("RETURN"))
    private void starbeam$afterSetBlockState(BlockPos pos, BlockState state, boolean moved,
                                             CallbackInfoReturnable<BlockState> cir) {
        FabricBlockHook.onBlockStateChanged(getLevel(), pos);
    }
}
