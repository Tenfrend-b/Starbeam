package dev.starbeam.core.change;

import dev.starbeam.core.geometry.WorldPos;

import java.util.Objects;

/**
 * One committed block-state transition inside the sector.
 *
 * <p>This is a state-delta message, not a Minecraft event. The authoritative producer must supply
 * the real before/after state ids, including changes caused by pistons, explosions, entities,
 * fluids, commands, world generation and bulk edits (see docs/04).</p>
 *
 * <p>A no-op transition (same id) is allowed and must be ignored by the engine; it is useful when
 * an adapter reports a conservative superset of changed positions.</p>
 */
public record BlockChange(WorldPos pos, int beforeStateId, int afterStateId) {

    public BlockChange {
        Objects.requireNonNull(pos, "pos");
        pos.requireInSector();
    }

    public boolean isNoOp() {
        return beforeStateId == afterStateId;
    }
}
