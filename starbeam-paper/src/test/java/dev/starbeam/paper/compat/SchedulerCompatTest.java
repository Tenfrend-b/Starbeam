package dev.starbeam.paper.compat;

import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.RegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the Bukkit/Folia scheduler abstraction without a running server or a Folia jar:
 *
 * <ul>
 *   <li>Paper-like server with the Folia scheduler <em>API shim</em> classes present (the test
 *       classpath contains the fixtures, as Paper 1.20.1 does) still selects BukkitScheduler;</li>
 *   <li>Bukkit task mapping, delays, periods, async mapping and cancellation;</li>
 *   <li>Folia reflection path: GlobalRegionScheduler.run/runDelayed/runAtFixedRate and
 *       AsyncScheduler.runNow, callback execution and ScheduledTask cancellation;</li>
 *   <li>detection via the Folia-only RegionizedServer marker, server name/version, and graceful
 *       fallback to Bukkit when Folia is detected but its scheduler accessors are missing.</li>
 * </ul>
 */
class SchedulerCompatTest {
    private static final String REGIONIZED_SERVER =
            "io.papermc.paper.threadedregions.RegionizedServer";

    /** Hides the Folia-only runtime marker to emulate Paper/Spigot/Purpur while keeping the API shim. */
    private static final class HiddenMarkerLoader extends ClassLoader {
        HiddenMarkerLoader() {
            super(SchedulerCompatTest.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (REGIONIZED_SERVER.equals(name)) {
                throw new ClassNotFoundException(name);
            }
            return super.loadClass(name, resolve);
        }
    }

    /** Extra accessors a Folia server exposes; a non-Folia fake simply does not implement this. */
    public interface FoliaAccess {
        GlobalRegionScheduler getGlobalRegionScheduler();

        AsyncScheduler getAsyncScheduler();

        RegionScheduler getRegionScheduler();
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0.0d;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }

    // ------------------------------------------------------------------ fakes

    private static final class FakeBukkitTask implements InvocationHandler {
        final AtomicBoolean cancelled = new AtomicBoolean();
        final BukkitTask proxy = (BukkitTask) Proxy.newProxyInstance(
                SchedulerCompatTest.class.getClassLoader(), new Class<?>[]{BukkitTask.class}, this);

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            switch (method.getName()) {
                case "cancel":
                    cancelled.set(true);
                    return null;
                case "isCancelled":
                    return cancelled.get();
                case "getTaskId":
                    return 7;
                case "isSync":
                    return true;
                case "toString":
                    return "FakeBukkitTask";
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                default:
                    return defaultValue(method.getReturnType());
            }
        }
    }

    private static final class FakeBukkitScheduler implements InvocationHandler {
        static final class Call {
            final String method;
            final Plugin plugin;
            final Runnable runnable;
            final long delay;
            final long period;
            final FakeBukkitTask task;

            Call(String method, Plugin plugin, Runnable runnable, long delay, long period, FakeBukkitTask task) {
                this.method = method;
                this.plugin = plugin;
                this.runnable = runnable;
                this.delay = delay;
                this.period = period;
                this.task = task;
            }
        }

