package dev.starbeam.fabric;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Loader-neutral tests for Fabric's configurable barrier classification. */
class FabricBlockPolicyTest {

    @Test
    void defaultsToAirOnlyPassable() {
        FabricBlockPolicy p = FabricBlockPolicy.defaults();
        assertTrue(p.isPassable(true, null));
        assertFalse(p.isPassable(false, "minecraft:stone"));
        assertFalse(p.isPassable(false, "minecraft:glass"));
        assertFalse(p.isPassable(false, "minecraft:water"));
        assertEquals("air-only-v1", p.policyVersion());
        assertFalse(p.needsBlockId(true));
        assertTrue(p.needsBlockId(false));
    }

    @Test
    void barrierListMakesOnlyListedBlocksBarriers() {
        FabricBlockPolicy p = FabricBlockPolicy.fromConfig("barrier-list",
                List.of("minecraft:water"), List.of("GLASS", "white_stained_glass", "minecraft:glass"));
        assertFalse(p.isPassable(false, "minecraft:glass"));
        assertFalse(p.isPassable(false, "minecraft:white_stained_glass"));
        assertTrue(p.isPassable(false, "minecraft:stone"));
        // extra-passable only applies to passable-list mode
        assertTrue(p.isPassable(false, "minecraft:water"));
        assertTrue(p.isPassable(true, "minecraft:air"));
        assertEquals("barrier-list-v1[minecraft:glass,minecraft:white_stained_glass]", p.policyVersion());
        assertTrue(p.needsBlockId(false));
    }

    @Test
    void emptyBarrierListMeansEverythingIsPassable() {
        FabricBlockPolicy p = FabricBlockPolicy.fromConfig("barriers", List.of(), List.of());
        assertTrue(p.isPassable(false, "minecraft:bedrock"));
        assertTrue(p.isPassable(true, null));
        assertFalse(p.needsBlockId(false));
        assertEquals("barrier-list-v1", p.policyVersion());
    }

    @Test
    void barrierListMatchesBlockIdsNotAirPredicate() {
        FabricBlockPolicy p = FabricBlockPolicy.fromConfig("barrier", List.of(), List.of("AIR"));
        assertFalse(p.isPassable(true, "minecraft:air"));
        assertTrue(p.isPassable(true, "minecraft:cave_air"));
        assertTrue(p.isPassable(true, "minecraft:void_air"));
    }

    @Test
    void passableListAddsExtraPassableBlocks() {
        FabricBlockPolicy p = FabricBlockPolicy.fromConfig("passable-list",
                List.of("WATER", "short_grass", "minecraft:water"), List.of("GLASS"));
        assertTrue(p.isPassable(false, "minecraft:water"));
        assertTrue(p.isPassable(false, "minecraft:short_grass"));
        assertFalse(p.isPassable(false, "minecraft:stone"));
        // barrier-list is ignored in passable-list mode
        assertFalse(p.isPassable(false, "minecraft:glass"));
        assertEquals("air-only-v1+minecraft:short_grass,minecraft:water", p.policyVersion());
        assertFalse(p.needsBlockId(true));
        assertTrue(p.needsBlockId(false));
    }

    @Test
    void modesAcceptPaperAliasesAndRejectTypos() {
        for (String alias : List.of("passable", "passable_whitelist", "air-only", "")) {
            assertEquals(FabricBlockPolicy.MODE_PASSABLE_LIST,
                    FabricBlockPolicy.fromConfig(alias, List.of(), List.of()).mode(), alias);
        }
        for (String alias : List.of("barrier", "barriers", "barrier_whitelist", "BARRIER-LIST")) {
            assertEquals(FabricBlockPolicy.MODE_BARRIER_LIST,
                    FabricBlockPolicy.fromConfig(alias, List.of(), List.of()).mode(), alias);
        }
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> FabricBlockPolicy.fromConfig("bogus", List.of(), List.of()));
        assertTrue(e.getMessage().contains("policy.mode"));
    }

    @Test
    void propertiesFileParsesPolicyAndRegions(@TempDir Path dir) throws Exception {
        Path cfg = dir.resolve("starbeam-fabric.properties");
        Files.writeString(cfg, String.join("\n",
                "starbeam.fabric.regions=spawn,base",
                "starbeam.fabric.region.spawn.world=overworld",
                "starbeam.fabric.region.spawn.origin.x=10",
                "starbeam.fabric.region.spawn.size=32",
                "starbeam.fabric.region.base.world=minecraft:the_nether",
                "starbeam.fabric.region.base.origin.x=100",
                "starbeam.fabric.region.base.size.x=48",
                "starbeam.fabric.region.base.size.y=32",
                "starbeam.fabric.region.base.size.z=64",
                "starbeam.fabric.policy.mode=barrier-list",
                "starbeam.fabric.policy.barrier-list=GLASS, white_stained_glass, tinted_glass",
                "starbeam.fabric.policy.extra-passable=water"), StandardCharsets.UTF_8);

        String oldConfig = System.getProperty("starbeam.fabric.config");
        System.setProperty("starbeam.fabric.config", cfg.toString());
        try {
            FabricAdapterConfig c = FabricAdapterConfig.load();
            assertTrue(c.configFileLoaded);
            assertEquals(2, c.regions.size());
            assertEquals("minecraft:overworld", c.regions.get(0).world);
            assertEquals(10, c.regions.get(0).originX);
            assertEquals(32, c.regions.get(0).sizeX);
            assertEquals(48, c.regions.get(1).sizeX);
            assertEquals(32, c.regions.get(1).sizeY);
            assertEquals(64, c.regions.get(1).sizeZ);
            assertEquals(FabricBlockPolicy.MODE_BARRIER_LIST, c.policy.mode());
            assertFalse(c.policy.isPassable(false, "minecraft:glass"));
            assertFalse(c.policy.isPassable(false, "minecraft:white_stained_glass"));
            assertFalse(c.policy.isPassable(false, "minecraft:tinted_glass"));
            assertTrue(c.policy.isPassable(false, "minecraft:stone"));
            // extra-passable is ignored in barrier-list mode
            assertTrue(c.policy.isPassable(false, "minecraft:water"));
            assertTrue(c.describe().contains("policy=mode=barrier-list"));
            assertTrue(c.describe().contains("configFile=" + cfg + " (loaded)"));
        } finally {
            if (oldConfig == null) {
                System.clearProperty("starbeam.fabric.config");
            } else {
                System.setProperty("starbeam.fabric.config", oldConfig);
            }
        }
    }

    @Test
    void invalidModeFallsBackToSafeAirOnlyDefault(@TempDir Path dir) throws Exception {
        Path cfg = dir.resolve("bad-policy.properties");
        Files.writeString(cfg, String.join("\n",
                "starbeam.fabric.policy.mode=barrier-lst",
                "starbeam.fabric.policy.barrier-list=GLASS"), StandardCharsets.UTF_8);

        String oldConfig = System.getProperty("starbeam.fabric.config");
        System.setProperty("starbeam.fabric.config", cfg.toString());
        try {
            FabricAdapterConfig c = FabricAdapterConfig.load();
            assertEquals(FabricBlockPolicy.MODE_PASSABLE_LIST, c.policy.mode());
            assertFalse(c.policy.isPassable(false, "minecraft:stone"));
            assertFalse(c.policy.isPassable(false, "minecraft:glass"));
        } finally {
            if (oldConfig == null) {
                System.clearProperty("starbeam.fabric.config");
            } else {
                System.setProperty("starbeam.fabric.config", oldConfig);
            }
        }
    }
}
