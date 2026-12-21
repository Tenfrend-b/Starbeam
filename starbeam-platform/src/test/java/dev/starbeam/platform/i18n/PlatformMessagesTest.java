package dev.starbeam.platform.i18n;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Localisation: bundled presets resolve without raw keys (classpath resources and the embedded
 * fallback copy), language selection/normalisation, list values for help, and data-directory
 * overrides. The embedded fallback matters for loaders (Forge/NeoForge) whose classloader does not
 * expose {@code /lang/*.yml}; here we assert keys resolve and that the embedded constants parse to
 * the same keys as the bundled files.
 */
class PlatformMessagesTest {
    @Test
    void bundledPresetsResolveKeysForEveryLanguage(@TempDir Path dir) {
        List<String> log = new ArrayList<>();
        PlatformMessages.init("en", dir, log::add);
        assertEquals("en", PlatformMessages.normalize("en_US"));
        assertEquals("zh-CN", PlatformMessages.normalize("zh_CN"));
        assertEquals("zh-TW", PlatformMessages.normalize("zh-Hant"));
        assertEquals("zh-CN", PlatformMessages.normalize("fr"));

        // The effective language follows resolveLanguage (env STARBEAM_LANG > -Dstarbeam.lang > config).
        String effective = PlatformMessages.resolveLanguage("en");
        assertEquals(effective, PlatformMessages.currentLanguage());

        // Keys from bundled presets must never come back as raw keys.
        for (String key : List.of("cmd.audit.started", "cmd.audit", "cmd.auditdeep", "cmd.build.done",
                "cmd.status.last_build", "cmd.status.last_batch_v11", "cmd.oracle.status", "cmd.oracle.demo_on",
                "cmd.oracle.demo_off", "cmd.region.create.usage", "cmd.runtime.sync", "cmd.viz.data_only",
                "region.load.done", "region.create.failed", "cmd.no_permission", "cmd.edit.unsupported",
                "viz.start", "viz.stopped", "region.save.no_loaded")) {
            String value = PlatformMessages.tr(key);
            assertFalse(value.equals(key), "i18n key did not resolve: " + key);
            assertFalse(value.startsWith("cmd.") || value.startsWith("region.") || value.startsWith("viz."),
                    "i18n key leaked: " + key + " -> " + value);
        }
        String audit = PlatformMessages.tr("cmd.audit.started");
        assertEquals("audit started; the result will be sent and logged when it finishes", audit);
        assertTrue(PlatformMessages.tr("cmd.build.done", "room5", 1, 2, 3, "summary")
                .contains("build room5 at 1,2,3"));
        assertEquals("unknown block material: DIRT", PlatformMessages.tr("cmd.set.unknown_material", "DIRT"));

        // List values (help) are split into lines.
        List<String> help = PlatformMessages.lines("help.lines");
        assertTrue(help.size() >= 10, "help.lines count=" + help.size());
        assertTrue(help.get(0).contains("Starbeam commands"), help.get(0));
        assertTrue(String.join("\n", help).contains("/starbeam perf"));
        assertFalse(PlatformMessages.lines("no.such.key").isEmpty(), "unknown key resolves to the key itself");

        // Unknown keys fall back to the key name rather than throwing.
        assertEquals("no.such.key", PlatformMessages.tr("no.such.key"));
        // An unknown key has no placeholders, so extra args leave it unchanged (same as Paper).
        assertEquals("no.such.key", PlatformMessages.tr("no.such.key", 1, 2));

        // Language switch: zh-CN / zh-TW resolve the same keys with different text; English is the fallback.
        PlatformMessages.init("zh-CN", dir, log::add);
        String zhAudit = PlatformMessages.tr("cmd.audit.started");
        assertFalse(zhAudit.equals("cmd.audit.started"), "zh-CN key unresolved");
        assertNotEquals("audit started; the result will be sent and logged when it finishes", zhAudit);
        assertTrue(zhAudit.contains("审计"), "zh-CN text expected, got: " + zhAudit);
        PlatformMessages.init("zh-TW", dir, log::add);
        String twAudit = PlatformMessages.tr("cmd.audit.started");
        assertNotEquals("cmd.audit.started", twAudit);
        assertFalse(twAudit.equals(audit), "zh-TW differs from en");
        // A key missing in zh-TW but present in en still resolves through the English fallback
        // (platform-only keys were only added to en.yml).
        String fallback = PlatformMessages.tr("cmd.viz.data_only", 1, 2);
        assertFalse(fallback.equals("cmd.viz.data_only"), "fallback to English for platform-only key");
        assertTrue(fallback.contains("no particle sink"), fallback);

        // Presets were materialised under <dataDir>/lang for admin editing.
        assertTrue(Files.isRegularFile(dir.resolve("lang/en.yml")));
        assertTrue(Files.isRegularFile(dir.resolve("lang/zh-CN.yml")));
        assertTrue(Files.isRegularFile(dir.resolve("lang/zh-TW.yml")));
        assertTrue(log.stream().anyMatch(l -> l.contains("Language=")), log.toString());

        // A data-directory override wins over the bundled preset, and other keys still resolve.
        try {
            Files.writeString(dir.resolve("lang/en.yml"),
                    "# override\ncmd.break.done: \"CUSTOM {0},{1},{2} -> {3}\"\n", StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        PlatformMessages.init("en", dir, log::add);
        assertEquals("en", PlatformMessages.currentLanguage());
        assertEquals("CUSTOM 1,2,3 -> x", PlatformMessages.tr("cmd.break.done", 1, 2, 3, "x"));
        // Untouched keys still come from the bundled preset (not lost by the partial override).
        assertFalse(PlatformMessages.tr("cmd.audit.started").equals("cmd.audit.started"));
        assertTrue(PlatformMessages.lines("help.lines").size() >= 10);
    }

    @Test
    void embeddedBundledConstantsMatchClasspathPresets(@TempDir Path dir) {
        for (String code : new String[]{"en", "zh-CN", "zh-TW"}) {
            String embedded = PlatformBundledLang.text(code);
            assertTrue(embedded != null && embedded.length() > 1000, "embedded preset " + code);
            java.util.Map<String, String> parsed = new java.util.LinkedHashMap<>();
            PlatformMessages.parse(embedded, parsed);
            assertTrue(parsed.containsKey("help.lines"), code + " embedded parse has help.lines");
            assertTrue(parsed.containsKey("cmd.audit.started"), code + " embedded parse has cmd.audit.started");
            assertTrue(parsed.get("help.lines").contains("\n"), code + " help list items joined by newline");
            // The classpath resource and the embedded fallback must agree (same keys).
            try (java.io.InputStream in = PlatformMessages.class.getResourceAsStream("/lang/" + code + ".yml")) {
                assertTrue(in != null, "classpath resource /lang/" + code + ".yml");
                java.util.Map<String, String> fromResource = new java.util.LinkedHashMap<>();
                PlatformMessages.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8), fromResource);
                assertEquals(fromResource.keySet(), parsed.keySet(), code + " embedded/classpath key sets");
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
        }
        assertTrue(PlatformBundledLang.text("fr") == null);
    }

}
