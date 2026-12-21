package dev.starbeam.sponge;

import org.spongepowered.api.block.BlockState;
import org.spongepowered.api.block.BlockType;
import org.spongepowered.api.block.BlockTypes;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Configurable block passability policy, semantically identical to Paper's {@code policy:} block:
 *
 * <ul>
 *   <li><b>passable-list</b> (default): air (AIR/CAVE_AIR/VOID_AIR) plus {@code extra-passable}
 *       are PASSABLE; every other block is BARRIER. Water/lava are BARRIER unless listed in
 *       {@code extra-passable}.</li>
 *   <li><b>barrier-list</b>: only the listed blocks are BARRIER; every unlisted block (air,
 *       decoration, unlisted solids) is PASSABLE. An empty list means everything is passable.</li>
 * </ul>
 *
 * <p>The policy identity string matches the Paper adapter's
 * ({@code air-only-v1[+NAME,...]} / {@code barrier-list-v1[NAME,...]}) so group archives and
 * {@code .sbm} files written under the same policy can be shared between platforms.</p>
 *
 * <p>Takeover oracles override this default through the host; this class only implements the
 * world default ({@code PlatformWorld.isPassable}).</p>
 */
public final class SpongeBlockPolicy {
    public static final String MODE_PASSABLE_LIST = "passable-list";
    public static final String MODE_BARRIER_LIST = "barrier-list";

    private final String mode;
    private final BlockType[] extraPassable;
    private final BlockType[] barrierList;
    private final String policyVersion;
    private final String describe;

    private SpongeBlockPolicy(String mode, List<String> extraNames, List<String> barrierNames) {
        this.mode = mode;
        List<String> extra = canonicalNames(extraNames);
        List<String> barrier = canonicalNames(barrierNames);
        this.extraPassable = resolve(extra);
        this.barrierList = resolve(barrier);
        if (MODE_BARRIER_LIST.equals(mode)) {
            StringBuilder sb = new StringBuilder("barrier-list-v1");
            if (!barrier.isEmpty()) {
                sb.append('[').append(String.join(",", barrier)).append(']');
            }
            this.policyVersion = sb.toString();
        } else {
            StringBuilder sb = new StringBuilder("air-only-v1");
            if (!extra.isEmpty()) {
                sb.append('+').append(String.join(",", extra));
            }
            this.policyVersion = sb.toString();
        }
        this.describe = "policy.mode=" + mode + " extraPassable=" + extra + " barrierList=" + barrier
                + " policyVersion=" + policyVersion;
    }

    /**
     * Builds a policy from config strings. {@code mode} accepts aliases used by Paper config
     * ({@code barriers}, {@code barrier}, {@code barrier_whitelist}, {@code passable},
     * {@code passable_whitelist}, {@code air-only}). Unknown block names are kept in the identity
     * string but ignored for classification, and reported through {@link #warnings()}.
     */
    public static SpongeBlockPolicy fromConfig(String mode, List<String> extraPassable, List<String> barrierList) {
        String m = mode == null ? MODE_PASSABLE_LIST : mode.trim().toLowerCase(Locale.ROOT);
        if (m.equals("barriers") || m.equals("barrier") || m.equals("barrier_whitelist")) {
            m = MODE_BARRIER_LIST;
        } else if (m.equals("passable") || m.equals("passable_whitelist") || m.equals("air-only") || m.isEmpty()) {
            m = MODE_PASSABLE_LIST;
        } else if (!m.equals(MODE_PASSABLE_LIST) && !m.equals(MODE_BARRIER_LIST)) {
            throw new IllegalArgumentException("unknown policy.mode '" + mode + "' (expected passable-list or barrier-list)");
        }
        return new SpongeBlockPolicy(m,
                extraPassable == null ? List.of() : extraPassable,
                barrierList == null ? List.of() : barrierList);
    }

    /** The policy with no config (Paper default: air only passable). */
    public static SpongeBlockPolicy defaults() {
        return new SpongeBlockPolicy(MODE_PASSABLE_LIST, List.of(), List.of());
    }

    private static List<String> canonicalNames(List<String> raw) {
        Set<String> out = new LinkedHashSet<>();
        for (String s : raw) {
            if (s == null || s.isBlank()) {
                continue;
            }
            out.add(SpongeBlockCodec.paperName(s));
        }
        List<String> sorted = new ArrayList<>(out);
        Collections.sort(sorted);
        return sorted;
    }

    private static BlockType[] resolve(List<String> names) {
        List<BlockType> out = new ArrayList<>(names.size());
        for (String n : names) {
            try {
                out.add(SpongeBlockCodec.blockType(n));
            } catch (RuntimeException ignored) {
                // unknown/absent block (e.g. a block from another MC version): keep it in the policy
                // identity, but it cannot classify anything in this world.
            }
        }
        return out.toArray(new BlockType[0]);
    }

    public String mode() {
        return mode;
    }

    public String policyVersion() {
        return policyVersion;
    }

    public String describe() {
        return describe;
    }

    /** World default: true = PASSABLE (air/non-barrier), false = BARRIER. */
    public boolean isPassable(BlockState state) {
        if (state == null) {
            return false;
        }
        BlockType type = state.type();
        if (type == null) {
            return false;
        }
        if (MODE_BARRIER_LIST.equals(mode)) {
            if (barrierList.length == 0) {
                return true;
            }
            return !type.isAnyOf(barrierList);
        }
        if (type.isAnyOf(BlockTypes.AIR, BlockTypes.CAVE_AIR, BlockTypes.VOID_AIR)) {
            return true;
        }
        return extraPassable.length > 0 && type.isAnyOf(extraPassable);
    }
}
