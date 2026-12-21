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
 * 26.x variant: {@code LevelChunk.setBlockState(BlockPos, BlockState, int flags)} (the third
 * parameter changed from {@code boolean moved} to {@code int flags} in 26.x).
 *
 * <p>26.x Minecraft ships unobfuscated with Mojang names and the jar is not remapped; the target
 * descriptor below is the official name.
 */
@Mixin(LevelChunk.class)
abstract class LevelChunkMixin {
    @Shadow
    public abstract Level getLevel();

    @Inject(
            method = "setBlockState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Lnet/minecraft/world/level/block/state/BlockState;",
            at = @At("RETURN"))
    private void starbeam$afterSetBlockState(BlockPos pos, BlockState state, int flags,
                                             CallbackInfoReturnable<BlockState> cir) {
        FabricBlockHook.onBlockStateChanged(getLevel(), pos);
    }
}
