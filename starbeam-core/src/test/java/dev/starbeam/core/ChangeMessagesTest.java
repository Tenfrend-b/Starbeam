package dev.starbeam.core;

import dev.starbeam.core.change.BlockChange;
import dev.starbeam.core.change.ChangeBatch;
import dev.starbeam.core.change.ChangeOrigin;
import dev.starbeam.core.geometry.WorldPos;
import dev.starbeam.core.version.Revision;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChangeMessagesTest {

    @Test
    void revisionIsMonotonicAndNonNegative() {
        Revision zero = Revision.ZERO;
        assertEquals(0, zero.value());
        assertEquals(1, zero.next().value());
        assertTrue(zero.isOlderThan(zero.next()));
        assertThrows(IllegalArgumentException.class, () -> new Revision(-1));
        assertThrows(ArithmeticException.class, () -> new Revision(Long.MAX_VALUE).next());
    }

    @Test
    void blockChangesValidateSectorAndNoOps() {
        BlockChange change = new BlockChange(WorldPos.of(1, 2, 3), 0, 1);
        assertFalse(change.isNoOp());
        assertTrue(new BlockChange(WorldPos.of(1, 2, 3), 1, 1).isNoOp());
        assertThrows(IllegalArgumentException.class,
                () -> new BlockChange(WorldPos.of(1024, 0, 0), 0, 1));
    }

    @Test
    void batchesAreImmutableAndOrdered() {
        List<BlockChange> mutable = new ArrayList<>();
        mutable.add(new BlockChange(WorldPos.of(0, 0, 0), 0, 1));
        ChangeBatch batch = new ChangeBatch(mutable, ChangeOrigin.PISTON);
        mutable.add(new BlockChange(WorldPos.of(1, 0, 0), 0, 1));

        assertEquals(1, batch.size());
        assertEquals(ChangeOrigin.PISTON, batch.origin());
        assertEquals(WorldPos.of(0, 0, 0), batch.changes().get(0).pos());
        assertThrows(UnsupportedOperationException.class,
                () -> batch.changes().add(new BlockChange(WorldPos.of(2, 0, 0), 0, 1)));

        assertTrue(ChangeBatch.empty().isEmpty());
        assertEquals(ChangeOrigin.OTHER, ChangeBatch.of(new BlockChange(WorldPos.of(0, 0, 0), 0, 1)).origin());
        assertEquals(ChangeOrigin.EXPLOSION,
                ChangeBatch.of(ChangeOrigin.EXPLOSION, new BlockChange(WorldPos.of(0, 0, 0), 0, 1)).origin());
    }
}
