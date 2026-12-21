package dev.starbeam.sponge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.spongepowered.plugin.builtin.jvm.Plugin;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Validates the Sponge plugin descriptor (META-INF/sponge_plugins.json) against the entrypoint. */
class SpongePluginMetadataTest {
    @Test
    void descriptorNamesAnAnnotatedPublicEntrypointWithANoArgConstructor() throws Exception {
        ClassLoader cl = SpongePluginMetadataTest.class.getClassLoader();
        try (InputStream in = cl.getResourceAsStream("META-INF/sponge_plugins.json")) {
            assertNotNull(in, "META-INF/sponge_plugins.json must be packaged on the classpath");
            JsonObject root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();

            JsonObject loader = root.getAsJsonObject("loader");
            assertEquals("java_plain", loader.get("name").getAsString());
            assertEquals("1.0", loader.get("version").getAsString());
            assertEquals("MIT", root.get("license").getAsString());
            assertEquals("1.1", root.getAsJsonObject("global").get("version").getAsString());

            JsonArray plugins = root.getAsJsonArray("plugins");
            assertEquals(1, plugins.size(), "one plugin per jar");
            JsonObject plugin = plugins.get(0).getAsJsonObject();
            assertEquals("starbeam", plugin.get("id").getAsString());
            assertEquals("1.1", plugin.get("version").getAsString());
            String entrypoint = plugin.get("entrypoint").getAsString();
            assertEquals("dev.starbeam.sponge.StarbeamSpongePlugin", entrypoint);
            assertTrue(plugin.has("name") && plugin.has("description"));

            Class<?> main = Class.forName(entrypoint, false, cl);
            Plugin annotation = main.getAnnotation(Plugin.class);
            assertNotNull(annotation, "entrypoint must carry @org.spongepowered.plugin.builtin.jvm.Plugin");
            assertEquals("starbeam", annotation.value());
            assertTrue(Modifier.isPublic(main.getModifiers()));
            Constructor<?> ctor = main.getConstructor();
            assertTrue(Modifier.isPublic(ctor.getModifiers()));
        }
    }

    @Test
    void worldKeyParsingAcceptsNamespacedAndBareIds() {
        assertArrayEquals(new String[]{"minecraft", "overworld"}, StarbeamSpongePlugin.splitWorldKey("overworld"));
        assertArrayEquals(new String[]{"minecraft", "the_nether"},
                StarbeamSpongePlugin.splitWorldKey("minecraft:the_nether"));
        assertArrayEquals(new String[]{"custom", "sky_island"},
                StarbeamSpongePlugin.splitWorldKey("custom:sky_island"));
        assertArrayEquals(new String[]{"minecraft", "overworld"}, StarbeamSpongePlugin.splitWorldKey(null));
    }

    @Test
    void commandArgumentSplittingIsSharedServiceCompatible() {
        assertArrayEquals(new String[0], StarbeamCommand.split(null));
        assertArrayEquals(new String[0], StarbeamCommand.split("   "));
        assertArrayEquals(new String[]{"status"}, StarbeamCommand.split("  status  "));
        assertArrayEquals(new String[]{"region", "load", "arena"}, StarbeamCommand.split("region  load\tarena"));
        assertArrayEquals(new String[]{"at", "-4", "66", "12"}, StarbeamCommand.split("at -4 66 12"));

        // Completion-aware split keeps a trailing empty argument so argument-position completion works.
        assertArrayEquals(new String[0], StarbeamCommand.splitForCompletion(""));
        assertArrayEquals(new String[]{"sta"}, StarbeamCommand.splitForCompletion("sta"));
        assertArrayEquals(new String[]{"groups", ""}, StarbeamCommand.splitForCompletion("groups "));
        assertArrayEquals(new String[]{"region", "load", ""}, StarbeamCommand.splitForCompletion("region load "));
    }

    @Test
    void pluginConstructionAttachesStaticAccessorButApiIsEmptyBeforeStart() {
        StarbeamSpongePlugin plugin = new StarbeamSpongePlugin();
        // Before StartedEngineEvent there is no PlatformService: the accessor is empty, not stale.
        assertTrue(StarbeamSponge.api().isEmpty());
        assertTrue(StarbeamSponge.service().isEmpty());
        assertFalse(StarbeamSponge.isAvailable());
        assertThrows(IllegalStateException.class, StarbeamSponge::requireApi);
        assertEquals("minecraft:overworld", StarbeamSponge.defaultWorld());
        assertEquals(null, plugin.service());
        assertEquals(null, plugin.config());
    }
}
