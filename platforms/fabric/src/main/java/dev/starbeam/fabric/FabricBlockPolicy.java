package dev.starbeam.fabric;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Configurable world-default passability policy for the Fabric adapter. It mirrors the Paper /
 * Sponge {@code policy:} block semantics:
 *
 * <ul>
 *   <li><b>passable-list</b> (default): air is PASSABLE, plus every block id in
 *       {@code policy.extra-passable}; every other block (stone, glass, water, lava, ...) is a
 *       BARRIER.</li>
 *   <li><b>barrier-list</b>: only block ids in {@code policy.barrier-list} are BARRIER; every
 *       unlisted block (air, decoration, unlisted solids) is PASSABLE. An empty list means every
 *       cell is passable.</li>
 * </ul>
 *
 * <p>This class only decides the <em>world default</em> ({@link dev.starbeam.platform.PlatformWorld#isPassable}).
 * Registered {@code BlockStateOracle}s still override it through takeover mode. Block names are
 * registry ids (namespaced or bare paths such as {@code GLASS} / {@code minecraft:glass}); they are
 * compared by block, not by block state, so all states of a listed block have the same class.
 * Unknown ids stay in the policy identity but simply do not match any live block.</p>
 */
final class FabricBlockPolicy {
    static final String MODE_PASSABLE_LIST = "passable-list";
    static final String MODE_BARRIER_LIST = "barrier-list";

    private final String mode;
    private final Set<String> extraPassable;
    private final Set<String> barrierList;
    private final String policyVersion;
    private final String describe;

    private FabricBlockPolicy(String mode, List<String> extraNames, List<String> barrierNames) {
        this.mode = mode;
        this.extraPassable = canonicalSet(extraNames);
        this.barrierList = canonicalSet(barrierNames);
        if (MODE_BARRIER_LIST.equals(mode)) {
            StringBuilder sb = new StringBuilder("barrier-list-v1");
            if (!barrierList.isEmpty()) {
                sb.append('[').append(String.join(",", barrierList)).append(']');
            }
            this.policyVersion = sb.toString();
        } else {
            StringBuilder sb = new StringBuilder("air-only-v1");
            if (!extraPassable.isEmpty()) {
                sb.append('+').append(String.join(",", extraPassable));
            }
            this.policyVersion = sb.toString();
        }
        this.describe = "mode=" + mode + " extraPassable=" + extraPassable + " barrierList=" + barrierList
                + " policyVersion=" + policyVersion;
    }

    /**
     * Builds a policy from config strings. {@code mode} accepts the same aliases as Paper/Sponge
     * ({@code barriers}, {@code barrier}, {@code barrier_whitelist}, {@code passable},
     * {@code passable_whitelist}, {@code air-only}).
     *
     * @throws IllegalArgumentException when {@code mode} is not one of the supported modes
     */
    static FabricBlockPolicy fromConfig(String mode, List<String> extraPassable, List<String> barrierList) {
        String m = mode == null ? MODE_PASSABLE_LIST : mode.trim().toLowerCase(Locale.ROOT);
        if (m.equals("barriers") || m.equals("barrier") || m.equals("barrier_whitelist")) {
            m = MODE_BARRIER_LIST;
        } else if (m.equals("passable") || m.equals("passable_whitelist") || m.equals("air-only") || m.isEmpty()) {
            m = MODE_PASSABLE_LIST;
        } else if (!m.equals(MODE_PASSABLE_LIST) && !m.equals(MODE_BARRIER_LIST)) {
            throw new IllegalArgumentException("unknown policy.mode '" + mode
                    + "' (expected passable-list or barrier-list)");
        }
        return new FabricBlockPolicy(m,
                extraPassable == null ? List.of() : extraPassable,
                barrierList == null ? List.of() : barrierList);
    }

    /** The no-config default: air only is passable, every other block is a barrier. */
    static FabricBlockPolicy defaults() {
        return new FabricBlockPolicy(MODE_PASSABLE_LIST, List.of(), List.of());
    }

    private static Set<String> canonicalSet(List<String> raw) {
        Set<String> out = new LinkedHashSet<>();
        for (String s : raw) {
            String id = canonicalId(s);
            if (id != null) {
                out.add(id);
            }
        }
        List<String> sorted = new ArrayList<>(out);
        Collections.sort(sorted);
        return Collections.unmodifiableSet(new LinkedHashSet<>(sorted));
    }

    /** Lowercases a block name and qualifies a bare path with the {@code minecraft} namespace. */
    static String canonicalId(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim().toLowerCase(Locale.ROOT).replace(' ', '_');
        if (s.isEmpty()) {
            return null;
        }
        return s.indexOf(':') >= 0 ? s : "minecraft:" + s;
    }

    String mode() {
        return mode;
    }

    String policyVersion() {
        return policyVersion;
    }

    String describe() {
        return describe;
    }

    /**
     * Whether the caller has to resolve a block id for this state. Lets the world adapter skip a
     * registry lookup for the common air / empty-barrier-list cases without changing semantics.
     */
    boolean needsBlockId(boolean air) {
        if (MODE_BARRIER_LIST.equals(mode)) {
            return !barrierList.isEmpty();
        }
        return !air;
    }

    /**
     * World-default classification. {@code air} is {@code BlockState.isAir()}; {@code blockId} is
     * the registry id of the block (e.g. {@code minecraft:glass}) when {@link #needsBlockId(boolean)}
     * returned true, otherwise it may be null.
     *
     * @return true = PASSABLE, false = BARRIER
     */
    boolean isPassable(boolean air, String blockId) {
        if (MODE_BARRIER_LIST.equals(mode)) {
            if (barrierList.isEmpty()) {
                return true;
            }
            // Unknown/missing block data fails closed. Listed ids are compared exactly, so listing
            // minecraft:air makes plain air a barrier but leaves cave_air/void_air passable unless
            // they are listed too (same material-based semantics as Paper).
            return blockId != null && !barrierList.contains(blockId);
        }
        if (air) {
            return true;
        }
        return blockId != null && extraPassable.contains(blockId);
    }
}
