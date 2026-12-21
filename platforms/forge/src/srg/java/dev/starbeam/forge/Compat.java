package dev.starbeam.forge;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.Locale;

/**
 * SRG-name bridge for Forge production runtimes that use SRG (Searge) vanilla method names:
 * Forge 1.20.1 (47.x) and Forge 1.20.4 (49.x). Selected by the build for those versions; the
 * Mojang-name twin lives in {@code src/official/java}.
 *
 * <p>Mapping table (Mojang name -&gt; SRG name), verified with {@code javap} against the
 * {@code server-1.20.1-...-srg.jar} / {@code server-1.20.4-...-srg.jar} jars:</p>
 * <ul>
 *   <li>{@code MinecraftServer.overworld()} -&gt; {@code m_129783_}; {@code getAllLevels()} -&gt; {@code m_129785_}</li>
 *   <li>{@code BlockGetter.getBlockState(BlockPos)} -&gt; {@code m_8055_}</li>
 *   <li>{@code BlockStateBase.isAir()} -&gt; {@code m_60795_}; {@code getFluidState()} -&gt; {@code m_60819_};
 *       {@code FluidState.isEmpty()} -&gt; {@code m_76178_}; {@code getBlock()} -&gt; {@code m_60734_}</li>
 *   <li>{@code Block.defaultBlockState()} -&gt; {@code m_49966_}; {@code Level.setBlock(pos,state,flags)} -&gt; {@code m_7731_}</li>
 *   <li>{@code Level.dimension()} -&gt; {@code m_46472_}; {@code ResourceKey.location()} -&gt; {@code m_135782_}</li>
 *   <li>{@code Vec3i.getX()/getY()/getZ()} -&gt; {@code m_123341_/m_123342_/m_123343_}; {@code Vec3.x/y/z} -&gt; {@code f_82479_/f_82480_/f_82481_}</li>
 *   <li>{@code Entity.getName()} -&gt; {@code m_7755_}</li>
 *   <li>{@code CommandSourceStack}: {@code getTextName()} -&gt; {@code m_81368_}; {@code hasPermission(int)} -&gt; {@code m_6761_};
 *       {@code getPosition()} -&gt; {@code m_81371_}; {@code isPlayer()} -&gt; {@code m_230897_};
 *       {@code sendSuccess(Supplier,boolean)} -&gt; {@code m_288197_}</li>
 *   <li>{@code Component.literal(String)} -&gt; {@code m_237113_}</li>
 * </ul>
 */
final class Compat {

    private Compat() {
    }

    // ---------------------------------------------------------------- server / world

    static ServerLevel overworld(MinecraftServer server) {
        return server.m_129783_();
    }

    static Iterable<ServerLevel> levels(MinecraftServer server) {
        return server.m_129785_();
    }

    static BlockState getBlockState(ServerLevel level, BlockPos pos) {
        return level.m_8055_(pos);
    }

    static boolean isAir(BlockState state) {
        return state.m_60795_();
    }

    static boolean isFluidEmpty(BlockState state) {
        return state.m_60819_().m_76178_();
    }

    static String dimensionId(ServerLevel level) {
        return level.m_46472_().m_135782_().toString();
    }

    static int x(BlockPos pos) {
        return pos.m_123341_();
    }

    static int y(BlockPos pos) {
        return pos.m_123342_();
    }

    static int z(BlockPos pos) {
        return pos.m_123343_();
    }

    static String playerName(Entity entity) {
        if (entity == null) {
            return "?";
        }
        try {
            Component name = entity.m_7755_();
            return name == null ? "?" : name.getString();
        } catch (Throwable t) {
            return "?";
        }
    }

    // ---------------------------------------------------------------- block types / edits

    static String blockType(BlockState state) {
        if (state.m_60795_()) {
            return "AIR";
        }
        try {
            Block block = state.m_60734_();
            ResourceLocation key = ForgeRegistries.BLOCKS.getKey(block);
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
        return level.m_7731_(pos, state, 3);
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
        int colon = id.indexOf(':');
        String ns = colon >= 0 ? id.substring(0, colon) : "minecraft";
        String path = colon >= 0 ? id.substring(colon + 1) : id;
        try {
            ResourceLocation rl = new ResourceLocation(ns, path);
            Block block = ForgeRegistries.BLOCKS.getValue(rl);
            if (block == null) {
                return null;
            }
            return block.m_49966_();
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- commands

    static String sourceName(CommandSourceStack source) {
        return source.m_81368_();
    }

    static boolean hasPermission(CommandSourceStack source, int level) {
        return source.m_6761_(level);
    }

    static void sendMessage(CommandSourceStack source, String text) {
        source.m_288197_(() -> Component.m_237113_(text), false);
    }

    static boolean sourceIsPlayer(CommandSourceStack source) {
        return source.m_230897_();
    }

    static ServerLevel sourceLevel(CommandSourceStack source) {
        return source.m_81372_();
    }

    static int sourceX(CommandSourceStack source) {
        return (int) Math.floor(source.m_81371_().f_82479_);
    }

    static int sourceY(CommandSourceStack source) {
        return (int) Math.floor(source.m_81371_().f_82480_);
    }

    static int sourceZ(CommandSourceStack source) {
        return (int) Math.floor(source.m_81371_().f_82481_);
    }
}
