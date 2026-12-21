package dev.starbeam.forge;

import dev.starbeam.platform.api.PlatformWorld;
import dev.starbeam.platform.api.PlatformWorldEditor;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

/**
 * {@link PlatformWorld} + {@link PlatformWorldEditor} backed by a live Forge world
 * ({@link ServerLevel}, normally the overworld).
 *
 * <p>Local coordinates {@code (x,y,z)} in {@code [0,size)} map to host-world
 * {@code origin + (x,y,z)}. Every read goes to the live block state — no snapshot is cached.
 * All calls happen on the server thread: the shared {@code PlatformService} drives the host from
 * server events, and commands/edits execute on the Brigadier command thread.</p>
 *
 * <p>Classification (pure default rule): a cell is <b>passable</b> iff the block state
 * {@code isAir()}, or, when {@code fluidsPassable} is enabled, its {@code FluidState} is non-empty —
 * water/lava/flowing fluid count as open space like air. Everything else (solid blocks, plants,
 * torches, signs, fences, glass, ...) is a BARRIER. The shared layer's takeover oracles can
 * override this per cell.</p>
 *
 * <p>{@code blockType} returns {@code "AIR"} for air, otherwise the block registry id
 * (e.g. {@code "minecraft:stone"}). {@code setBlock} accepts the shared {@code BlockKinds}
 * constants ({@code AIR}, {@code STONE}, {@code GLASS}) as well as bare/namespaced block ids and
 * writes through {@code Level#setBlock(pos, state, 3)}, which fires the normal Forge block/neighbour
 * events so the host sees its own edit through the ordinary event path.</p>
 *
 * <p>Vanilla calls go through {@link Compat}: Forge 1.20.1/1.20.4 production runtimes are SRG-named
 * while 1.20.6/26.x use Mojang names; the build selects the matching {@code Compat} source set.</p>
 */
public final class ForgePlatformWorld implements PlatformWorld, PlatformWorldEditor {

    private final ServerLevel level;
    private final String worldName;
    private final int originX;
    private final int originY;
    private final int originZ;
    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final boolean fluidsPassable;

    public ForgePlatformWorld(ServerLevel level, String worldName, int originX, int originY, int originZ,
                              int sizeX, int sizeY, int sizeZ, boolean fluidsPassable) {
        this.level = level;
        this.worldName = worldName;
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.fluidsPassable = fluidsPassable;
    }

    @Override
    public String name() {
        return worldName;
    }

    @Override
    public int sizeX() {
        return sizeX;
    }

    @Override
    public int sizeY() {
        return sizeY;
    }

    @Override
    public int sizeZ() {
        return sizeZ;
    }

    @Override
    public boolean isPassable(int x, int y, int z) {
        BlockState state = Compat.getBlockState(level, worldPos(x, y, z));
        return isPassableState(state, fluidsPassable);
    }

    @Override
    public String blockType(int x, int y, int z) {
        return Compat.blockType(Compat.getBlockState(level, worldPos(x, y, z)));
    }

    @Override
    public boolean isGlass(int x, int y, int z) {
        return Compat.isGlass(Compat.getBlockState(level, worldPos(x, y, z)));
    }

    @Override
    public boolean isWritable() {
        return true;
    }

    @Override
    public boolean setBlock(int x, int y, int z, String blockType) {
        return Compat.setBlock(level, worldPos(x, y, z), blockType);
    }

    /** Pure classification of a live block state; exposed for events/perf/poll fallback. */
    public static boolean isPassableState(BlockState state, boolean fluidsPassable) {
        if (Compat.isAir(state)) {
            return true;
        }
        return fluidsPassable && !Compat.isFluidEmpty(state);
    }

    /** Host-world position for a region-local position. */
    public BlockPos worldPos(int x, int y, int z) {
        return new BlockPos(originX + x, originY + y, originZ + z);
    }

    /** Host-world block state at a region-local position. */
    public BlockState stateAt(int x, int y, int z) {
        return Compat.getBlockState(level, worldPos(x, y, z));
    }

    public ServerLevel level() {
        return level;
    }

    public int originX() {
        return originX;
    }

    public int originY() {
        return originY;
    }

    public int originZ() {
        return originZ;
    }

    public boolean fluidsPassable() {
        return fluidsPassable;
    }
}
