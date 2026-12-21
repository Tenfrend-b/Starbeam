package dev.starbeam.platform.i18n;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Runtime localisation layer for the shared platform service layer. It is the loader-neutral port of
 * Paper's {@code Messages}: the same bundled presets ({@code en}, {@code zh-CN}, {@code zh-TW}) and
 * the same selection order:
 *
 * <ol>
 *   <li>environment variable {@code STARBEAM_LANG} (e.g. zh-CN / zh-TW / en)</li>
 *   <li>JVM property {@code -Dstarbeam.lang=...}</li>
 *   <li>the configured language ({@link dev.starbeam.platform.PlatformServiceConfig#language()})</li>
 * </ol>
 *
 * Bundled presets live on the classpath under {@code /lang/<code>.yml} and are copied to
 * {@code <dataDir>/lang/} on first start so admins can edit them; a file there overrides the bundled
 * preset. Missing keys fall back to English, then to the key name. Placeholders are {@code {0}},
 * {@code {1}}, ... (plain replacement, no printf escaping).
 *
 * <p>No YAML library is required: a small parser handles the flat {@code key: "value"} and
 * {@code key:\n  - "line"} subset used by the bundled language files.</p>
 */
public final class PlatformMessages {
    private static final String[] BUNDLED = {"en", "zh-CN", "zh-TW"};
    private static volatile PlatformMessages INSTANCE;

    private final String language;
    private final Map<String, String> primary;
    private final Map<String, String> english;

    private PlatformMessages(String language, Map<String, String> primary, Map<String, String> english) {
        this.language = language;
        this.primary = primary;
        this.english = english;
    }

    /**
     * Initialises the global messages instance. Safe to call again (e.g. on reload). Copies the
     * bundled presets into {@code <dataDir>/lang/} when they are missing so admins can edit them.
     *
     * @param requested language from config (may be null/blank -> zh-CN)
     * @param dataDir   adapter data/config directory (may be null -> bundled resources only)
     * @param logger    optional log sink for warnings/lifecycle
     */
    public static synchronized void init(String requested, Path dataDir, Consumer<String> logger) {
        String lang = resolveLanguage(requested);
        if (dataDir != null) {
            Path dir = dataDir.resolve("lang");
            for (String code : BUNDLED) {
                try {
                    Path target = dir.resolve(code + ".yml");
                    if (!Files.isRegularFile(target)) {
                        Files.createDirectories(dir);
                        String text = bundledText(code);
                        if (text != null && !text.isEmpty()) {
                            Files.writeString(target, text, StandardCharsets.UTF_8);
                        }
                    }
                } catch (Throwable t) {
                    if (logger != null) {
                        logger.accept("Could not prepare language override " + code + ": " + t);
                    }
                }
            }
        }
        Map<String, String> en = load("en", dataDir);
        Map<String, String> selected = lang.equals("en") ? en : load(lang, dataDir);
        if (selected.isEmpty()) {
            selected = en;
        }
        INSTANCE = new PlatformMessages(lang, selected, en);
        if (logger != null) {
            logger.accept("Language=" + lang + " (keys=" + selected.size()
                    + "; env STARBEAM_LANG overrides config 'language'; files: <dataDir>/lang/)");
        }
    }

    /** Resolves the effective language with Paper's precedence: env > JVM property > config. */
    public static String resolveLanguage(String configLanguage) {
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
        if (s.equals("zh") || s.equals("cn") || s.equals("zh-cn") || s.equals("zh-hans")
                || s.equals("zh-hans-cn")) {
            return "zh-CN";
        }
        if (s.equals("tw") || s.equals("hk") || s.equals("zh-tw") || s.equals("zh-hant")
                || s.equals("zh-hant-tw") || s.equals("zh-hk")) {
            return "zh-TW";
        }
        if (s.startsWith("en")) {
            return "en";
        }
        return "zh-CN";
    }

    private static PlatformMessages instance() {
        PlatformMessages m = INSTANCE;
        if (m == null) {
            synchronized (PlatformMessages.class) {
                m = INSTANCE;
                if (m == null) {
                    // Lazy fallback so diagnostics/early command calls still resolve bundled keys.
                    Map<String, String> en = load("en", null);
                    m = new PlatformMessages("en", en, en);
                    INSTANCE = m;
                }
            }
        }
        return m;
    }

    /** Translates a key with the current language (falls back to English, then the key). */
    public static String tr(String key, Object... args) {
        return instance().t(key, args);
    }

    /** Effective language code of the active messages instance (zh-CN | zh-TW | en). */
    public static String currentLanguage() {
        return instance().language;
    }

    /** Lines of a key whose value is a block list (items joined by newlines in the YAML). */
    public static List<String> lines(String key) {
        return instance().linesOf(key);
    }

    public String language() {
        return language;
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

    public List<String> linesOf(String key) {
        String s = t(key);
        List<String> out = new ArrayList<>();
        for (String line : s.split("\n", -1)) {
            if (!line.isBlank()) {
                out.add(line);
            }
        }
        return out;
    }

    private static Map<String, String> load(String code, Path dataDir) {
        Map<String, String> out = new LinkedHashMap<>();
        String bundled = bundledText(code);
        if (bundled != null) {
            parse(bundled, out);
        }
        if (dataDir != null) {
            Path override = dataDir.resolve("lang").resolve(code + ".yml");
            try {
                if (Files.isRegularFile(override)) {
                    parse(Files.readString(override, StandardCharsets.UTF_8), out);
                }
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    /**
     * Returns the bundled preset text for a language code. Classpath resources are tried first
     * (plain classpath/standalone/shaded jars); when a loader classloader does not expose
     * {@code /lang/*.yml} (Forge/NeoForge mod jars), the build-time embedded Base64 copy in
     * {@link PlatformBundledLang} is used instead, so keys always resolve and the files can still be
     * materialised under {@code <dataDir>/lang/} for admin overrides.
     */
    private static String bundledText(String code) {
        try (InputStream in = PlatformMessages.class.getResourceAsStream("/lang/" + code + ".yml")) {
            if (in != null) {
                String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                if (!text.isBlank()) {
                    return text;
                }
            }
        } catch (Throwable ignored) {
        }
        return PlatformBundledLang.text(code);
    }

    /**
     * Minimal parser for the bundled flat language files: {@code key: "value"} lines and
     * {@code key:} followed by {@code - "line"} items. Indentation is not semantically significant.
     */
    static void parse(String text, Map<String, String> out) {
        String lastListKey = null;
        for (String raw : text.split("\\R", -1)) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (line.startsWith("- ") || line.equals("-")) {
                if (lastListKey != null) {
                    String item = unquote(line.length() > 1 ? line.substring(1).strip() : "");
                    String prev = out.get(lastListKey);
                    out.put(lastListKey, prev == null || prev.isEmpty() ? item : prev + "\n" + item);
                }
                continue;
            }
            int colon = -1;
            boolean inQuote = false;
            char quote = 0;
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (inQuote) {
                    if (c == '\\') {
                        i++;
                    } else if (c == quote) {
                        inQuote = false;
                    }
                } else if (c == '"' || c == '\'') {
                    inQuote = true;
                    quote = c;
                } else if (c == ':') {
                    colon = i;
                    break;
                }
            }
            if (colon <= 0) {
                continue;
            }
            String key = line.substring(0, colon).strip();
            String value = line.substring(colon + 1).strip();
            if (value.isEmpty()) {
                lastListKey = key;
                out.putIfAbsent(key, "");
            } else {
                lastListKey = null;
                out.put(key, unquote(value));
            }
        }
    }

    private static String unquote(String s) {
        if (s.length() >= 2) {
            char first = s.charAt(0);
            char last = s.charAt(s.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                String body = s.substring(1, s.length() - 1);
                if (first == '\'') {
                    return body.replace("''", "'");
                }
                StringBuilder sb = new StringBuilder(body.length());
                for (int i = 0; i < body.length(); i++) {
                    char c = body.charAt(i);
                    if (c == '\\' && i + 1 < body.length()) {
                        char n = body.charAt(++i);
                        switch (n) {
                            case 'n' -> sb.append('\n');
                            case 't' -> sb.append('\t');
                            case 'r' -> sb.append('\r');
                            case '"' -> sb.append('"');
                            case '\\' -> sb.append('\\');
                            default -> sb.append(n);
                        }
                    } else {
                        sb.append(c);
                    }
                }
                return sb.toString();
            }
        }
        return s;
    }
}
