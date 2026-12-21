package dev.starbeam.neoforge;

import dev.starbeam.platform.RegionSpec;
import dev.starbeam.platform.api.PlatformWorld;
import dev.starbeam.platform.api.PlatformWorldEditor;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

import java.util.Locale;

/**
 * Live overworld view for one {@link RegionSpec} on NeoForge 1.20.1 (legacy Forge-47 fork; SRG
 * member names at runtime). SRG references are confined to this class:
 * <ul>
 *   <li>{@code BlockGetter.m_8055_(BlockPos)} = getBlockState;
 *       {@code BlockStateBase.m_60795_()} = isAir; {@code m_60819_()} = getFluidState;
 *       {@code m_60734_()} = getBlock; {@code m_60808_(BlockGetter,BlockPos)} = getCollisionShape;
 *       {@code FluidState.m_76170_()} = isEmpty; {@code VoxelShape.m_83281_()} = isEmpty;</li>
 *   <li>{@code Block.m_49966_()} = defaultBlockState; {@code Level.m_7731_(BlockPos,BlockState,int)} = setBlock;</li>
 *   <li>{@code Blocks.f_50016_}=AIR, {@code f_50069_}=STONE, {@code f_50013_}=GLASS (SRG ids resolved
 *       from the 1.20.1 TSRG2/Mojmap mappings).</li>
 * </ul>
 * Default rule is identical to the modern view: air or fluid-with-empty-collision is passable,
 * everything else is a barrier (fail-closed). Also implements the shared {@link PlatformWorldEditor}
 * for commands; particle rendering is not implemented on 1.20.1 (text visualization data only).
 */
public final class NeoForgePlatformWorld implements PlatformWorld, PlatformWorldEditor {
    private static final net.minecraft.world.level.block.Block AIR = Blocks.f_50016_;
    private static final net.minecraft.world.level.block.Block STONE = Blocks.f_50069_;
    private static final net.minecraft.world.level.block.Block GLASS = Blocks.f_50013_;

    private final Level level;
    private final RegionSpec spec;

    public NeoForgePlatformWorld(Level level, RegionSpec spec) {
        this.level = level;
        this.spec = spec;
    }

    public RegionSpec spec() {
        return spec;
    }

    @Override
    public String name() {
        return spec.world();
    }

    @Override
    public int sizeX() {
        return spec.sizeX();
    }

    @Override
    public int sizeY() {
        return spec.sizeY();
    }

    @Override
    public int sizeZ() {
        return spec.sizeZ();
    }

    private BlockPos worldPos(int lx, int ly, int lz) {
        return new BlockPos(spec.originX() + lx, spec.originY() + ly, spec.originZ() + lz);
    }

    @Override
    public boolean isPassable(int x, int y, int z) {
        BlockPos pos = worldPos(x, y, z);
        BlockState state = level.m_8055_(pos); // getBlockState
        if (state.m_60795_()) { // isAir
            return true;
        }
        FluidState fluid = state.m_60819_(); // getFluidState
        // !fluid.isEmpty() && state.getCollisionShape(level, pos).isEmpty()
        return !fluid.m_76170_() && state.m_60808_(level, pos).m_83281_();
    }

    @Override
    public String blockType(int x, int y, int z) {
        BlockState state = level.m_8055_(worldPos(x, y, z));
        if (state.m_60795_()) {
            return "AIR";
        }
        net.minecraft.world.level.block.Block b = state.m_60734_(); // getBlock
        if (b == GLASS) {
            return "GLASS";
        }
        if (b == STONE) {
            return "STONE";
        }
        return "BLOCK";
    }

    @Override
    public boolean isGlass(int x, int y, int z) {
        return level.m_8055_(worldPos(x, y, z)).m_60734_() == GLASS;
    }

    @Override
    public boolean isWritable() {
        return true;
    }

    @Override
    public boolean setBlock(int x, int y, int z, String blockType) {
        BlockState state = stateFor(blockType);
        if (state == null) {
            return false;
        }
        return level.m_7731_(worldPos(x, y, z), state, 3); // setBlock
    }

    private static BlockState stateFor(String blockType) {
        if (blockType == null) {
            return null;
        }
        String u = blockType.trim().toUpperCase(Locale.ROOT);
        if (u.startsWith("MINECRAFT:")) {
            u = u.substring("MINECRAFT:".length());
        }
        switch (u) {
            case "AIR":
            case "CAVE_AIR":
            case "VOID_AIR":
            case "CLEAR":
            case "PASSABLE":
                return AIR.m_49966_();
            case "STONE":
            case "BARRIER":
            case "SOLID":
                return STONE.m_49966_();
            case "GLASS":
                return GLASS.m_49966_();
            default:
                return null;
        }
    }
}
