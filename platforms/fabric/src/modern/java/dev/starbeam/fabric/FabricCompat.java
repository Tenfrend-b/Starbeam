package dev.starbeam.fabric;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.Permission;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * 26.x compatibility shim. Minecraft 26.x ships unobfuscated with Mojang names: ResourceLocation
 * became {@link Identifier}, {@code ResourceKey.location()} became {@code identifier()}, the
 * 3-argument {@code Level.setBlock} is gone (only the 4-argument form remains) and command
 * permissions are {@link Permission}/{@link Permissions} instead of {@code hasPermission(int)}.
 */
final class FabricCompat {
    private FabricCompat() {
    }

    /** Dimension id, e.g. {@code minecraft:overworld}. */
    static String dimensionId(Level level) {
        return level.dimension().identifier().toString();
    }

    /** Writes a block with client + neighbour updates (flags 3, recursion limit 512 as vanilla does). */
    static boolean placeBlock(ServerLevel level, BlockPos pos, BlockState state) {
        return level.setBlock(pos, state, 3, 512);
    }

    /** Command permission check mapped onto 26.x {@link Permission}s (2 = gamemasters/op). */
    static boolean hasCommandPermission(CommandSourceStack source, int level) {
        Permission p;
        if (level >= 4) {
            p = Permissions.COMMANDS_OWNER;
        } else if (level >= 3) {
            p = Permissions.COMMANDS_ADMIN;
        } else if (level >= 2) {
            p = Permissions.COMMANDS_GAMEMASTER;
        } else {
            p = Permissions.COMMANDS_MODERATOR;
        }
        return source.permissions().hasPermission(p);
    }

    /** Resolves a block id ({@code minecraft:stone}, {@code stone}) to its default state, or null. */
    static BlockState resolveBlock(String id) {
        Identifier rl = Identifier.tryParse(id);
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
