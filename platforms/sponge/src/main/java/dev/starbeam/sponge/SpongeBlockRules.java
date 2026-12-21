package dev.starbeam.sponge;

import org.spongepowered.api.block.BlockState;
import org.spongepowered.api.block.BlockType;
import org.spongepowered.api.block.BlockTypes;
import org.spongepowered.api.fluid.FluidState;

/**
 * Pure default passability rule for the Sponge adapter: air and non-solid fluids are PASSABLE,
 * everything else is BARRIER (fail-closed). This mirrors the host-neutral default described in
 * {@code starbeam-platform/README.md} ("air / non-solid fluid = passable; everything else =
 * barrier").
 *
 * <p>Explicitly passable vanilla block types:</p>
 * <ul>
 *   <li>{@code minecraft:air}, {@code minecraft:cave_air}, {@code minecraft:void_air};</li>
 *   <li>{@code minecraft:water}, {@code minecraft:lava} when their {@link FluidState} is non-empty.</li>
 * </ul>
 *
 * <p>Everything else - including waterlogged solid blocks, plants, fire, snow layers, torches and
 * other non-solid blocks - is treated as a barrier. This is deliberately conservative for an
 * airtightness oracle: a block that is not clearly air/open fluid never opens a seal. A mod that
 * wants a different rule registers a {@code BlockStateOracle} through the API; oracle answers
 * override this default.</p>
 */
public final class SpongeBlockRules {
    private SpongeBlockRules() {
    }

    /** Server-thread-safe: only reads immutable block/fluid state values. */
    public static boolean isPassable(BlockState state) {
        if (state == null) {
            return false;
        }
        BlockType type = state.type();
        if (type == null) {
            return false;
        }
        if (type.isAnyOf(BlockTypes.AIR, BlockTypes.CAVE_AIR, BlockTypes.VOID_AIR)) {
            return true;
        }
        if (type.isAnyOf(BlockTypes.WATER, BlockTypes.LAVA)) {
            FluidState fluid = state.fluidState();
            return fluid != null && !fluid.isEmpty();
        }
        return false;
    }
}
