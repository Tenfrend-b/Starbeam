package dev.starbeam.fabric;

import dev.starbeam.platform.api.BlockKinds;
import dev.starbeam.platform.api.PlatformWorld;
import dev.starbeam.platform.api.PlatformWorldEditor;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Locale;

/**
 * {@link PlatformWorld} over a fixed box of one server dimension. Region-local {@code (x,y,z)}
 * maps to host-world {@code (originX+x, originY+y, originZ+z)}.
 *
 * <p>Passability policy: a configurable {@link FabricBlockPolicy}. The default
 * {@code passable-list} treats air as passable and every non-air block (fluids, torches, flowers,
 * slabs, stone, glass, ...) as a barrier. {@code barrier-list} makes only the listed blocks
 * barriers, so e.g. {@code barrier-list=GLASS} is airtight only where glass is present. The
 * adapter-wide policy is shared by every region; takeover oracles override it.
 *
 * <p>Chunks that are not loaded read as barriers (fail-closed) rather than force-loading the world
 * from inside a scan. The periodic dirty-chunk watcher (and the block-write Mixin, once a chunk
 * loads) picks up cells after the region is loaded.
 *
 * <p>Implements {@link PlatformWorldEditor}: the shared {@code set}/{@code break}/{@code build}
 * commands write through {@link #setBlock(int, int, int, String)}. {@code blockType} returns the
 * registry id ({@code minecraft:stone}) or {@link BlockKinds#AIR} for air; {@code isGlass} is
 * delegated to the shared default (glass / *_glass names).
 *
 * <p>All reads happen on the server thread (the thread calling {@code PlatformService.init/tick}
 * or executing commands). The Mixin notifies after every server-side chunk block write.
 */
final class FabricPlatformWorld implements PlatformWorld, PlatformWorldEditor {
    private final ServerLevel level;
    private final String name;
    private final String regionId;
    private final int originX;
    private final int originY;
    private final int originZ;
    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final FabricBlockPolicy policy;

    /**
     * Optional shadow snapshot of raw block states, indexed by {@link #index(int,int,int)}. When
     * non-null, every {@link #isPassable} read records the raw state of the cell, so the periodic
     * watcher can diff one chunk per tick against it without a second full scan. Null value means
     * "chunk was not loaded".
     */
    private volatile BlockState[] shadow;

    FabricPlatformWorld(ServerLevel level, String dimensionId, String regionId,
                        int originX, int originY, int originZ, int sizeX, int sizeY, int sizeZ,
                        FabricBlockPolicy policy) {
        if (level == null) {
            throw new IllegalArgumentException("level");
        }
        if (policy == null) {
            throw new IllegalArgumentException("policy");
        }
        if (sizeX < 1 || sizeX > FabridLimits.MAX || sizeY < 1 || sizeY > FabridLimits.MAX
                || sizeZ < 1 || sizeZ > FabridLimits.MAX) {
            throw new IllegalArgumentException("extents must be in 1.." + FabridLimits.MAX);
        }
        this.level = level;
        this.name = dimensionId;
        this.regionId = regionId;
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.policy = policy;
    }

    /** Small holder so the constructor check and config share the same bound. */
    private static final class FabridLimits {
        static final int MAX = FabricAdapterConfig.MAX_EXTENT;
    }

    ServerLevel level() {
        return level;
    }

    String regionId() {
        return regionId;
    }

