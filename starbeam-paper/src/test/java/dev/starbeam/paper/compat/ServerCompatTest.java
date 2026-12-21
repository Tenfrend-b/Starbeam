package dev.starbeam.paper.compat;

import org.bukkit.Server;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Covers the reflective Paper/Folia {@code Server#isStopping()} probe (not in Spigot API). */
class ServerCompatTest {
    public interface StopAware {
        boolean isStopping();
    }

    private static Server server(boolean stoppingAware, boolean stopping) {
        Class<?>[] interfaces = stoppingAware
                ? new Class<?>[]{Server.class, StopAware.class}
                : new Class<?>[]{Server.class};
        return (Server) Proxy.newProxyInstance(ServerCompatTest.class.getClassLoader(), interfaces,
                (proxy, method, args) -> {
                    if ("isStopping".equals(method.getName())) {
                        return stopping;
                    }
                    switch (method.getName()) {
                        case "toString":
                            return "FakeServer";
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        default:
                            return null;
                    }
                });
    }

    @Test
    void usesPaperFoliaIsStoppingWhenPresent() {
        assertTrue(ServerCompat.isStopping(server(true, true)));
        assertFalse(ServerCompat.isStopping(server(true, false)));
    }

    @Test
    void spigotLikeServerWithoutIsStoppingIsTreatedAsNotStopping() {
        assertFalse(ServerCompat.isStopping(server(false, false)));
        assertTrue(ServerCompat.isStopping(null));
    }
}
