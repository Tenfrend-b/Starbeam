package dev.starbeam.fabric;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * 1.20.x compatibility shim for the few Minecraft API differences between the remapped 1.20.x
 * targets and the unobfuscated 26.x targets. The modern variant lives in {@code src/modern}.
 */
final class FabricCompat {
    private FabricCompat() {
    }

    /** Dimension id, e.g. {@code minecraft:overworld}. */
    static String dimensionId(Level level) {
        return level.dimension().location().toString();
    }

    /** Writes a block with client + neighbour updates (the same flags as a normal world edit). */
    static boolean placeBlock(ServerLevel level, BlockPos pos, BlockState state) {
        return level.setBlock(pos, state, 3);
    }

    /** Command permission check: {@code level} is the vanilla permission level (2 = gamemasters/op). */
    static boolean hasCommandPermission(CommandSourceStack source, int level) {
        return source.hasPermission(level);
    }

    /** Resolves a block id ({@code minecraft:stone}, {@code stone}) to its default state, or null. */
    static BlockState resolveBlock(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        if (rl == null) {
            return null;
        }
        java.util.Optional<Block> block = BuiltInRegistries.BLOCK.getOptional(rl);
        return block == null || block.isEmpty() ? null : block.get().defaultBlockState();
    }

    /** Registry id of a block state's block, e.g. {@code minecraft:stone}. */
    static String blockId(BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
    }
}
