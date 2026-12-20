package dev.starbeam.core.change;

import java.util.List;
import java.util.Objects;

/**
 * An immutable, ordered batch of block changes submitted as one logical unit.
 *
 * <p>A batch changes a set of cells from the state before the batch to the state after it. If the
 * same position appears more than once, the last change is the resulting state; the engine should
 * normally coalesce such changes before applying the batch. Batch order is the submission order
 * and determines revision allocation; changes within one batch are not individually visible to
 * readers.</p>
 *
 * <p>The batch carries no revision: the engine assigns the next revision on acceptance. Origin
 * is diagnostic only and does not affect sealing semantics.</p>
 */
public record ChangeBatch(List<BlockChange> changes, ChangeOrigin origin) {

    public ChangeBatch {
        changes = List.copyOf(Objects.requireNonNull(changes, "changes"));
        origin = Objects.requireNonNull(origin, "origin");
    }

    /** Convenience constructor using {@link ChangeOrigin#OTHER}. */
    public ChangeBatch(List<BlockChange> changes) {
        this(changes, ChangeOrigin.OTHER);
    }

    public static ChangeBatch empty() {
        return new ChangeBatch(List.of(), ChangeOrigin.OTHER);
    }

    public static ChangeBatch of(BlockChange... changes) {
        return new ChangeBatch(List.of(changes), ChangeOrigin.OTHER);
    }

    public static ChangeBatch of(ChangeOrigin origin, BlockChange... changes) {
        return new ChangeBatch(List.of(changes), origin);
    }

    public boolean isEmpty() {
        return changes.isEmpty();
    }

    public int size() {
        return changes.size();
    }
}
