package dev.starbeam.paper;

import dev.starbeam.paper.api.GroupInfo;
import dev.starbeam.paper.api.SealQueryResult;
import org.junit.jupiter.api.Test;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the 1.1 public API surface: tree concepts (root/anchor/armDir) must not come back as
 * fields on the Paper records, while the non-tree diagnostics (group id/size, a/barrier, column
 * mask, touching groups) remain available.
 */
class ApiSurfaceTest {
    private static List<String> components(Class<?> recordType) {
        List<String> names = new ArrayList<>();
        for (RecordComponent c : recordType.getRecordComponents()) {
            names.add(c.getName());
        }
        return names;
    }

    @Test
    void groupInfoCarriesOnlyRegionIdGroupIdVerdictAndSize() {
        assertEquals(List.of("regionId", "id", "verdict", "size"), components(GroupInfo.class));
    }

    @Test
    void sealQueryResultHasNoRootOrAnchorFieldsAndKeepsNonTreeDiagnostics() {
        List<String> names = components(SealQueryResult.class);
        for (String n : names) {
            String lower = n.toLowerCase(Locale.ROOT);
            assertFalse(lower.contains("root"), "tree field leaked into SealQueryResult: " + n);
            assertFalse(lower.contains("anchor"), "tree field leaked into SealQueryResult: " + n);
            assertFalse(lower.contains("armdir"), "tree field leaked into SealQueryResult: " + n);
        }
        assertEquals(List.of("verdict", "reason", "revision", "epoch", "observedRevision",
                "requiredRevision", "groupId", "groupSize", "a", "barrier", "columnHitMask",
                "allSixHit", "groupsTouching"), names);
        assertTrue(names.contains("groupsTouching"), "non-A touching group ids are part of the 1.1 result");
    }
}
