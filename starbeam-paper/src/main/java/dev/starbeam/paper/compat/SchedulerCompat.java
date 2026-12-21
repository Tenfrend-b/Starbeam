package dev.starbeam.paper.compat;

import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.Chunk;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Scheduler abstraction for the whole Bukkit family: Paper, Spigot, Bukkit/CraftBukkit, Purpur
 * and Folia.
 *
 * <p>On Paper, Spigot, Bukkit/CraftBukkit and Purpur this delegates to the ordinary
 * {@link BukkitScheduler} ({@code runTask}, {@code runTaskLater}, {@code runTaskTimer},
 * {@code runTaskAsynchronously}) - exactly the 1.20.1 baseline behaviour. On Folia it uses the
 * Folia region schedulers <em>only through reflection</em>, so the same compiled jar never links a
 * Paper/Folia-only class:</p>
 *
 * <ul>
 *   <li>{@link #run} - {@code GlobalRegionScheduler.run(plugin, consumer)} (next tick);</li>
 *   <li>{@link #runLater} - {@code GlobalRegionScheduler.runDelayed(plugin, consumer, ticks)};</li>
 *   <li>{@link #runTimer} - {@code GlobalRegionScheduler.runAtFixedRate(plugin, consumer, delay, period)};</li>
 *   <li>{@link #runAsync} - {@code AsyncScheduler.runNow(plugin, consumer)}.</li>
 * </ul>
 *
 * <p>All Folia control-flow tasks are scheduled on the <b>global region</b> thread: the single
 * state machine owned by the plugin (event-bridge inbox/flush/retry loop, delayed init, commands,
 * visualizer timer). Async diagnostics use the async pool. Every <b>world read/write</b> is routed
 * to the region thread owning the target chunk through {@link #callAtRegionAsync}/{@link #runAtRegion}
 * (RegionScheduler + getChunkAtAsync, all reflective): baseline scan, event-driven diff, block
 * edits, glass audit, archive B-material reads and per-player particles all execute on the owning
 * region thread. Folia commands hop from a player's region thread to the global thread (see
 * {@link #isGlobalTickThread()}); event listeners only append to a lock-free inbox. The Folia
 * 1.20.1 runtime smoke covers selftest, build/at, auditdeep, region-thread event sync, archive save
 * and graceful stop. A scheduling probe failure is logged and never fails plugin enable.</p>
 *
 * <p><b>Folia detection.</b> Paper 1.20.1 already ships the Folia <em>scheduler API</em> as a
 * compatibility shim ({@code io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler},
 * {@code RegionScheduler}, {@code AsyncScheduler}, {@code FoliaGlobalRegionScheduler},
 * {@code FallbackRegionScheduler}) and exposes {@code Server#getGlobalRegionScheduler()}. Merely
 * seeing those classes or methods is therefore <b>not</b> a Folia signal and must not switch Paper
 * away from {@link BukkitScheduler}. Detection uses the Folia-only runtime marker
 * {@code io.papermc.paper.threadedregions.RegionizedServer}, the server class name containing
 * "folia" (and, as a safety net, the server name/version containing "Folia" - Folia reports e.g.
 * {@code git-Folia-17}) and the real region scheduler implementation class (Folia uses
 * {@code FoliaRegionScheduler}; Paper's shim uses {@code FallbackRegionScheduler}).</p>
 *
 * <p>Threading: the returned {@link TaskHandle} is an idempotent, best-effort cancel handle
 * (safe for the current task to cancel itself). The adapter is immutable after construction and
 * may be called from any thread; the Folia schedulers themselves are thread-safe.</p>
 */
public final class SchedulerCompat {
    /** Which scheduler backend is in use for this server. */
    public enum Platform {
        /** Paper, Spigot, Bukkit/CraftBukkit, Purpur: the classic BukkitScheduler. */
        BUKKIT,
        /** Folia (or a Folia fork): GlobalRegionScheduler + AsyncScheduler via reflection. */
        FOLIA
    }

    /** Opaque, best-effort cancellation handle for a scheduled task. */
    public interface TaskHandle {
        /** Cancels the task if it is still pending/running; never throws. Idempotent. */
        void cancel();
    }

    // Folia-only runtime marker. NOT present on Paper 1.20.1, which only bundles the scheduler API
    // shim (GlobalRegionScheduler & friends). This is the ecosystem-standard Folia probe.
    private static final String REGIONIZED_SERVER =
            "io.papermc.paper.threadedregions.RegionizedServer";
    private static final String GLOBAL_REGION_SCHEDULER =
            "io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler";
    private static final String ASYNC_SCHEDULER =
            "io.papermc.paper.threadedregions.scheduler.AsyncScheduler";
    private static final String SCHEDULED_TASK =
            "io.papermc.paper.threadedregions.scheduler.ScheduledTask";

    private final Plugin plugin;
    private final Platform platform;
    private final boolean foliaSchedulerApiPresent;

    // Reflective Folia handles; all null on the Bukkit backend.
    private final Object globalScheduler;
    private final Object asyncScheduler;
    private final Method globalRun;
    private final Method globalRunDelayed;
    private final Method globalRunAtFixedRate;
    private final Method asyncRunNow;
    private final Method scheduledTaskCancel;

    /**
     * Lazily resolved Folia region-thread handles. Kept out of the constructor so the basic
     * global/async reflection path can be exercised by unit-test fixtures without a full Folia
     * API on the test classpath.
     */
    private volatile RegionAccess regionAccess;

    private static final class RegionAccess {
        final Object regionScheduler;
        final Method regionRun;
        final Method worldGetChunkAtAsync;
        final Method isGlobalTickThread;

        RegionAccess(Object regionScheduler, Method regionRun, Method worldGetChunkAtAsync,
                     Method isGlobalTickThread) {
            this.regionScheduler = regionScheduler;
            this.regionRun = regionRun;
            this.worldGetChunkAtAsync = worldGetChunkAtAsync;
            this.isGlobalTickThread = isGlobalTickThread;
        }
    }

    /**
     * Creates the adapter for the running server. Never throws: if Folia is detected but its
     * scheduler API cannot be resolved, the failure is logged and the Bukkit scheduler is used as
     * a best-effort fallback so plugin enable is not aborted.
     */
    public static SchedulerCompat create(Plugin plugin) {
        return create(plugin, classLoader(plugin));
    }

    /** Package-private for tests: the class loader used for the Folia-only probes is injectable. */
    static SchedulerCompat create(Plugin plugin, ClassLoader loader) {
        Objects.requireNonNull(plugin, "plugin");
        Platform detected;
        try {
            detected = detectPlatform(plugin.getServer(), loader != null ? loader : classLoader(plugin));
        } catch (Throwable t) {
            warn(plugin, "Folia detection failed; using the Bukkit scheduler: " + t);
            detected = Platform.BUKKIT;
        }
        if (detected == Platform.FOLIA) {
            try {
                return new SchedulerCompat(plugin, Platform.FOLIA);
            } catch (Throwable t) {
            warn(plugin, "Folia was detected but its region schedulers could not be resolved; falling back "
                        + "to the Bukkit scheduler (world access will fail on Folia; check the Folia API): " + t);
            }
        }
        return new SchedulerCompat(plugin, Platform.BUKKIT);
    }

    /**
     * Package-private for unit tests: explicitly select the backend. For {@link Platform#FOLIA}
     * the reflection handles are resolved eagerly and an {@link IllegalStateException} is thrown
     * if the (real or fixture) Folia scheduler API is not usable.
     */
    SchedulerCompat(Plugin plugin, Platform platform) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.platform = Objects.requireNonNull(platform, "platform");
        ClassLoader loader = classLoader(plugin);
        this.foliaSchedulerApiPresent = classPresent(GLOBAL_REGION_SCHEDULER, loader)
                && classPresent(ASYNC_SCHEDULER, loader)
                && classPresent(SCHEDULED_TASK, loader);
        if (platform == Platform.BUKKIT) {
            this.globalScheduler = null;
            this.asyncScheduler = null;
            this.globalRun = null;
            this.globalRunDelayed = null;
            this.globalRunAtFixedRate = null;
            this.asyncRunNow = null;
            this.scheduledTaskCancel = null;
            return;
        }
        final Object global;
        final Object async;
        final Method run;
        final Method runDelayed;
        final Method runAtFixedRate;
        final Method asyncNow;
        final Method cancel;
        try {
            Server server = plugin.getServer();
            if (server == null) {
                throw new IllegalStateException("server unavailable");
            }
            Class<?> globalType = Class.forName(GLOBAL_REGION_SCHEDULER, false, loader);
            Class<?> asyncType = Class.forName(ASYNC_SCHEDULER, false, loader);
            Class<?> taskType = Class.forName(SCHEDULED_TASK, false, loader);
            global = serverAccessor(server, "getGlobalRegionScheduler");
            async = serverAccessor(server, "getAsyncScheduler");
            if (!globalType.isInstance(global)) {
                throw new IllegalStateException("unexpected global scheduler implementation: "
                        + global.getClass().getName());
            }
            if (!asyncType.isInstance(async)) {
                throw new IllegalStateException("unexpected async scheduler implementation: "
                        + async.getClass().getName());
            }
            run = globalType.getMethod("run", Plugin.class, Consumer.class);
            runDelayed = globalType.getMethod("runDelayed", Plugin.class, Consumer.class, long.class);
            runAtFixedRate = globalType.getMethod("runAtFixedRate", Plugin.class, Consumer.class,
                    long.class, long.class);
            asyncNow = asyncType.getMethod("runNow", Plugin.class, Consumer.class);
            cancel = taskType.getMethod("cancel");
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Folia scheduler API is not usable: " + e, e);
        }
        this.globalScheduler = global;
        this.asyncScheduler = async;
        this.globalRun = run;
        this.globalRunDelayed = runDelayed;
        this.globalRunAtFixedRate = runAtFixedRate;
        this.asyncRunNow = asyncNow;
        this.scheduledTaskCancel = cancel;
    }

    /**
     * Folia detection. Package-private for tests, which can supply a class loader that hides the
     * Folia-only marker.
     */
    static Platform detectPlatform(Server server, ClassLoader loader) {
        if (server == null) {
            return Platform.BUKKIT;
        }
        // Requested signal 1: the server implementation class name contains "folia".
        if (server.getClass().getName().toLowerCase(Locale.ROOT).contains("folia")) {
            return Platform.FOLIA;
        }
        // Safety net: Folia / Folia forks report a version such as "git-Folia-17".
        String identity = safe(server::getName) + " " + safe(server::getVersion) + " "
                + safe(server::getBukkitVersion);
        if (identity.toLowerCase(Locale.ROOT).contains("folia")) {
            return Platform.FOLIA;
        }
        ClassLoader cl = loader != null ? loader : SchedulerCompat.class.getClassLoader();
        // Requested signal 2 (made Folia-specific): the Folia-only regionized runtime marker.
        // Do NOT probe GlobalRegionScheduler/RegionScheduler/AsyncScheduler presence alone here:
        // Paper bundles those API interfaces and implements them with a main-thread shim.
        if (classPresent(REGIONIZED_SERVER, cl)) {
            return Platform.FOLIA;
        }
        // Last resort: the scheduler API is present AND the server returns the real regionized
        // implementation (FoliaRegionScheduler), not Paper's FallbackRegionScheduler.
        if (classPresent(GLOBAL_REGION_SCHEDULER, cl)) {
            try {
                Method accessor = server.getClass().getMethod("getRegionScheduler");
                Object regionScheduler = accessor.invoke(server);
                if (regionScheduler != null) {
                    String impl = regionScheduler.getClass().getName();
                    if (impl.contains("Folia") && !impl.contains("Fallback")) {
                        return Platform.FOLIA;
                    }
                }
            } catch (Throwable ignored) {
                // Not a Folia server (method absent on Spigot/Bukkit, or shim accessor failed).
            }
        }
        return Platform.BUKKIT;
    }

    public Platform platform() {
        return platform;
    }

    public boolean isFolia() {
        return platform == Platform.FOLIA;
    }

    /**
     * Whether the current thread is the Folia global tick thread (or, on the classic Bukkit
     * backend, the server main thread). Commands use this to hop from a player's region thread
     * onto the global thread on Folia. If the Folia-only probe is unavailable this conservatively
     * returns {@code true} so callers never re-dispatch in an endless loop.
     */
    public boolean isGlobalTickThread() {
        if (platform != Platform.FOLIA) {
            Server server = plugin.getServer();
            return server == null || server.isPrimaryThread();
        }
        try {
            Method probe = regionAccess().isGlobalTickThread;
            if (probe != null) {
                Object result = probe.invoke(null);
                if (result instanceof Boolean b) {
                    return b;
                }
            }
        } catch (Throwable ignored) {
            // Probe unavailable: be conservative so command dispatch cannot loop.
        }
        return true;
    }

    /** One-line diagnostics for the enable log (shows the chosen backend and shim detection). */
    public String describe() {
        if (platform == Platform.FOLIA) {
            return "FOLIA (GlobalRegionScheduler + RegionScheduler world I/O + AsyncScheduler via reflection)";
        }
        return "BUKKIT (BukkitScheduler)" + (foliaSchedulerApiPresent
                ? "; Folia scheduler API shim present on a non-Folia server (still using BukkitScheduler)"
                : "");
    }

    /** Next-tick task: Bukkit {@code runTask}; Folia {@code GlobalRegionScheduler.run}. */
    public TaskHandle run(Runnable task) {
        Objects.requireNonNull(task, "task");
        if (platform == Platform.FOLIA) {
            return invokeFolia(globalRun, globalScheduler, task);
        }
        return wrap(bukkitScheduler().runTask(plugin, task));
    }

    /**
     * Delayed task: Bukkit {@code runTaskLater(plugin, task, delayTicks)}; Folia
     * {@code GlobalRegionScheduler.runDelayed(plugin, consumer, delayTicks)}. A delayed retry is
     * never converted into a 0-delay/next-tick task (the flush policy relies on delayTicks >= 1).
     */
    public TaskHandle runLater(Runnable task, long delayTicks) {
        Objects.requireNonNull(task, "task");
        if (platform == Platform.FOLIA) {
            if (delayTicks < 1L) {
                throw new IllegalArgumentException("Folia runDelayed requires delayTicks >= 1, got " + delayTicks);
            }
            return invokeFolia(globalRunDelayed, globalScheduler, task, delayTicks);
        }
        return wrap(bukkitScheduler().runTaskLater(plugin, task, delayTicks));
    }

    /**
     * Repeating task: Bukkit {@code runTaskTimer(plugin, task, delayTicks, periodTicks)}; Folia
     * {@code GlobalRegionScheduler.runAtFixedRate(plugin, consumer, delayTicks, periodTicks)}.
     */
    public TaskHandle runTimer(Runnable task, long delayTicks, long periodTicks) {
        Objects.requireNonNull(task, "task");
        if (platform == Platform.FOLIA) {
            if (delayTicks < 1L || periodTicks < 1L) {
                throw new IllegalArgumentException("Folia runAtFixedRate requires delayTicks >= 1 and periodTicks >= 1, got "
                        + delayTicks + "/" + periodTicks);
            }
            return invokeFolia(globalRunAtFixedRate, globalScheduler, task, delayTicks, periodTicks);
        }
        return wrap(bukkitScheduler().runTaskTimer(plugin, task, delayTicks, periodTicks));
    }

    /**
     * Async task: Bukkit {@code runTaskAsynchronously}; Folia {@code AsyncScheduler.runNow}.
     * Used only for diagnostics/benchmarks and the async CoreProtect pre-log trigger; never for
     * world access.
     */
    public TaskHandle runAsync(Runnable task) {
        Objects.requireNonNull(task, "task");
        if (platform == Platform.FOLIA) {
            return invokeFolia(asyncRunNow, asyncScheduler, task);
        }
        return wrap(bukkitScheduler().runTaskAsynchronously(plugin, task));
    }

    // ------------------------------------------------------------------
    // Folia region-thread access (world reads/writes)
    // ------------------------------------------------------------------

    /**
     * Schedules a task on the region thread that owns the chunk containing (blockX, blockZ) on
     * Folia. The chunk is loaded asynchronously first (via {@code World#getChunkAtAsync}, a
     * Folia-only API resolved reflectively) because Folia's region scheduler only executes tasks
     * for chunks whose region is loaded/ticking. On Paper/Spigot/Bukkit/Purpur the callable runs
     * inline on the caller (main) thread. The returned future completes with the callable result
     * or exceptionally with its failure. Never call {@link CompletableFuture#get()} from a Folia
     * region thread that the task itself needs: caller-side blocking is intended for the global
     * thread / async diagnostics only.
     */
    public <T> CompletableFuture<T> callAtRegionAsync(World world, int blockX, int blockZ, java.util.concurrent.Callable<T> task) {
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(task, "task");
        CompletableFuture<T> result = new CompletableFuture<>();
        if (platform != Platform.FOLIA) {
            try {
                result.complete(task.call());
            } catch (Throwable t) {
                result.completeExceptionally(t);
            }
            return result;
        }
        final int chunkX = blockX >> 4;
        final int chunkZ = blockZ >> 4;
        try {
            CompletableFuture<?> loaded = loadChunkAsync(world, chunkX, chunkZ);
            loaded.whenComplete((chunk, error) -> {
                if (error != null) {
                    result.completeExceptionally(unwrap(error));
                    return;
                }
                try {
                    scheduleRegionTask(world, chunkX, chunkZ, () -> {
                        try {
                            result.complete(task.call());
                        } catch (Throwable t) {
                            result.completeExceptionally(t);
                        }
                    });
                } catch (Throwable t) {
                    result.completeExceptionally(t);
                }
            });
        } catch (Throwable t) {
            result.completeExceptionally(t);
        }
        return result;
    }

    /**
     * Blocking region-thread call for the global/async thread: {@link #callAtRegionAsync} awaited
     * with a 120 s safety timeout. On the classic Bukkit backend it simply runs the callable
     * inline (the caller is the main thread).
     */
    public <T> T callAtRegion(World world, int blockX, int blockZ, java.util.concurrent.Callable<T> task) {
        if (platform != Platform.FOLIA) {
            try {
                return task.call();
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException("world access failed: " + e, e);
            }
        }
        return await(callAtRegionAsync(world, blockX, blockZ, task), 120_000L, "region task");
    }

    /**
     * Fire-and-forget region task for an already-loaded location (e.g. an online player's
     * position). On the classic Bukkit backend it runs inline. Prefer this for particles/messages
     * whose chunk is guaranteed loaded; use {@link #callAtRegionAsync} when a chunk load is needed.
     */
    public void runAtRegion(World world, int blockX, int blockZ, Runnable task) {
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(task, "task");
        if (platform != Platform.FOLIA) {
            task.run();
            return;
        }
        scheduleRegionTask(world, blockX >> 4, blockZ >> 4, task);
    }

    /**
     * Shutdown-safe Folia read: awaits an async chunk load and runs the mapping function in the
     * load-completion callback. Folia completes that callback on the thread that loaded the chunk
     * (the owning region thread), so chunk/block reads are legal there. This path does NOT use the
     * plugin-gated region scheduler and therefore still works from {@code onDisable}, when the
     * plugin is already flagged disabled and {@code RegionScheduler.run} throws
     * {@code IllegalPluginAccessException}. On the classic Bukkit backend it runs inline.
     */
    public <T> T callAfterChunkLoad(World world, int blockX, int blockZ, Function<Chunk, T> task) {
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(task, "task");
        if (platform != Platform.FOLIA) {
            return task.apply(world.getChunkAt(blockX >> 4, blockZ >> 4));
        }
        return await(callAfterChunkLoadAsync(world, blockX, blockZ, task), 120_000L, "chunk-load callback");
    }

    /** Async variant of {@link #callAfterChunkLoad}: completes in the chunk-load callback. */
    public <T> CompletableFuture<T> callAfterChunkLoadAsync(World world, int blockX, int blockZ, Function<Chunk, T> task) {
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(task, "task");
        if (platform != Platform.FOLIA) {
            CompletableFuture<T> result = new CompletableFuture<>();
            try {
                result.complete(task.apply(world.getChunkAt(blockX >> 4, blockZ >> 4)));
            } catch (Throwable t) {
                result.completeExceptionally(t);
            }
            return result;
        }
        return loadChunkAsync(world, blockX >> 4, blockZ >> 4)
                .thenApply(chunk -> task.apply((Chunk) chunk));
    }

    /**
     * Awaits a region future from the global/async thread. Unwraps execution failures so callers
     * see the original exception type.
     */
    public static <T> T await(CompletableFuture<T> future, long timeoutMs, String what) {
        try {
            return future.get(Math.max(1L, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            if (cause instanceof Error err) {
                throw err;
            }
            throw new IllegalStateException(what + " failed: " + cause, cause);
        } catch (TimeoutException e) {
            throw new IllegalStateException(what + " timed out after " + timeoutMs
                    + " ms waiting for a Folia region thread (is the region loaded/ticking?)");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(what + " interrupted", e);
        }
    }

    /**
     * Loads a chunk on Folia without touching it from the caller thread (Folia-only
     * {@code World#getChunkAtAsync(int,int,boolean)}, resolved reflectively). On non-Folia it
     * returns an already-completed future for the synchronously loaded chunk.
     */
    private CompletableFuture<?> loadChunkAsync(World world, int chunkX, int chunkZ) {
        if (platform != Platform.FOLIA) {
            return CompletableFuture.completedFuture(world.getChunkAt(chunkX, chunkZ));
        }
        Method method = regionAccess().worldGetChunkAtAsync;
        if (method == null) {
            // Test fixture without the Folia chunk API: schedule directly and let the region
            // scheduler route the task.
            return CompletableFuture.completedFuture(null);
        }
        try {
            Object value = method.invoke(world, chunkX, chunkZ, Boolean.TRUE);
            if (value instanceof CompletableFuture<?> cf) {
                return cf;
            }
            return CompletableFuture.completedFuture(value);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException("Folia getChunkAtAsync failed for chunk " + chunkX + "," + chunkZ
                    + ": " + cause, cause);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Folia getChunkAtAsync invocation failed: " + e, e);
        }
    }

    private void scheduleRegionTask(World world, int chunkX, int chunkZ, Runnable task) {
        RegionAccess access = regionAccess();
        Consumer<Object> consumer = ignored -> task.run();
        try {
            access.regionRun.invoke(access.regionScheduler, plugin, world, chunkX, chunkZ, consumer);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            if (cause instanceof Error err) {
                throw err;
            }
            throw new IllegalStateException("Folia region scheduler rejected the task: " + cause, cause);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Folia region scheduler invocation failed: " + e, e);
        }
    }

    private RegionAccess regionAccess() {
        RegionAccess current = regionAccess;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (regionAccess != null) {
                return regionAccess;
            }
            if (platform != Platform.FOLIA) {
                throw new IllegalStateException("region access requested on non-Folia backend");
            }
            try {
                Server server = plugin.getServer();
                if (server == null) {
                    throw new IllegalStateException("server unavailable");
                }
                ClassLoader loader = classLoader(plugin);
                Class<?> regionType = Class.forName(
                        "io.papermc.paper.threadedregions.scheduler.RegionScheduler", false, loader);
                Object scheduler = serverAccessor(server, "getRegionScheduler");
                if (!regionType.isInstance(scheduler)) {
                    throw new IllegalStateException("unexpected region scheduler implementation: "
                            + scheduler.getClass().getName());
                }
                Method regionRun = regionType.getMethod("run", Plugin.class, World.class,
                        int.class, int.class, Consumer.class);
                Method chunkAsync = null;
                try {
                    chunkAsync = World.class.getMethod("getChunkAtAsync", int.class, int.class, boolean.class);
                } catch (NoSuchMethodException ignored) {
                    try {
                        chunkAsync = Class.forName("org.bukkit.World", false, loader)
                                .getMethod("getChunkAtAsync", int.class, int.class, boolean.class);
                    } catch (ReflectiveOperationException ignored2) {
                        // Fixture/older API without async chunk loading: schedule directly.
                    }
                }
                Method globalTick = null;
                try {
                    globalTick = Class.forName("org.bukkit.Bukkit", false, loader)
                            .getMethod("isGlobalTickThread");
                } catch (ReflectiveOperationException ignored) {
                    // Probe unavailable; isGlobalTickThread() then conservatively returns true.
                }
                regionAccess = new RegionAccess(scheduler, regionRun, chunkAsync, globalTick);
                return regionAccess;
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Folia region scheduler is not usable: " + e, e);
            }
        }
    }

    private static Throwable unwrap(Throwable error) {
        Throwable current = error;
        while ((current instanceof java.util.concurrent.CompletionException
                || current instanceof ExecutionException) && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private BukkitScheduler bukkitScheduler() {
        Server server = plugin.getServer();
        if (server == null) {
            throw new IllegalStateException("server unavailable");
        }
        return server.getScheduler();
    }

    private static TaskHandle wrap(BukkitTask task) {
        if (task == null) {
            return () -> {
            };
        }
        return () -> {
            try {
                task.cancel();
            } catch (Throwable ignored) {
                // Best-effort cancellation (e.g. plugin already disabled).
            }
        };
    }

    private TaskHandle invokeFolia(Method method, Object scheduler, Runnable task, long... trailing) {
        // Folia takes a Consumer<ScheduledTask>; the callback only needs to run our Runnable.
        Consumer<Object> consumer = ignored -> task.run();
        Object[] args = new Object[2 + trailing.length];
        args[0] = plugin;
        args[1] = consumer;
        for (int i = 0; i < trailing.length; i++) {
            args[2 + i] = trailing[i];
        }
        final Object scheduled;
        try {
            scheduled = method.invoke(scheduler, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            if (cause instanceof Error err) {
                throw err;
            }
            throw new IllegalStateException("Folia scheduler rejected the task: " + cause, cause);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Folia scheduler invocation failed: " + method, e);
        }
        if (scheduled == null) {
            return () -> {
            };
        }
        // ScheduledTask#cancel() returns ScheduledTask.CancelledState on Folia 1.20.1 and void on
        // some newer lines; invoking it reflectively and ignoring the return value covers both.
        final Method cancel = scheduledTaskCancel;
        return () -> {
            try {
                cancel.invoke(scheduled);
            } catch (Throwable ignored) {
                // Best-effort cancellation (task already finished, plugin disabled, ...).
            }
        };
    }

    private static Object serverAccessor(Server server, String name) throws ReflectiveOperationException {
        Method accessor;
        try {
            accessor = server.getClass().getMethod(name);
        } catch (NoSuchMethodException e) {
            accessor = Server.class.getMethod(name);
        }
        Object value = accessor.invoke(server);
        if (value == null) {
            throw new IllegalStateException(name + "() returned null");
        }
        return value;
    }

    private static ClassLoader classLoader(Plugin plugin) {
        ClassLoader loader = plugin.getClass().getClassLoader();
        return loader != null ? loader : SchedulerCompat.class.getClassLoader();
    }

    private static boolean classPresent(String className, ClassLoader loader) {
        try {
            Class.forName(className, false, loader);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String safe(Supplier<String> value) {
        try {
            String s = value.get();
            return s == null ? "" : s;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static void warn(Plugin plugin, String message) {
        try {
            plugin.getLogger().warning(message);
        } catch (Throwable ignored) {
            // No logger available (very early enable / test double): never fail plugin load.
        }
    }
}