        final List<Call> calls = new ArrayList<>();
        final List<FakeBukkitTask> tasks = new ArrayList<>();
        final BukkitScheduler proxy = (BukkitScheduler) Proxy.newProxyInstance(
                SchedulerCompatTest.class.getClassLoader(), new Class<?>[]{BukkitScheduler.class}, this);

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            switch (name) {
                case "runTask":
                case "runTaskLater":
                case "runTaskTimer":
                case "runTaskAsynchronously": {
                    if (args == null || args.length < 2 || !(args[1] instanceof Runnable)) {
                        throw new UnsupportedOperationException("unexpected scheduler overload: " + method);
                    }
                    Plugin plugin = (Plugin) args[0];
                    Runnable runnable = (Runnable) args[1];
                    long delay = args.length > 2 ? ((Number) args[2]).longValue() : -1L;
                    long period = args.length > 3 ? ((Number) args[3]).longValue() : -1L;
                    FakeBukkitTask task = new FakeBukkitTask();
                    calls.add(new Call(name, plugin, runnable, delay, period, task));
                    tasks.add(task);
                    return task.proxy;
                }
                case "toString":
                    return "FakeBukkitScheduler";
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                default:
                    return defaultValue(method.getReturnType());
            }
        }
    }

    private static final class FakeScheduledTask implements ScheduledTask {
        final AtomicBoolean cancelled = new AtomicBoolean();

        @Override
        public void cancel() {
            cancelled.set(true);
        }
    }

    private static final class FakeGlobalScheduler implements GlobalRegionScheduler {
        static final class Call {
            final String kind;
            final Plugin plugin;
            final Consumer<ScheduledTask> consumer;
            final FakeScheduledTask task = new FakeScheduledTask();
            final long delay;
            final long period;

            Call(String kind, Plugin plugin, Consumer<ScheduledTask> consumer, long delay, long period) {
                this.kind = kind;
                this.plugin = plugin;
                this.consumer = consumer;
                this.delay = delay;
                this.period = period;
            }

            void fire() {
                consumer.accept(task);
            }
        }

        final List<Call> calls = new ArrayList<>();
        final FakeRegionScheduler regionScheduler = new FakeRegionScheduler();

        @Override
        public void execute(Plugin plugin, Runnable run) {
            throw new UnsupportedOperationException("not used by Starbeam");
        }

        @Override
        public ScheduledTask run(Plugin plugin, Consumer<ScheduledTask> task) {
            Call call = new Call("run", plugin, task, -1L, -1L);
            calls.add(call);
            return call.task;
        }

        @Override
        public ScheduledTask runDelayed(Plugin plugin, Consumer<ScheduledTask> task, long delayTicks) {
            Call call = new Call("runDelayed", plugin, task, delayTicks, -1L);
            calls.add(call);
            return call.task;
        }

        @Override
        public ScheduledTask runAtFixedRate(Plugin plugin, Consumer<ScheduledTask> task,
                                           long initialDelayTicks, long periodTicks) {
            Call call = new Call("runAtFixedRate", plugin, task, initialDelayTicks, periodTicks);
            calls.add(call);
            return call.task;
        }

        @Override
        public void cancelTasks(Plugin plugin) {
            throw new UnsupportedOperationException("not used by Starbeam");
        }
    }

    private static final class FakeRegionScheduler implements RegionScheduler {
        static final class Call {
            final Plugin plugin;
            final World world;
            final int chunkX;
            final int chunkZ;
            final Consumer<ScheduledTask> consumer;
            final FakeScheduledTask task = new FakeScheduledTask();

            Call(Plugin plugin, World world, int chunkX, int chunkZ, Consumer<ScheduledTask> consumer) {
                this.plugin = plugin;
                this.world = world;
                this.chunkX = chunkX;
                this.chunkZ = chunkZ;
                this.consumer = consumer;
            }

            void fire() {
                consumer.accept(task);
            }
        }

        final List<Call> calls = new ArrayList<>();

        @Override
        public ScheduledTask run(Plugin plugin, World world, int chunkX, int chunkZ, Consumer<ScheduledTask> task) {
            Call call = new Call(plugin, world, chunkX, chunkZ, task);
            calls.add(call);
            return call.task;
        }
    }

    private static final class FakeAsyncScheduler implements AsyncScheduler {
        static final class Call {
            final Plugin plugin;
            final Consumer<ScheduledTask> consumer;
            final FakeScheduledTask task = new FakeScheduledTask();

            Call(Plugin plugin, Consumer<ScheduledTask> consumer) {
                this.plugin = plugin;
                this.consumer = consumer;
            }
        }

        final List<Call> calls = new ArrayList<>();

        @Override
        public ScheduledTask runNow(Plugin plugin, Consumer<ScheduledTask> task) {
            Call call = new Call(plugin, task);
            calls.add(call);
            return call.task;
        }
    }

    private static Server serverProxy(FakeBukkitScheduler bukkit, FakeGlobalScheduler global,
                                      FakeAsyncScheduler async, String name, String version,
                                      String bukkitVersion) {
        List<Class<?>> interfaces = new ArrayList<>();
        interfaces.add(Server.class);
        if (global != null) {
            interfaces.add(FoliaAccess.class);
        }
        InvocationHandler handler = (proxy, method, args) -> {
            switch (method.getName()) {
                case "getScheduler":
                    return bukkit == null ? null : bukkit.proxy;
                case "getGlobalRegionScheduler":
                    return global;
                case "getAsyncScheduler":
                    return async;
                case "getRegionScheduler":
                    return global == null ? null : global.regionScheduler;
                case "getName":
                    return name;
                case "getVersion":
                    return version;
                case "getBukkitVersion":
                    return bukkitVersion;
                case "toString":
                    return "FakeServer(" + name + ")";
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                default:
                    return defaultValue(method.getReturnType());
            }
        };
        return (Server) Proxy.newProxyInstance(SchedulerCompatTest.class.getClassLoader(),
                interfaces.toArray(new Class<?>[0]), handler);
    }

    private static Plugin pluginProxy(Server server) {
        Logger logger = Logger.getAnonymousLogger();
        logger.setLevel(Level.OFF);
        InvocationHandler handler = (proxy, method, args) -> {
            switch (method.getName()) {
                case "getServer":
                    return server;
                case "getLogger":
                    return logger;
                case "isEnabled":
                    return true;
                case "getName":
                    return "Starbeam";
                case "toString":
                    return "FakePlugin";
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                default:
                    return defaultValue(method.getReturnType());
            }
        };
        return (Plugin) Proxy.newProxyInstance(SchedulerCompatTest.class.getClassLoader(),
                new Class<?>[]{Plugin.class}, handler);
    }

    private static World worldProxy() {
        InvocationHandler handler = (proxy, method, args) -> {
            switch (method.getName()) {
                case "getName":
                    return "world";
                case "toString":
                    return "FakeWorld";
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                default:
                    return defaultValue(method.getReturnType());
            }
        };
        return (World) Proxy.newProxyInstance(SchedulerCompatTest.class.getClassLoader(),
                new Class<?>[]{World.class}, handler);
    }

    // ------------------------------------------------------------------ tests

    @Test
    void paperWithFoliaSchedulerApiShimStaysOnBukkitScheduler() throws Exception {
        // The test classpath itself carries the Folia scheduler API + RegionizedServer fixtures,
        // mirroring Paper 1.20.1 which bundles the scheduler API shim.
        assertTrue(Class.forName("io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler") != null);
        assertTrue(Class.forName(REGIONIZED_SERVER) != null);

        FakeBukkitScheduler bukkit = new FakeBukkitScheduler();
        Server paper = serverProxy(bukkit, null, null, "Paper", "git-Paper-196 (MC: 1.20.1)",
                "1.20.1-R0.1-SNAPSHOT");
        Plugin plugin = pluginProxy(paper);
        ClassLoader hidden = new HiddenMarkerLoader();
        assertEquals(SchedulerCompat.Platform.BUKKIT, SchedulerCompat.detectPlatform(paper, hidden));

        SchedulerCompat compat = SchedulerCompat.create(plugin, hidden);
        assertEquals(SchedulerCompat.Platform.BUKKIT, compat.platform());
        assertFalse(compat.isFolia());
        assertTrue(compat.describe().startsWith("BUKKIT"));
        // Presence of the Folia scheduler API classes is reported, but does not switch schedulers.
        assertTrue(compat.describe().contains("shim present"));

        AtomicInteger runs = new AtomicInteger();
        compat.run(runs::incrementAndGet);
        assertEquals(1, bukkit.calls.size());
        assertEquals("runTask", bukkit.calls.get(0).method);
        bukkit.calls.get(0).runnable.run();
        assertEquals(1, runs.get());
    }

    @Test
    void bukkitSchedulerMappingPreservesDelaysPeriodsAndCancellation() {
        FakeBukkitScheduler bukkit = new FakeBukkitScheduler();
        Server spigot = serverProxy(bukkit, null, null, "CraftBukkit", "git-Spigot-1 (MC: 1.20.1)",
                "1.20.1-R0.1-SNAPSHOT");
        Plugin plugin = pluginProxy(spigot);
        SchedulerCompat compat = SchedulerCompat.create(plugin, new HiddenMarkerLoader());
        assertEquals(SchedulerCompat.Platform.BUKKIT, compat.platform());

        AtomicInteger runs = new AtomicInteger();
        SchedulerCompat.TaskHandle immediate = compat.run(runs::incrementAndGet);
        SchedulerCompat.TaskHandle delayed = compat.runLater(runs::incrementAndGet, 3L);
        SchedulerCompat.TaskHandle timer = compat.runTimer(runs::incrementAndGet, 1L, 60L);
        SchedulerCompat.TaskHandle async = compat.runAsync(runs::incrementAndGet);

        assertEquals(4, bukkit.calls.size());
        FakeBukkitScheduler.Call c0 = bukkit.calls.get(0);
        FakeBukkitScheduler.Call c1 = bukkit.calls.get(1);
        FakeBukkitScheduler.Call c2 = bukkit.calls.get(2);
        FakeBukkitScheduler.Call c3 = bukkit.calls.get(3);
        assertEquals("runTask", c0.method);
        assertEquals("runTaskLater", c1.method);
        assertEquals(3L, c1.delay);
        assertEquals("runTaskTimer", c2.method);
        assertEquals(1L, c2.delay);
        assertEquals(60L, c2.period);
        assertEquals("runTaskAsynchronously", c3.method);
        assertSame(plugin, c0.plugin);
        assertSame(plugin, c1.plugin);
        assertSame(plugin, c2.plugin);
        assertSame(plugin, c3.plugin);

        for (FakeBukkitScheduler.Call call : bukkit.calls) {
            call.runnable.run();
        }
        assertEquals(4, runs.get());

        immediate.cancel();
        delayed.cancel();
        timer.cancel();
        async.cancel();
        for (FakeBukkitTask task : bukkit.tasks) {
            assertTrue(task.cancelled.get());
        }
        // Cancelling an already-cancelled handle again is harmless.
        assertDoesNotThrow(immediate::cancel);
    }

    @Test
    void foliaUsesGlobalRegionAndAsyncSchedulersThroughReflection() {
        FakeBukkitScheduler bukkit = new FakeBukkitScheduler();
        FakeGlobalScheduler global = new FakeGlobalScheduler();
        FakeAsyncScheduler async = new FakeAsyncScheduler();
        Server folia = serverProxy(bukkit, global, async, "Folia", "git-Folia-17", "1.20.1-R0.1-SNAPSHOT");
        Plugin plugin = pluginProxy(folia);
        assertEquals(SchedulerCompat.Platform.FOLIA,
                SchedulerCompat.detectPlatform(folia, SchedulerCompatTest.class.getClassLoader()));

        SchedulerCompat compat = SchedulerCompat.create(plugin);
        assertTrue(compat.isFolia());
        assertEquals(SchedulerCompat.Platform.FOLIA, compat.platform());
        assertTrue(compat.describe().startsWith("FOLIA"));

        AtomicInteger runs = new AtomicInteger();
        SchedulerCompat.TaskHandle immediate = compat.run(runs::incrementAndGet);
        SchedulerCompat.TaskHandle delayed = compat.runLater(runs::incrementAndGet, 3L);
        SchedulerCompat.TaskHandle timer = compat.runTimer(runs::incrementAndGet, 1L, 60L);
        SchedulerCompat.TaskHandle asyncHandle = compat.runAsync(runs::incrementAndGet);

        // On Folia the classic BukkitScheduler must never be touched.
        assertEquals(0, bukkit.calls.size());
        assertEquals(3, global.calls.size());
        FakeGlobalScheduler.Call c0 = global.calls.get(0);
        FakeGlobalScheduler.Call c1 = global.calls.get(1);
        FakeGlobalScheduler.Call c2 = global.calls.get(2);
        assertEquals("run", c0.kind);
        assertEquals("runDelayed", c1.kind);
        assertEquals(3L, c1.delay);
        assertEquals("runAtFixedRate", c2.kind);
        assertEquals(1L, c2.delay);
        assertEquals(60L, c2.period);
        assertSame(plugin, c0.plugin);
        assertSame(plugin, c1.plugin);
        assertSame(plugin, c2.plugin);
        assertEquals(1, async.calls.size());
        assertSame(plugin, async.calls.get(0).plugin);

        // The Consumer<ScheduledTask> callbacks run the wrapped Runnables.
        for (FakeGlobalScheduler.Call call : global.calls) {
            call.fire();
        }
        async.calls.get(0).consumer.accept(async.calls.get(0).task);
        assertEquals(4, runs.get());

        immediate.cancel();
        delayed.cancel();
        timer.cancel();
        asyncHandle.cancel();
        for (FakeGlobalScheduler.Call call : global.calls) {
            assertTrue(call.task.cancelled.get());
        }
        assertTrue(async.calls.get(0).task.cancelled.get());
        assertDoesNotThrow(delayed::cancel);

        // Folia's delayed/repeating schedulers reject 0-tick delays; the compat layer does too
        // rather than silently turning a delayed retry into a same-tick task.
        assertThrows(IllegalArgumentException.class, () -> compat.runLater(() -> {
        }, 0L));
        assertThrows(IllegalArgumentException.class, () -> compat.runTimer(() -> {
        }, 0L, 20L));
    }

    @Test
    void foliaIsDetectedFromServerNameOrVersionEvenWithoutRuntimeMarker() {
        ClassLoader hidden = new HiddenMarkerLoader();
        FakeBukkitScheduler bukkit = new FakeBukkitScheduler();
        Server byVersion = serverProxy(bukkit, null, null, "CraftServer", "git-Folia-17",
                "1.20.1-R0.1-SNAPSHOT");
        Server byName = serverProxy(bukkit, null, null, "Folia", "git-abc-1",
                "1.20.1-R0.1-SNAPSHOT");
        assertEquals(SchedulerCompat.Platform.FOLIA, SchedulerCompat.detectPlatform(byVersion, hidden));
        assertEquals(SchedulerCompat.Platform.FOLIA, SchedulerCompat.detectPlatform(byName, hidden));
    }

    @Test
    void foliaProbeFailureFallsBackToBukkitWithoutAbortingEnable() {
        // Detected as Folia (version string), but the server exposes no Folia scheduler accessors;
        // create() must log-and-fall-back rather than throw during plugin enable.
        FakeBukkitScheduler bukkit = new FakeBukkitScheduler();
        Server broken = serverProxy(bukkit, null, null, "FoliaLike", "git-Folia-17",
                "1.20.1-R0.1-SNAPSHOT");
        Plugin plugin = pluginProxy(broken);
        SchedulerCompat compat = assertDoesNotThrow(
                () -> SchedulerCompat.create(plugin, new HiddenMarkerLoader()));
        assertEquals(SchedulerCompat.Platform.BUKKIT, compat.platform());
        compat.run(() -> {
        });
        assertEquals(1, bukkit.calls.size());
        assertEquals("runTask", bukkit.calls.get(0).method);
    }

    @Test
    void foliaRegionSchedulingRoutesToOwningChunkThreadAndCompletesFuture() throws Exception {
        FakeBukkitScheduler bukkit = new FakeBukkitScheduler();
        FakeGlobalScheduler global = new FakeGlobalScheduler();
        FakeAsyncScheduler async = new FakeAsyncScheduler();
        Server folia = serverProxy(bukkit, global, async, "Folia", "git-Folia-17", "1.20.1-R0.1-SNAPSHOT");
        Plugin plugin = pluginProxy(folia);
        SchedulerCompat compat = SchedulerCompat.create(plugin);
        assertTrue(compat.isFolia());
        World world = worldProxy();

        // blockX=100 -> chunkX=6; blockZ=65 -> chunkZ=4 (arithmetic shift = floor division).
        java.util.concurrent.CompletableFuture<String> result =
                compat.callAtRegionAsync(world, 100, 65, () -> "read-ok");
        assertEquals(1, global.regionScheduler.calls.size());
        FakeRegionScheduler.Call first = global.regionScheduler.calls.get(0);
        assertEquals(6, first.chunkX);
        assertEquals(4, first.chunkZ);
        assertSame(plugin, first.plugin);
        assertSame(world, first.world);
        assertFalse(result.isDone());
        first.fire();
        assertEquals("read-ok", result.get(1, TimeUnit.SECONDS));

        // Negative world coordinates must floor toward -infinity for the chunk coordinate.
        java.util.concurrent.CompletableFuture<String> negative =
                compat.callAtRegionAsync(world, -1, -17, () -> "neg");
        FakeRegionScheduler.Call second = global.regionScheduler.calls.get(1);
        assertEquals(-1, second.chunkX);
        assertEquals(-2, second.chunkZ);
        second.fire();
        assertEquals("neg", negative.get(1, TimeUnit.SECONDS));

        // Fire-and-forget variant for an already-loaded player location.
        AtomicBoolean ran = new AtomicBoolean();
        compat.runAtRegion(world, 100, 80, () -> ran.set(true));
        assertEquals(3, global.regionScheduler.calls.size());
        FakeRegionScheduler.Call third = global.regionScheduler.calls.get(2);
        assertEquals(6, third.chunkX);
        assertEquals(5, third.chunkZ);
        assertFalse(ran.get());
        third.fire();
        assertTrue(ran.get());

        // A failing callable completes the future exceptionally with the original exception.
        java.util.concurrent.CompletableFuture<String> failed =
                compat.callAtRegionAsync(world, 100, 80, () -> {
                    throw new IllegalStateException("boom");
                });
        global.regionScheduler.calls.get(3).fire();
        java.util.concurrent.ExecutionException ex = assertThrows(java.util.concurrent.ExecutionException.class,
                () -> failed.get(1, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof IllegalStateException);
        assertEquals("boom", ex.getCause().getMessage());

        // BukkitScheduler is never touched on Folia.
        assertEquals(0, bukkit.calls.size());
    }
}