    @Override
    public String name() {
        return name;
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

    int originX() {
        return originX;
    }

    int originY() {
        return originY;
    }

    int originZ() {
        return originZ;
    }

    /** Linear index for a local position; y-major so the x-z slice of one chunk is contiguous. */
    int index(int x, int y, int z) {
        return (y * sizeZ + z) * sizeX + x;
    }

    /** Attach the shadow snapshot used by the periodic chunk watcher (server thread). */
    void attachShadow(BlockState[] shadow) {
        this.shadow = shadow;
    }

    BlockState[] shadow() {
        return shadow;
    }

    /** Force-load (generate if needed) every chunk intersecting the region. Opt-in, can be slow. */
    int loadRegionChunks() {
        int cx0 = Math.floorDiv(originX, 16);
        int cz0 = Math.floorDiv(originZ, 16);
        int cx1 = Math.floorDiv(originX + sizeX - 1, 16);
        int cz1 = Math.floorDiv(originZ + sizeZ - 1, 16);
        int count = 0;
        for (int cx = cx0; cx <= cx1; cx++) {
            for (int cz = cz0; cz <= cz1; cz++) {
                level.getChunk(cx, cz);
                count++;
            }
        }
        return count;
    }

    boolean isChunkLoaded(int chunkX, int chunkZ) {
        return level.hasChunk(chunkX, chunkZ);
    }

    /**
     * Raw block state at a region-local position, or {@code null} when the containing chunk is not
     * loaded. Never force-loads a chunk.
     */
    BlockState rawState(int x, int y, int z) {
        int wx = originX + x;
        int wz = originZ + z;
        if (!level.hasChunk(wx >> 4, wz >> 4)) {
            return null;
        }
        return level.getBlockState(new BlockPos(wx, originY + y, wz));
    }

    /**
     * Raw block state for a local position whose chunk the caller has already verified as loaded.
     * Used by the chunk watcher's tight loop to avoid a chunk-map lookup per block.
     */
    BlockState rawStateInLoadedChunk(int x, int y, int z) {
        return level.getBlockState(new BlockPos(originX + x, originY + y, originZ + z));
    }

    @Override
    public boolean isPassable(int x, int y, int z) {
        BlockState state = rawState(x, y, z);
        BlockState[] sh = shadow;
        if (sh != null) {
            sh[index(x, y, z)] = state;
        }
        if (state == null) {
            return false;
        }
        boolean air = state.isAir();
        String id = policy.needsBlockId(air) ? FabricCompat.blockId(state) : null;
        return policy.isPassable(air, id);
    }

    @Override
    public String blockType(int x, int y, int z) {
        BlockState state = rawState(x, y, z);
        if (state == null) {
            return "?";
        }
        if (state.isAir()) {
            return BlockKinds.AIR;
        }
        return FabricCompat.blockId(state);
    }

    @Override
    public boolean isGlass(int x, int y, int z) {
        BlockState state = rawState(x, y, z);
        if (state == null) {
            return false;
        }
        if (state.getBlock() == Blocks.GLASS || state.getBlock() == Blocks.GLASS_PANE || state.getBlock() == Blocks.TINTED_GLASS) {
            return true;
        }
        String id = FabricCompat.blockId(state);
        int colon = id.indexOf(':');
        String path = colon >= 0 ? id.substring(colon + 1) : id;
        return path.endsWith("_glass") || path.endsWith("_glass_pane") || path.endsWith("tinted_glass") || path.equals("glass");
    }

    // ------------------------------------------------------------------ PlatformWorldEditor

    @Override
    public boolean isWritable() {
        return level != null;
    }

    /**
     * Sets a block at a region-local position. Accepts the shared {@link BlockKinds} names
     * ({@code AIR}, {@code STONE}, {@code GLASS}) and, for ad-hoc {@code /starbeam set}, a
     * registry id / path such as {@code minecraft:stone}, {@code stone}, {@code glass}. Runs on the
     * server thread; the block write goes through the normal world path (neighbours + clients are
     * updated) and the Mixin / watcher notify the region as usual.
     */
    @Override
    public boolean setBlock(int x, int y, int z, String blockType) {
        if (blockType == null || blockType.isBlank()) {
            return false;
        }
        String raw = blockType.trim();
        String key = raw.toUpperCase(Locale.ROOT);
        BlockState state;
        if (key.equals(BlockKinds.AIR)) {
            state = Blocks.AIR.defaultBlockState();
        } else if (key.equals(BlockKinds.STONE)) {
            state = Blocks.STONE.defaultBlockState();
        } else if (key.equals(BlockKinds.GLASS)) {
            state = Blocks.GLASS.defaultBlockState();
        } else {
            String id = raw.toLowerCase(Locale.ROOT);
            if (id.indexOf(':') < 0) {
                id = "minecraft:" + id;
            }
            state = FabricCompat.resolveBlock(id);
            if (state == null) {
                return false;
            }
        }
        try {
            boolean ok = FabricCompat.placeBlock(level, new BlockPos(originX + x, originY + y, originZ + z), state);
            return ok;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
