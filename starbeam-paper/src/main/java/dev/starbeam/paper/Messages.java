package dev.starbeam.paper;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Tiny runtime localization layer. Language is chosen by:
 *   1. environment variable STARBEAM_LANG (e.g. zh-CN / zh-TW / en)
 *   2. JVM property -Dstarbeam.lang=...
 *   3. config.yml top-level "language" (default zh-CN)
 * Bundled presets live in resources/lang/{zh-CN,zh-TW,en}.yml and are copied to
 * plugins/Starbeam/lang/ on first start so admins can edit them; missing keys fall back
 * to English, then to the key name. Placeholders are {0}, {1}, ... (no printf escaping).
 * Low-level debug/benchmark/self-test log text intentionally stays English; player- and
 * admin-facing prompts, help, command replies, visualizer and lifecycle messages are localised.
 */
public final class Messages {
    private static volatile Messages INSTANCE;
    private final JavaPlugin plugin;
    private final String language;
    private final Map<String, String> primary;
    private final Map<String, String> english;

    private Messages(JavaPlugin plugin, String language, Map<String, String> primary, Map<String, String> english) {
        this.plugin = plugin;
        this.language = language;
        this.primary = primary;
        this.english = english;
    }

    public static synchronized void init(JavaPlugin plugin, String requested) {
        String lang = normalize(requested);
        // Make every bundled preset available for editing under plugins/Starbeam/lang/.
        for (String code : new String[]{"zh-CN", "zh-TW", "en"}) {
            try {
                if (!new java.io.File(plugin.getDataFolder(), "lang/" + code + ".yml").isFile()) {
                    plugin.saveResource("lang/" + code + ".yml", false);
                }
            } catch (Throwable ignored) {
            }
        }
        Map<String, String> en = load(plugin, "en");
        Map<String, String> selected = lang.equals("en") ? en : load(plugin, lang);
        INSTANCE = new Messages(plugin, lang, selected, en);
        if (plugin != null) {
            plugin.getLogger().info("Language=" + lang + " (keys=" + selected.size()
                    + "; env STARBEAM_LANG overrides config 'language'; files: plugins/Starbeam/lang/)");
        }
    }

    public static String resolveLanguage(JavaPlugin plugin, String configLanguage) {
        String env = System.getenv("STARBEAM_LANG");
        if (env != null && !env.isBlank()) {
            return normalize(env);
        }
        String prop = System.getProperty("starbeam.lang");
        if (prop != null && !prop.isBlank()) {
            return normalize(prop);
        }
        return normalize(configLanguage);
    }

    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            return "zh-CN";
        }
        String s = raw.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        if (s.equals("zh") || s.equals("cn") || s.equals("zh-cn") || s.equals("zh-hans") || s.equals("zh-hans-cn")) {
            return "zh-CN";
        }
        if (s.equals("tw") || s.equals("hk") || s.equals("zh-tw") || s.equals("zh-hant") || s.equals("zh-hant-tw")
                || s.equals("zh-hk")) {
            return "zh-TW";
        }
        if (s.startsWith("en")) {
            return "en";
        }
        return "zh-CN";
    }

    public static Messages get() {
        Messages m = INSTANCE;
        if (m == null) {
            throw new IllegalStateException("Messages not initialised yet");
        }
        return m;
    }

    public static String tr(String key, Object... args) {
        Messages m = INSTANCE;
        if (m == null) {
            return key;
        }
        return m.t(key, args);
    }

    public String language() {
        return language;
    }

    private static Map<String, String> load(JavaPlugin plugin, String code) {
        Map<String, String> out = new LinkedHashMap<>();
        // First the bundled jar resource, then an optional editable override from the data folder.
        try (InputStream in = plugin.getResource("lang/" + code + ".yml")) {
            if (in != null) {
                try (Reader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                    flatten(YamlConfiguration.loadConfiguration(r), out);
                }
            }
        } catch (Throwable t) {
            if (plugin != null) {
                plugin.getLogger().warning("Could not load bundled language " + code + ": " + t);
            }
        }
        try {
            Path override = plugin.getDataFolder().toPath().resolve("lang").resolve(code + ".yml");
            if (Files.isRegularFile(override)) {
                flatten(YamlConfiguration.loadConfiguration(override.toFile()), out);
            }
        } catch (Throwable t) {
            if (plugin != null) {
                plugin.getLogger().warning("Could not load language override " + code + ": " + t);
            }
        }
        return out;
    }

    private static void flatten(YamlConfiguration cfg, Map<String, String> out) {
        for (String key : cfg.getKeys(true)) {
            Object v = cfg.get(key);
            if (v instanceof List<?> list) {
                List<String> lines = new ArrayList<>();
                for (Object o : list) {
                    lines.add(String.valueOf(o));
                }
                out.put(key, String.join("\n", lines));
            } else if (v instanceof String s) {
                out.put(key, s);
            }
        }
    }

    public String t(String key, Object... args) {
        String pattern = primary.get(key);
        if (pattern == null) {
            pattern = english.get(key);
        }
        if (pattern == null) {
            pattern = key;
        }
        for (int i = 0; i < args.length; i++) {
            pattern = pattern.replace("{" + i + "}", String.valueOf(args[i]));
        }
        return pattern;
    }

    /** A language entry may be a YAML list; it is stored joined by newlines and split here. */
    public List<String> lines(String key) {
        String s = t(key);
        List<String> out = new ArrayList<>();
        for (String line : s.split("\n", -1)) {
            if (!line.isBlank()) {
                out.add(line);
            }
        }
        return out;
    }
}
