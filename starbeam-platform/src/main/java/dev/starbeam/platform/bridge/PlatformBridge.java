package dev.starbeam.platform.bridge;

import dev.starbeam.platform.api.PlatformGroupInfo;
import dev.starbeam.platform.api.PlatformQueryResult;
import dev.starbeam.platform.api.StarbeamPlatformAPI;

import java.util.List;
import java.util.Locale;

/**
 * Transport-free text-protocol bridge for "bridge mods": mods/plugins that cannot compile against
 * {@code starbeam-platform} (for example a small scripting hook, a separate server-side mod, or a
 * cross-loader helper) send one newline-terminated command and receive one JSON line.
 *
 * <p>This class only translates text to {@link StarbeamPlatformAPI} calls; {@link BridgeServer} adds
 * the loopback TCP listener. The bridge is deliberately limited to notifications, queries and
 * diagnostics. Takeover-oracle registration, resync, rescan and lifecycle control are
 * <b>in-process only</b> and are never exposed over the bridge.</p>
 *
 * <h2>Protocol</h2>
 * Commands are case-insensitive, tokens separated by whitespace, one command per line:
 * <pre>
 *   ping
 *   help
 *   status
 *   stats
 *   groups
 *   query x y z
 *   notify x y z
 * </pre>
 * Coordinates are region-local (0..size-1), exactly like the Java API. Every response is one JSON
 * object on one line with an {@code "ok"} boolean and a {@code "type"} field; errors are
 * {@code {"ok":false,"error":"...","message":"..."}}. Notifications are coalesced by the host and
 * only become visible to queries after the adapter's next {@code PlatformHost.tick()} applies the
 * resulting batch; queries in between return {@code PENDING} (never a stale {@code SEALED}).
 */
public final class PlatformBridge {
    private static final String HELP_COMMANDS =
            "[\"ping\",\"help\",\"status\",\"stats\",\"groups\",\"query x y z\",\"notify x y z\"]";

    private final StarbeamPlatformAPI api;

    public PlatformBridge(StarbeamPlatformAPI api) {
        if (api == null) {
            throw new IllegalArgumentException("api");
        }
        this.api = api;
    }

    public StarbeamPlatformAPI api() {
        return api;
    }

    /**
     * Executes one protocol line and returns one JSON object (without a trailing newline). Never
     * throws for malformed input; errors are reported as {@code {"ok":false,...}}.
     */
    public String execute(String line) {
        try {
            if (line == null) {
                return error("EMPTY_COMMAND", null);
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                return error("EMPTY_COMMAND", null);
            }
            String[] tok = trimmed.split("\\s+");
            String cmd = tok[0].toLowerCase(Locale.ROOT);
            switch (cmd) {
                case "ping":
                    return "{\"ok\":true,\"type\":\"ping\"}";
                case "help":
                    return "{\"ok\":true,\"type\":\"help\",\"commands\":" + HELP_COMMANDS + "}";
                case "status":
                    return statusJson();
                case "stats":
                    return "{\"ok\":true,\"type\":\"stats\",\"stats\":" + str(api.stats()) + "}";
                case "groups":
                    return groupsJson();
                case "query":
                    if (tok.length != 4) {
                        return error("BAD_ARGS", "usage: query x y z");
                    }
                    return queryJson(parseInt(tok[1]), parseInt(tok[2]), parseInt(tok[3]));
                case "notify":
                    if (tok.length != 4) {
                        return error("BAD_ARGS", "usage: notify x y z");
                    }
                    return notifyJson(parseInt(tok[1]), parseInt(tok[2]), parseInt(tok[3]));
                default:
                    return "{\"ok\":false,\"error\":\"UNKNOWN_COMMAND\",\"message\":"
                            + str("unknown command: " + tok[0]) + ",\"commands\":" + HELP_COMMANDS + "}";
            }
        } catch (NumberFormatException e) {
            return "{\"ok\":false,\"error\":\"BAD_NUMBER\",\"message\":" + str(String.valueOf(e.getMessage())) + "}";
        } catch (Throwable t) {
            return "{\"ok\":false,\"error\":\"INTERNAL\",\"message\":" + str(String.valueOf(t)) + "}";
        }
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            throw new NumberFormatException("not an integer: " + s);
        }
    }

    private String statusJson() {
        return "{\"ok\":true,\"type\":\"status\",\"status\":" + str(api.status())
                + ",\"quiescent\":" + api.isQuiescent()
                + ",\"revision\":" + api.revision()
                + ",\"epoch\":" + api.epoch()
                + ",\"pending\":" + api.pendingCount()
                + ",\"region\":" + str(api.regionId())
                + ",\"world\":" + str(api.worldName())
                + ",\"domain\":[" + api.sizeX() + "," + api.sizeY() + "," + api.sizeZ() + "]}";
    }

    private String groupsJson() {
        List<PlatformGroupInfo> groups = api.groups();
        StringBuilder sb = new StringBuilder(128);
        sb.append("{\"ok\":true,\"type\":\"groups\",\"quiescent\":").append(api.isQuiescent())
                .append(",\"count\":").append(groups.size()).append(",\"groups\":[");
        for (int i = 0; i < groups.size(); i++) {
            PlatformGroupInfo g = groups.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"region\":").append(str(g.regionId()))
                    .append(",\"id\":").append(g.id())
                    .append(",\"size\":").append(g.size())
                    .append(",\"verdict\":").append(str(g.verdict().name()))
                    .append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    private String queryJson(int x, int y, int z) {
        PlatformQueryResult q = api.query(x, y, z);
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"ok\":true,\"type\":\"query\",\"x\":").append(x)
                .append(",\"y\":").append(y)
                .append(",\"z\":").append(z)
                .append(",\"verdict\":").append(str(q.verdict().name()))
                .append(",\"fresh\":").append(q.isFresh())
                .append(",\"reason\":").append(q.reason() == null ? "null" : str(q.reason()))
                .append(",\"revision\":").append(q.revision())
                .append(",\"epoch\":").append(q.epoch())
                .append(",\"observedRevision\":").append(q.observedRevision())
                .append(",\"requiredRevision\":").append(q.requiredRevision())
                .append(",\"groupId\":").append(q.groupId())
                .append(",\"groupSize\":").append(q.groupSize())
                .append(",\"a\":").append(q.a())
                .append(",\"barrier\":").append(q.barrier())
                .append(",\"columnHitMask\":").append(q.columnHitMask())
                .append(",\"allSixHit\":").append(q.allSixHit())
                .append(",\"groupsTouching\":[");
        int[] touch = q.groupsTouching();
        for (int i = 0; i < touch.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(touch[i]);
        }
        sb.append("]}");
        return sb.toString();
    }

    private String notifyJson(int x, int y, int z) {
        api.notifyBlockChanged(x, y, z);
        boolean inDomain = x >= 0 && y >= 0 && z >= 0 && x < api.sizeX() && y < api.sizeY() && z < api.sizeZ();
        return "{\"ok\":true,\"type\":\"notify\",\"x\":" + x + ",\"y\":" + y + ",\"z\":" + z
                + ",\"inDomain\":" + inDomain + ",\"status\":" + str(api.status())
                + ",\"pending\":" + api.pendingCount() + "}";
    }

    private static String error(String code, String message) {
        return "{\"ok\":false,\"error\":" + str(code) + ",\"message\":"
                + (message == null ? "null" : str(message)) + "}";
    }

    /** JSON string literal (quoted, escaped). */
    static String str(String s) {
        if (s == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(s.length() + 2);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }
}
