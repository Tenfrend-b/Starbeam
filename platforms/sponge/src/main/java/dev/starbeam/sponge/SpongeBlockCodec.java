package dev.starbeam.sponge;

import org.spongepowered.api.ResourceKey;
import org.spongepowered.api.Sponge;
import org.spongepowered.api.block.BlockState;
import org.spongepowered.api.block.BlockType;
import org.spongepowered.api.registry.RegistryTypes;

import java.util.Locale;
import java.util.Map;

/**
 * Maps between the loader-neutral block-kind names used by the shared runtime / config
 * ({@code "AIR"}, {@code "STONE"}, {@code "GLASS"}, {@code "minecraft:iron_block"}, Paper-style
 * {@code "IRON_BLOCK"}, ...) and Sponge {@link BlockState}s.
 *
 * <p>Shared runtime writes use {@code BlockKinds.AIR/STONE/GLASS} (or a block id). Reads return a
 * canonical {@code namespace:path} id (the shared layer only needs to compare glass / passability,
 * which is decided by the adapter's {@link SpongeBlockPolicy}).</p>
 *
 * <p>Must only be called on the server thread once Sponge is initialised (registry lookup).</p>
 */
public final class SpongeBlockCodec {
    /** Legacy Bukkit/Paper enum names that differ from the modern block id ({@code upper -> id}). */
    private static final Map<String, String> LEGACY_ALIASES = Map.ofEntries(
            Map.entry("GRASS", "grass_block"),
            Map.entry("GRASS_PATH", "dirt_path"),
            Map.entry("WOOD", "oak_planks"),
            Map.entry("LOG", "oak_log"),
            Map.entry("LEAVES", "oak_leaves"),
            Map.entry("SAPLING", "oak_sapling"),
            Map.entry("SIGN", "oak_sign"),
            Map.entry("WALL_SIGN", "oak_wall_sign"),
            Map.entry("WOOL", "white_wool"),
            Map.entry("CARPET", "white_carpet"),
            Map.entry("STAINED_GLASS", "white_stained_glass"),
            Map.entry("STAINED_GLASS_PANE", "white_stained_glass_pane"),
            Map.entry("STAINED_CLAY", "white_terracotta"),
            Map.entry("HARD_CLAY", "terracotta"),
            Map.entry("MOB_SPAWNER", "spawner"),
            Map.entry("IRON_FENCE", "iron_bars"),
            Map.entry("THIN_GLASS", "glass_pane"),
            Map.entry("SNOW_BLOCK", "snow_block"),
            Map.entry("WATER", "water"),
            Map.entry("LAVA", "lava"));

    private SpongeBlockCodec() {
    }

    /**
     * Normalises a user/config block name to {@code namespace:path}: bare names are
     * {@code minecraft:}, case-insensitive, hyphen tolerant, with a few legacy Paper aliases.
     */
    public static String normalizeId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("empty block name");
        }
        String s = raw.trim();
        String ns = "minecraft";
        String path = s;
        int colon = s.indexOf(':');
        if (colon > 0) {
            ns = s.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            path = s.substring(colon + 1).trim();
        } else if (colon == 0) {
            path = s.substring(1).trim();
        }
        String upper = path.replace('-', '_').toUpperCase(Locale.ROOT);
        if ("minecraft".equals(ns)) {
            String alias = LEGACY_ALIASES.get(upper);
            path = alias != null ? alias : path.replace('-', '_').toLowerCase(Locale.ROOT);
        } else {
            path = path.replace('-', '_').toLowerCase(Locale.ROOT);
        }
        if (path.isEmpty()) {
            throw new IllegalArgumentException("empty block path in '" + raw + "'");
        }
        return ns + ":" + path;
    }

    /** Parses {@code namespace:path} or a bare name to a Sponge {@link ResourceKey}. */
    public static ResourceKey resourceKey(String raw) {
        String id = normalizeId(raw);
        int colon = id.indexOf(':');
        return ResourceKey.of(id.substring(0, colon), id.substring(colon + 1));
    }

    /**
     * Paper-style uppercase material name for a block name/id (e.g. {@code "minecraft:iron_block"}
     * -> {@code "IRON_BLOCK"}), used for policy identity strings and config matching.
     */
    public static String paperName(String raw) {
        String id = normalizeId(raw);
        int colon = id.indexOf(':');
        String ns = id.substring(0, colon);
        String path = id.substring(colon + 1);
        return "minecraft".equals(ns) ? path.toUpperCase(Locale.ROOT) : ns + ":" + path.toUpperCase(Locale.ROOT);
    }

    /** Resolves a block name to a Sponge {@link BlockType}; throws {@link IllegalArgumentException} if unknown. */
    public static BlockType blockType(String raw) {
        ResourceKey key = resourceKey(raw);
        return Sponge.game().registry(RegistryTypes.BLOCK_TYPE).findValue(key)
                .orElseThrow(() -> new IllegalArgumentException("unknown block type: " + raw));
    }

    /** Resolves a block name to its default {@link BlockState} (for set/break/build edits). */
    public static BlockState state(String raw) {
        return blockType(raw).defaultState();
    }

    /** Canonical {@code namespace:path} id of a block state, as used by {@code PlatformWorld.blockType}. */
    public static String idOf(BlockState state) {
        if (state == null) {
            return "minecraft:air";
        }
        return Sponge.game().registry(RegistryTypes.BLOCK_TYPE).findValueKey(state.type())
                .map(ResourceKey::asString)
                .orElse("minecraft:air");
    }

    /** Paper-style name of a block state (for passability policy logs/diagnostics). */
    public static String paperNameOf(BlockState state) {
        String id = idOf(state);
        int colon = id.indexOf(':');
        String ns = id.substring(0, colon);
        String path = id.substring(colon + 1);
        return "minecraft".equals(ns) ? path.toUpperCase(Locale.ROOT) : ns + ":" + path.toUpperCase(Locale.ROOT);
    }
}
