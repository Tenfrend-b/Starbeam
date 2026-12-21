package dev.starbeam.paper.compat;

import org.bukkit.Server;

import java.lang.reflect.Method;

/**
 * Small reflection helpers for optional server APIs that are not part of the Bukkit/Spigot API.
 *
 * <p>Everything here compiles against Spigot API only; Paper/Folia-only methods are probed at
 * runtime and fall back to conservative Bukkit behaviour when absent.</p>
 */
public final class ServerCompat {
    private ServerCompat() {
    }

    /**
     * Whether the server is already stopping. Paper/Folia expose {@code Server#isStopping()},
     * which is not in the Spigot/Bukkit API; on Spigot/Bukkit this conservatively returns
     * {@code false} (the only callers invoke it from fatal, one-shot error paths).
     */
    public static boolean isStopping(Server server) {
        if (server == null) {
            return true;
        }
        try {
            Method method = server.getClass().getMethod("isStopping");
            Class<?> returnType = method.getReturnType();
            if (returnType == boolean.class || returnType == Boolean.class) {
                Object result = method.invoke(server);
                return Boolean.TRUE.equals(result);
            }
        } catch (Throwable ignored) {
            // Not a Paper/Folia server (or method inaccessible): treat as "not stopping".
        }
        return false;
    }
}
