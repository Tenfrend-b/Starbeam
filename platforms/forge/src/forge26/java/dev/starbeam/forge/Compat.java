package dev.starbeam.forge;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.Locale;

/**
 * Mojang-name bridge for Forge production runtimes that use official vanilla method names:
 * Forge 26.1.2 / 26.2 / 26.3 (Forge 64.x / 65.x / 66.x). Forge 1.20.6 uses
 * {@code src/official/java/Compat.java}; Forge 1.20.1/1.20.4 use {@code src/srg/java/Compat.java}.
 *
 * <p>No version-specific class names are referenced directly here: registry ids go through
 * {@link ForgeRegistryLookup} by reflection because Minecraft 26.x renamed {@code ResourceLocation}
 * to {@code Identifier} while Forge 1.20.6 still uses {@code ResourceLocation}. Everything else
 * ({@code getBlockState}, {@code isAir}, {@code getFluidState().isEmpty()}, {@code setBlock},
 * {@code defaultBlockState}, {@code overworld}, {@code getAllLevels}, {@code dimension().location()},
 * {@code CommandSourceStack.getTextName()/hasPermission(int)/getPosition()/isPlayer()/sendSuccess},
 * {@code Component.literal}, {@code Vec3.x/y/z}, {@code Entity.getName()}) is identical across
 * 1.20.6 and 26.x.</p>
 */
final class Compat {

    private Compat() {
    }

    // ---------------------------------------------------------------- server / world

    static ServerLevel overworld(MinecraftServer server) {
        return server.overworld();
    }

    static Iterable<ServerLevel> levels(MinecraftServer server) {
        return server.getAllLevels();
    }

    static BlockState getBlockState(ServerLevel level, BlockPos pos) {
        return level.getBlockState(pos);
    }

    static boolean isAir(BlockState state) {
        return state.isAir();
    }

    static boolean isFluidEmpty(BlockState state) {
        return state.getFluidState().isEmpty();
    }

    static String dimensionId(ServerLevel level) {
        return level.dimension().identifier().toString();
    }

    static int x(BlockPos pos) {
        return pos.getX();
    }

    static int y(BlockPos pos) {
        return pos.getY();
    }

    static int z(BlockPos pos) {
        return pos.getZ();
    }

    static String playerName(Entity entity) {
        if (entity == null) {
            return "?";
        }
        try {
            Component name = entity.getName();
            return name == null ? "?" : name.getString();
        } catch (Throwable t) {
            return "?";
        }
    }

    // ---------------------------------------------------------------- block types / edits

    static String blockType(BlockState state) {
        if (state.isAir()) {
            return "AIR";
        }
        try {
            // Return type is ResourceLocation (1.20.6) or Identifier (26.x): keep it as Object.
            Object key = ForgeRegistries.BLOCKS.getKey(state.getBlock());
            return key == null ? "?" : key.toString();
        } catch (Throwable t) {
            return "?";
        }
    }

    /** True for glass, (stained/tinted) glass and glass panes, by registry id. */
    static boolean isGlass(BlockState state) {
        String t = blockType(state).toLowerCase(Locale.ROOT);
        int colon = t.indexOf(':');
        if (colon >= 0) {
            t = t.substring(colon + 1);
        }
        return t.equals("glass") || t.endsWith("_glass") || t.equals("glass_pane") || t.endsWith("_glass_pane");
    }

    static boolean setBlock(ServerLevel level, BlockPos pos, String blockType) {
        BlockState state = stateFor(blockType);
        if (state == null) {
            return false;
        }
        // flags 3 = notify neighbours + send to clients, same as /setblock; raises NeighborNotifyEvent.
        return level.setBlock(pos, state, 3);
    }

    static BlockState stateFor(String blockType) {
        if (blockType == null || blockType.isBlank()) {
            return null;
        }
        String raw = blockType.trim().toLowerCase(Locale.ROOT);
        String id;
        switch (raw) {
            case "air" -> id = "minecraft:air";
            case "stone" -> id = "minecraft:stone";
            case "glass" -> id = "minecraft:glass";
            default -> id = raw.indexOf(':') >= 0 ? raw : "minecraft:" + raw;
        }
        try {
            Object block = ForgeRegistryLookup.block(id);
            if (block == null) {
                return null;
            }
            return ((Block) block).defaultBlockState();
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------------------------------------------------------------- commands

    static String sourceName(CommandSourceStack source) {
        return source.getTextName();
    }

    static boolean hasPermission(CommandSourceStack source, int level) {
        return source.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER);
    }

    static void sendMessage(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }

    static boolean sourceIsPlayer(CommandSourceStack source) {
        return source.isPlayer();
    }

    static ServerLevel sourceLevel(CommandSourceStack source) {
        return source.getLevel();
    }

    static int sourceX(CommandSourceStack source) {
        return (int) Math.floor(source.getPosition().x);
    }

    static int sourceY(CommandSourceStack source) {
        return (int) Math.floor(source.getPosition().y);
    }

    static int sourceZ(CommandSourceStack source) {
        return (int) Math.floor(source.getPosition().z);
    }
}

