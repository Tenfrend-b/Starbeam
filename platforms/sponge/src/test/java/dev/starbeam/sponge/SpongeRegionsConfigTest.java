package dev.starbeam.sponge;

import dev.starbeam.platform.PlatformServiceConfig;
import dev.starbeam.platform.RegionSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpongeRegionsConfigTest {
    @TempDir
    Path tmp;

    private Path write(String name, String yaml) throws IOException {
        Path p = tmp.resolve(name);
        Files.createDirectories(p.getParent() == null ? tmp : p.getParent());
        Files.writeString(p, yaml, StandardCharsets.UTF_8);
        return p;
    }

    @Test
    void createsConfigYmlAndUsesSpongeFullDefaults() throws IOException {
        SpongeRegionsConfig c = SpongeRegionsConfig.load(tmp, new Properties());

        assertTrue(Files.isRegularFile(tmp.resolve("config.yml")), "first load must create config.yml");
        String text = Files.readString(c.configFile, StandardCharsets.UTF_8);
        assertTrue(text.contains("origin-y: 64"));
        assertTrue(text.contains("size-x: 128"));
        assertTrue(text.contains("tick-interval: 1"));

        assertEquals("zh-CN", c.language);
        assertEquals("minecraft:overworld", c.defaultWorld);
        assertEquals(0, c.domainOriginX);
        assertEquals(64, c.domainOriginY);
        assertEquals(0, c.domainOriginZ);
        assertEquals(128, c.domainSizeX);
        assertEquals(128, c.domainSizeY);
        assertEquals(128, c.domainSizeZ);
        assertEquals(48, c.testCenterX);
        assertEquals(96, c.testCenterY);
        assertEquals(48, c.testCenterZ);
        assertEquals(1, c.tickInterval);
        assertEquals(1024, c.queueCapacity);
        assertEquals(250, c.coalesceWindowMs);
        assertEquals("single", c.regionMode);
        assertEquals(SpongeBlockPolicy.MODE_PASSABLE_LIST, c.policyMode);
        assertTrue(c.archiveEnabled);
        assertTrue(c.sbmDeflate);
        assertFalse(c.multiRegion());
        assertFalse(c.legacyConverted);

        // Single mode -> one "default" region built from the domain settings.
        List<RegionSpec> specs = c.toRegionSpecs();
        assertEquals(1, specs.size());
        RegionSpec r = specs.get(0);
        assertEquals("default", r.id());
        assertEquals("minecraft:overworld", r.world());
        assertEquals(0, r.originX());
        assertEquals(64, r.originY());
        assertEquals(0, r.originZ());
        assertEquals(128, r.sizeX());
        assertEquals(128, r.sizeY());
        assertEquals(128, r.sizeZ());
        assertEquals(48, r.testX());
        assertEquals(96, r.testY());
        assertEquals(48, r.testZ());

        PlatformServiceConfig sc = c.toServiceConfig(tmp, null);
        assertEquals("zh-CN", sc.language());
        assertEquals(tmp, sc.dataDirectory());
        assertEquals("minecraft:overworld", sc.defaultWorld());
        assertEquals(1024, sc.queueCapacity());
        assertEquals(250, sc.coalesceWindowMs());
        assertTrue(sc.archiveEnabled());
        assertTrue(sc.sbmDeflate());
        assertTrue(sc.autoAudit());
        assertTrue(sc.logBatches());
        assertFalse(sc.preload());
        assertEquals(25, sc.trackLogEvery());
        assertEquals(5.0, sc.trackSlowSyncMs());
        assertEquals(25.0, sc.trackSlowEngineMs());

        // Paper-compatible policy identity (no extra passable blocks).
        assertEquals("air-only-v1", c.policy().policyVersion());
    }

    @Test
    void multiRegionListPolicyArchiveAndDiagnosticsMapToSharedConfig() throws IOException {
        write("config.yml", String.join("\n",
                "language: en",
                "domain:",
                "  world: minecraft:overworld",
                "  origin-x: 0",
                "  origin-y: 64",
                "  origin-z: 0",
                "  size-x: 128",
                "  size-y: 128",
                "  size-z: 128",
                "test:",
                "  center-x: 48",
                "  center-y: 96",
                "  center-z: 48",
                "policy:",
                "  mode: barrier-list",
                "  barrier-list: [STONE, GLASS]",
                "archive:",
                "  enabled: true",
                "  sbm-deflate: false",
                "  sbm-warm-load: true",
                "debug:",
                "  auto-audit: false",
                "  log-batches: false",
                "runtime:",
                "  queue-capacity: 256",
                "  coalesce-window-ms: 400",
                "  tick-interval: 3",
                "diagnostics:",
                "  track-player: Alice",
                "  track-log-every: 10",
                "  track-slow-sync-ms: 2.5",
                "  track-slow-engine-ms: 12.5",
                "regions:",
                "  mode: multi",
                "  size-x: 64",
                "  size-y: 64",
                "  size-z: 64",
                "  preload: true",
                "  preload-owners: [\"owner-1\"]",
                "  list:",
                "    - id: spawn",
                "      world: minecraft:overworld",
                "      origin-x: -32",
                "      origin-y: 0",
                "      origin-z: -32",
                "      size-x: 64",
                "      size-y: 64",
                "      size-z: 64",
                "      owner: \"owner-1\"",
                "      test-x: 0",
                "      test-y: 20",
                "      test-z: 0",
                "    - id: arena",
                "      world: minecraft:overworld",
                "      origin-x: 128",
                "      origin-y: 0",
                "      origin-z: 128",
                "      size-x: 32",
                "      size-y: 32",
                "      size-z: 32",
                ""));

        SpongeRegionsConfig c = SpongeRegionsConfig.load(tmp, new Properties());

        assertEquals("en", c.language);
        assertTrue(c.multiRegion());
        assertEquals("multi", c.regionMode);
        assertEquals(2, c.effectiveRegions().size());
        assertEquals("barrier-list", c.policyMode);
        assertTrue(c.regionPreload);
        assertEquals(List.of("owner-1"), c.preloadOwners);
        assertEquals(3, c.tickInterval);

        List<RegionSpec> specs = c.toRegionSpecs();
        assertEquals(2, specs.size());
        RegionSpec spawn = specs.get(0);
        assertEquals("spawn", spawn.id());
        assertEquals(-32, spawn.originX());
        assertEquals(0, spawn.originY());
        assertEquals(-32, spawn.originZ());
        assertEquals(64, spawn.sizeX());
        assertEquals("owner-1", spawn.owner());
        // Explicit per-region test centre.
        assertEquals(0, spawn.testX());
        assertEquals(20, spawn.testY());
        assertEquals(0, spawn.testZ());
        RegionSpec arena = specs.get(1);
        assertEquals("arena", arena.id());
        assertEquals(128, arena.originX());
        assertEquals(32, arena.sizeX());
        // No explicit test centre and the global one (48,96,48) is outside -> region centre.
        assertEquals(128 + 16, arena.testX());
        assertEquals(16, arena.testY());
        assertEquals(128 + 16, arena.testZ());

        // Barrier list is sorted by Paper-style name in the policy identity.
        assertEquals("barrier-list-v1[GLASS,STONE]", c.policy().policyVersion());

        PlatformServiceConfig sc = c.toServiceConfig(tmp, null);
        assertEquals("en", sc.language());
        assertEquals(256, sc.queueCapacity());
        assertEquals(400, sc.coalesceWindowMs());
        assertFalse(sc.sbmDeflate());
        assertFalse(sc.autoAudit());
        assertFalse(sc.logBatches());
        assertTrue(sc.preload());
        assertEquals(List.of("owner-1"), sc.preloadOwners());
        assertEquals("Alice", sc.trackPlayer());
        assertEquals(10, sc.trackLogEvery());
        assertEquals(2.5, sc.trackSlowSyncMs());
        assertEquals(12.5, sc.trackSlowEngineMs());

        // tracker mirrors the config values
        var perf = new dev.starbeam.platform.perf.PlatformPerfTracker(sc);
        try {
            assertEquals("Alice", perf.target());
        } finally {
            perf.shutdown();
        }
    }

    @Test
    void passableListWithExtrasUsesPaperPolicyIdentity() throws IOException {
        write("config.yml", String.join("\n",
                "policy:",
                "  mode: passable-list",
                "  extra-passable: [WATER, LAVA, minecraft:iron_block]",
                ""));
        SpongeRegionsConfig c = SpongeRegionsConfig.load(tmp, new Properties());
        assertEquals("air-only-v1+IRON_BLOCK,LAVA,WATER", c.policy().policyVersion());
    }

    @Test
    void legacyStarbeamConfIsConvertedToSingleRegion() throws IOException {
        Path legacy = tmp.resolve("starbeam.conf");
        Files.writeString(legacy, String.join("\n",
                "world = minecraft:the_nether",
                "regionId = old-nether",
                "originX = -32",
                "originY = 40",
                "originZ = 96",
                "sizeX = 32",
                "sizeY = 32",
                "sizeZ = 32",
                "queueCapacity = 16",
                "tickInterval = 4",
                ""), StandardCharsets.UTF_8);

        SpongeRegionsConfig c = SpongeRegionsConfig.load(tmp, new Properties());

        assertTrue(c.legacyConverted);
        assertEquals(legacy, c.configFile);
        assertEquals("minecraft:the_nether", c.defaultWorld);
        assertEquals(-32, c.domainOriginX);
        assertEquals(40, c.domainOriginY);
        assertEquals(96, c.domainOriginZ);
        assertEquals(32, c.domainSizeX);
        assertEquals(32, c.domainSizeY);
        assertEquals(32, c.domainSizeZ);
        assertEquals(16, c.queueCapacity);
        assertEquals(4, c.tickInterval);
        // The first iteration treated water/lava as passable; converted configs keep that.
        assertEquals("air-only-v1+LAVA,WATER", c.policy().policyVersion());
        List<RegionSpec> specs = c.toRegionSpecs();
        assertEquals(1, specs.size());
        assertEquals("default", specs.get(0).id());
        assertEquals(-32, specs.get(0).originX());
        assertEquals(32, specs.get(0).sizeX());
        assertEquals(40 + 16, specs.get(0).testY());
    }

    @Test
    void systemPropertiesOverrideSingleRegionAndTickInterval() throws IOException {
        write("config.yml", String.join("\n",
                "domain:",
                "  world: minecraft:overworld",
                "  origin-x: 0",
                "  origin-y: 64",
                "  origin-z: 0",
                "  size-x: 128",
                "  size-y: 128",
                "  size-z: 128",
                "runtime:",
                "  tick-interval: 1",
                ""));
        Properties sys = new Properties();
        sys.setProperty("starbeam.world", "custom:sky");
        sys.setProperty("starbeam.origin", "10,20,30");
        sys.setProperty("starbeam.size", "32");
        sys.setProperty("starbeam.tickInterval", "5");

        SpongeRegionsConfig c = SpongeRegionsConfig.load(tmp, sys);

        assertEquals("custom:sky", c.defaultWorld);
        assertEquals(10, c.domainOriginX);
        assertEquals(20, c.domainOriginY);
        assertEquals(30, c.domainOriginZ);
        assertEquals(32, c.domainSizeX);
        assertEquals(32, c.domainSizeY);
        assertEquals(32, c.domainSizeZ);
        assertEquals(5, c.tickInterval);
        RegionSpec r = c.toRegionSpecs().get(0);
        assertEquals("custom:sky", r.world());
        assertEquals(10, r.originX());
        assertEquals(32, r.sizeX());
    }

    @Test
    void customConfigPathViaSystemProperty() {
        Path custom = tmp.resolve("elsewhere").resolve("my-starbeam.yml");
        Properties sys = new Properties();
        sys.setProperty("starbeam.config", custom.toString());
        sys.setProperty("starbeam.world", "minecraft:overworld");
        SpongeRegionsConfig c = SpongeRegionsConfig.load(tmp.resolve("unused"), sys);
        assertEquals(custom.toAbsolutePath().normalize(), c.configFile.toAbsolutePath().normalize());
        assertTrue(Files.isRegularFile(custom));
    }

    @Test
    void rejectsInvalidConfigurations() throws IOException {
        write("bad-policy.yml", "policy:\n  mode: magic\n");
        Properties sys = new Properties();
        sys.setProperty("starbeam.config", tmp.resolve("bad-policy.yml").toString());
        IllegalArgumentException e1 = assertThrows(IllegalArgumentException.class,
                () -> SpongeRegionsConfig.load(tmp, sys));
        assertTrue(e1.getMessage().contains("policy.mode"));

        write("dup.yml", String.join("\n",
                "regions:",
                "  mode: multi",
                "  list:",
                "    - id: same",
                "      origin-x: 0",
                "      size-x: 32",
                "      size-y: 32",
                "      size-z: 32",
                "    - id: same",
                "      origin-x: 64",
                "      size-x: 32",
                "      size-y: 32",
                "      size-z: 32",
                ""));
        sys.setProperty("starbeam.config", tmp.resolve("dup.yml").toString());
        SpongeRegionsConfig dup = SpongeRegionsConfig.load(tmp, sys);
        IllegalArgumentException e2 = assertThrows(IllegalArgumentException.class, dup::toRegionSpecs);
        assertTrue(e2.getMessage().contains("duplicate region id"), e2.getMessage());

        write("empty.yml", "regions:\n  mode: multi\n  list: []\n");
        sys.setProperty("starbeam.config", tmp.resolve("empty.yml").toString());
        SpongeRegionsConfig empty = SpongeRegionsConfig.load(tmp, sys);
        IllegalArgumentException e3 = assertThrows(IllegalArgumentException.class, empty::toRegionSpecs);
        assertTrue(e3.getMessage().contains("no regions"), e3.getMessage());

        write("bad-mode.yml", "regions:\n  mode: islands-plus\n");
        sys.setProperty("starbeam.config", tmp.resolve("bad-mode.yml").toString());
        assertThrows(IllegalArgumentException.class, () -> SpongeRegionsConfig.load(tmp, sys));
    }

    @Test
    void pageRoundMatchesSharedRegionSpecRules() {
        assertEquals(16, SpongeRegionsConfig.pageRound(1));
        assertEquals(16, SpongeRegionsConfig.pageRound(16));
        assertEquals(32, SpongeRegionsConfig.pageRound(17));
        assertEquals(128, SpongeRegionsConfig.pageRound(128));
        assertEquals(1024, SpongeRegionsConfig.pageRound(9999));
        assertEquals(SpongeRegionsConfig.pageRound(257), RegionSpec.pageRound(257));
    }
}
