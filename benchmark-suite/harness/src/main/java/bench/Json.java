package bench;

import java.util.Collection;
import java.util.Map;

/** Minimal pretty JSON writer for metadata exports (no external dependency). */
final class Json {
    private Json() {
    }

    static String esc(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    static String write(Object v, int indent) {
        return write(v, indent, 0);
    }

    private static String write(Object v, int step, int depth) {
        StringBuilder sb = new StringBuilder();
        if (v == null) {
            sb.append("null");
        } else if (v instanceof String s) {
            sb.append(esc(s));
        } else if (v instanceof Boolean || v instanceof Integer || v instanceof Long) {
            sb.append(v);
        } else if (v instanceof Double d) {
            if (d.isNaN() || d.isInfinite()) sb.append("null");
            else sb.append(String.format(java.util.Locale.ROOT, "%.6f", d));
        } else if (v instanceof Map<?, ?> m) {
            if (m.isEmpty()) {
                sb.append("{}");
            } else {
                sb.append("{\n");
                int i = 0;
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    pad(sb, step, depth + 1);
                    sb.append(esc(String.valueOf(e.getKey()))).append(": ");
                    sb.append(write(e.getValue(), step, depth + 1));
                    if (++i < m.size()) sb.append(',');
                    sb.append('\n');
                }
                pad(sb, step, depth);
                sb.append('}');
            }
        } else if (v instanceof Collection<?> c) {
            if (c.isEmpty()) {
                sb.append("[]");
            } else {
                boolean simple = true;
                for (Object o : c) {
                    if (o instanceof Map || o instanceof Collection) {
                        simple = false;
                        break;
                    }
                }
                if (simple) {
                    sb.append('[');
                    int i = 0;
                    for (Object o : c) {
                        if (i++ > 0) sb.append(", ");
                        sb.append(write(o, step, depth + 1));
                    }
                    sb.append(']');
                } else {
                    sb.append("[\n");
                    int i = 0;
                    for (Object o : c) {
                        pad(sb, step, depth + 1);
                        sb.append(write(o, step, depth + 1));
                        if (++i < c.size()) sb.append(',');
                        sb.append('\n');
                    }
                    pad(sb, step, depth);
                    sb.append(']');
                }
            }
        } else if (v instanceof int[] a) {
            sb.append('[');
            for (int i = 0; i < a.length; i++) {
                if (i > 0) sb.append(", ");
                sb.append(a[i]);
            }
            sb.append(']');
        } else {
            sb.append(esc(String.valueOf(v)));
        }
        return sb.toString();
    }

    private static void pad(StringBuilder sb, int step, int depth) {
        for (int i = 0; i < step * depth; i++) sb.append(' ');
    }
}
