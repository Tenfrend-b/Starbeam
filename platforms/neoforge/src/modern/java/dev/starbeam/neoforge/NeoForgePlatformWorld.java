package dev.starbeam.neoforge;

import dev.starbeam.platform.RegionSpec;
import dev.starbeam.platform.api.PlatformWorld;
import dev.starbeam.platform.api.PlatformWorldEditor;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

import java.util.Locale;

/**
 * Live overworld view for one {@link RegionSpec} on NeoForge 20.2+ (Mojang-named runtime,
 * 20.4 / 20.6 / 26.x). Implements the shared {@link PlatformWorld} reader plus the optional
 * {@link PlatformWorldEditor} (used by {@code /starbeam set|break|build|selftest|archiveload} via
 * the shared command service) and {@link NeoForgeParticles} (for {@code /starbeam viz} particles).
 *
 * <p>Default passability rule: air passable; a fluid block with an empty collision shape (water,
 * lava, kelp, seagrass, ...) passable; everything else is a barrier (fail-closed; torches, signs,
 * grass etc. are barriers unless a takeover oracle says otherwise). Reads always see the current
 * world; called on the server thread (service tick / commands).</p>
 *
 * <p>{@code blockType} returns the coarse kind used by the shared layer (archive B entries, glass
 * audit, poll snapshot): {@code "AIR"}, {@code "GLASS"} (glass block), {@code "STONE"} or
 * {@code "BLOCK"}. {@code setBlock} accepts the {@code BlockKinds} constants {@code "AIR"},
 * {@code "STONE"}, {@code "GLASS"} (optionally {@code minecraft:}-prefixed).</p>
 */
public final class NeoForgePlatformWorld implements PlatformWorld, PlatformWorldEditor, NeoForgeParticles {
    private final ServerLevel level;
    private final RegionSpec spec;

    public NeoForgePlatformWorld(ServerLevel level, RegionSpec spec) {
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
        return isPassableState(level, worldPos(x, y, z));
    }

    /** Default passability rule for one world position (server thread only). */
    public static boolean isPassableState(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            return true;
        }
        FluidState fluid = state.getFluidState();
        return !fluid.isEmpty() && state.getCollisionShape(level, pos).isEmpty();
    }

    @Override
    public String blockType(int x, int y, int z) {
        BlockState state = level.getBlockState(worldPos(x, y, z));
        if (state.isAir()) {
            return "AIR";
        }
        if (state.getBlock() == Blocks.GLASS) {
            return "GLASS";
        }
        if (state.getBlock() == Blocks.STONE) {
            return "STONE";
        }
        return "BLOCK";
    }

    @Override
    public boolean isGlass(int x, int y, int z) {
        return level.getBlockState(worldPos(x, y, z)).getBlock() == Blocks.GLASS;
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
        return level.setBlock(worldPos(x, y, z), state, 3);
    }

    /** Maps shared block-kind names to real block states; returns null for unsupported names. */
    public static BlockState stateFor(String blockType) {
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
                return Blocks.AIR.defaultBlockState();
            case "STONE":
            case "BARRIER":
            case "SOLID":
                return Blocks.STONE.defaultBlockState();
            case "GLASS":
                return Blocks.GLASS.defaultBlockState();
            default:
                return null;
        }
    }

    @Override
    public void particleWorld(int wx, int wy, int wz, boolean ghost) {
        level.sendParticles(ghost ? ParticleTypes.FLAME : ParticleTypes.END_ROD,
                wx + 0.5, wy + 0.5, wz + 0.5, 1, 0.0, 0.0, 0.0, 0.0);
    }
}
