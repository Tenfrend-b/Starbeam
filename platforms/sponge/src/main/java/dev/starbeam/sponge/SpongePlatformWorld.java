package dev.starbeam.sponge;

import dev.starbeam.platform.api.PlatformWorld;
import dev.starbeam.platform.api.PlatformWorldEditor;
import org.spongepowered.api.ResourceKey;
import org.spongepowered.api.block.BlockState;
import org.spongepowered.api.world.BlockChangeFlag;
import org.spongepowered.api.world.BlockChangeFlags;
import org.spongepowered.api.world.server.ServerWorld;

import java.util.Objects;

/**
 * {@link PlatformWorld} (and {@link PlatformWorldEditor}) backed by a Sponge {@link ServerWorld}
 * region. This is the Sponge implementation of platform-core's world SPI.
 *
 * <p>Local coordinates are region-local: {@code local = world - origin}, with
 * {@code 0 <= x < sizeX}, {@code 0 <= y < sizeY}, {@code 0 <= z < sizeZ}. Reads always go through
 * the live world ({@code ServerWorld.block(worldX, worldY, worldZ)}); nothing is cached. Read and
 * write methods must be called on the server thread.</p>
 *
 * <ul>
 *   <li>{@link #isPassable} applies the configured {@link SpongeBlockPolicy} (air/extra passable
 *       list or barrier list), mirroring Paper's policy semantics. Takeover oracles are layered on
 *       top by the shared host, not here.</li>
 *   <li>{@link #blockType} returns the canonical {@code namespace:path} id; {@link #isGlass} is
 *       derived from it.</li>
 *   <li>{@link #setBlock} parses {@code "AIR"}, {@code "STONE"}, {@code "GLASS"}, {@code "minecraft:x"}
 *       or Paper-style names to a Sponge block state and writes it with client updates and no block
 *       physics ({@code BlockChangeFlags.ALL.withPhysics(false)}), like Paper's
 *       {@code setBlockData(data, false)}. Used by {@code set}/{@code break}/{@code build}/{@code
 *       clear} and the selftest.</li>
 * </ul>
 *
 * <p>The package-private sampler constructor is a test seam ({@link SpongeWorldBridgeTest}) that
 * runs the real host without Sponge registries; it is read-only.</p>
 */
public final class SpongePlatformWorld implements PlatformWorld, PlatformWorldEditor {
    /** Test seam: maps a host-world position to the passable flag. */
    @FunctionalInterface
    interface PassableSampler {
        boolean isPassable(int worldX, int worldY, int worldZ);
    }

    private final ServerWorld world;
    private final ResourceKey worldKey;
    private final PassableSampler sampler;
    private final SpongeBlockPolicy policy;
    private final String name;
    private final int originX;
    private final int originY;
    private final int originZ;
    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;

    /** Production constructor: reads/writes live Sponge block states under the configured policy. */
    public SpongePlatformWorld(ServerWorld world, ResourceKey worldKey, String name,
                               int originX, int originY, int originZ,
                               int sizeX, int sizeY, int sizeZ,
                               SpongeBlockPolicy policy) {
        this.world = Objects.requireNonNull(world, "world");
        this.worldKey = Objects.requireNonNull(worldKey, "worldKey");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.sampler = (x, y, z) -> policy.isPassable(world.block(x, y, z));
        this.name = Objects.requireNonNull(name, "name");
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
    }

    /** Test constructor: no Sponge server, registries or writable world required. */
    SpongePlatformWorld(String name, int originX, int originY, int originZ,
                        int sizeX, int sizeY, int sizeZ, PassableSampler sampler) {
        this.world = null;
        this.worldKey = null;
        this.policy = null;
        this.sampler = Objects.requireNonNull(sampler, "sampler");
        this.name = Objects.requireNonNull(name, "name");
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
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

    @Override
    public boolean isPassable(int x, int y, int z) {
        if (!containsLocal(x, y, z)) {
            return false;
        }
        return sampler.isPassable(originX + x, originY + y, originZ + z);
    }

    @Override
    public String blockType(int x, int y, int z) {
        if (world == null || !containsLocal(x, y, z)) {
            return "?";
        }
        return SpongeBlockCodec.idOf(world.block(originX + x, originY + y, originZ + z));
    }

    @Override
    public boolean isWritable() {
        return world != null;
    }

    /**
     * Writes a block for the shared edit commands. Accepts {@code AIR}/{@code STONE}/{@code GLASS}
     * ({@link dev.starbeam.platform.api.BlockKinds}), {@code minecraft:name} ids and Paper-style
     * material names. Out-of-domain or unknown names are rejected with {@code false} (the shared
     * layer reports the failure); never throws for a bad block name.
     */
    @Override
    public boolean setBlock(int x, int y, int z, String blockType) {
        if (world == null || !containsLocal(x, y, z) || blockType == null || blockType.isBlank()) {
            return false;
        }
        final BlockState state;
        try {
            state = SpongeBlockCodec.state(blockType);
        } catch (RuntimeException e) {
            return false;
        }
        BlockChangeFlag flags = BlockChangeFlags.ALL.withPhysics(false);
        return world.setBlock(originX + x, originY + y, originZ + z, state, flags);
    }

    /** Reads the live block state (production only; {@code null} for the test seam / out of bounds). */
    public BlockState blockState(int x, int y, int z) {
        if (world == null || !containsLocal(x, y, z)) {
            return null;
        }
        return world.block(originX + x, originY + y, originZ + z);
    }

    public ServerWorld world() {
        return world;
    }

    public ResourceKey worldKey() {
        return worldKey;
    }

    public SpongeBlockPolicy policy() {
        return policy;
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

    public boolean containsLocal(int x, int y, int z) {
        return x >= 0 && y >= 0 && z >= 0 && x < sizeX && y < sizeY && z < sizeZ;
    }

    /** World position of a local position, or {@code null} when out of domain. */
    public int[] toWorld(int x, int y, int z) {
        if (!containsLocal(x, y, z)) {
            return null;
        }
        return new int[]{originX + x, originY + y, originZ + z};
    }
}
