package dev.starbeam.sponge;

import dev.starbeam.platform.PlatformService;
import dev.starbeam.platform.audit.VisualizationData;
import dev.starbeam.platform.audit.VisualizationSink;
import dev.starbeam.platform.command.PlatformCommandSource;
import org.spongepowered.api.ResourceKey;
import org.spongepowered.api.Server;
import org.spongepowered.api.effect.Viewer;
import org.spongepowered.api.effect.particle.ParticleEffect;
import org.spongepowered.api.effect.particle.ParticleTypes;
import org.spongepowered.api.scheduler.ScheduledTask;
import org.spongepowered.api.scheduler.Task;
import org.spongepowered.api.util.Ticks;
import org.spongepowered.api.world.server.ServerWorld;
import org.spongepowered.math.vector.Vector3d;
import org.spongepowered.plugin.PluginContainer;

import java.lang.reflect.Method;
import java.util.function.Supplier;

/**
 * Sponge particle implementation of platform-core's {@link VisualizationSink} for
 * {@code /starbeam viz}: white {@code END_ROD} at A-block centres and orange/red {@code FLAME} at
 * ghost-air cells (from the glass-house audit), refreshed every 3 seconds for the requested
 * duration. The pure data half (points, caps, duration) is produced by the shared runtime; this
 * class only draws.
 *
 * <p>SpongeAPI changed the {@code Viewer.spawnParticles} signature between API 11 and API 21
 * ({@code (effect, Vector3d, count)} vs {@code (effect, double, double, double)}), so the call is
 * resolved reflectively once. If neither method exists (unexpected API change) the sink falls back
 * to sending the shared runtime's coordinate lines to the command source, so the feature remains
 * usable as data even without particles.</p>
 *
 * <p>All rendering runs on the server thread from a synchronous scheduler task; the task cancels
 * itself after {@link VisualizationData#endAtMillis()} or on {@code viz stop}.</p>
 */
public final class SpongeVisualizationSink implements VisualizationSink {
    private static final int REFRESH_TICKS = 60; // 3 s at 20 TPS

    private final PlatformService service;
    private final PluginContainer container;
    private final Supplier<Server> serverSupplier;
    private final Object lock = new Object();
    private ScheduledTask task;
    private RenderJob job;

    private static final class RenderJob {
        final ServerWorld world;
        final VisualizationData data;
        final ParticleEffect aEffect;
        final ParticleEffect ghostEffect;
        final boolean api11;

        RenderJob(ServerWorld world, VisualizationData data, ParticleEffect aEffect, ParticleEffect ghostEffect,
                  boolean api11) {
            this.world = world;
            this.data = data;
            this.aEffect = aEffect;
            this.ghostEffect = ghostEffect;
            this.api11 = api11;
        }
    }

    public SpongeVisualizationSink(PlatformService service, PluginContainer container, Supplier<Server> serverSupplier) {
        this.service = service;
        this.container = container;
        this.serverSupplier = serverSupplier;
    }

    @Override
    public void show(PlatformCommandSource source, VisualizationData data) {
        if (data == null) {
            return;
        }
        Server server;
        ServerWorld world;
        try {
            server = serverSupplier.get();
            if (server == null) {
                throw new IllegalStateException("Sponge server is not available");
            }
            String worldName = source != null && source.worldName() != null && !source.worldName().isBlank()
                    ? source.worldName() : service.config().defaultWorld();
            world = resolveWorld(server, worldName);
            if (world == null) {
                throw new IllegalStateException("world not loaded: " + worldName);
            }
        } catch (Throwable t) {
            fallback(source, data, "particle visualization unavailable (" + t.getMessage() + ")");
            return;
        }
        Method spawn;
        try {
            spawn = resolveSpawnMethod();
        } catch (Throwable t) {
            fallback(source, data, "particle visualization unavailable (" + t.getMessage() + ")");
            return;
        }
        boolean api11 = spawn.getParameterCount() == 3;
        final ParticleEffect aEffect;
        final ParticleEffect ghostEffect;
        try {
            aEffect = ParticleEffect.builder().type(ParticleTypes.END_ROD).quantity(1).build();
            ghostEffect = ParticleEffect.builder().type(ParticleTypes.FLAME).quantity(1).build();
        } catch (Throwable t) {
            fallback(source, data, "particle effects unavailable (" + t.getMessage() + ")");
            return;
        }

        RenderJob newJob = new RenderJob(world, data, aEffect, ghostEffect, api11);
        synchronized (lock) {
            cancelLocked();
            job = newJob;
            task = server.scheduler().submit(Task.builder()
                    .plugin(container)
                    .interval(Ticks.of(REFRESH_TICKS))
                    .execute(t -> refresh(t, newJob, spawn))
                    .build());
        }
        // First frame immediately (the repeating task fires again in 3 s).
        render(newJob, spawn);
    }

    @Override
    public void stop(PlatformCommandSource source) {
        synchronized (lock) {
            cancelLocked();
        }
    }

    private void refresh(ScheduledTask self, RenderJob currentJob, Method spawn) {
        synchronized (lock) {
            if (job != currentJob || task != self) {
                self.cancel();
                return;
            }
            if (System.currentTimeMillis() >= currentJob.data.endAtMillis()) {
                cancelLocked();
                return;
            }
        }
        render(currentJob, spawn);
    }

    private void render(RenderJob j, Method spawn) {
        try {
            for (int[] p : j.data.aCells()) {
                emit(j, spawn, j.aEffect, p[0] + 0.5, p[1] + 0.5, p[2] + 0.5);
            }
            for (int[] p : j.data.ghosts()) {
                emit(j, spawn, j.ghostEffect, p[0] + 0.5, p[1] + 0.5, p[2] + 0.5);
            }
        } catch (Throwable t) {
            service.log("Starbeam viz: particle render failed: " + t);
        }
    }

    private void emit(RenderJob j, Method spawn, ParticleEffect effect, double x, double y, double z) {
        try {
            if (j.api11) {
                spawn.invoke(j.world, effect, new Vector3d(x, y, z), 1);
            } else {
                spawn.invoke(j.world, effect, x, y, z);
            }
        } catch (Throwable ignored) {
            // best effort per particle; never let a render error break the tick
        }
    }

    private void cancelLocked() {
        if (task != null) {
            try {
                task.cancel();
            } catch (Throwable ignored) {
            }
            task = null;
        }
        job = null;
    }

    private static ServerWorld resolveWorld(Server server, String worldName) {
        ResourceKey key = StarbeamSpongePlugin.worldKey(worldName);
        return server.worldManager().world(key).orElse(null);
    }

    private static Method resolveSpawnMethod() throws NoSuchMethodException {
        try {
            return Viewer.class.getMethod("spawnParticles", ParticleEffect.class, Vector3d.class, int.class);
        } catch (NoSuchMethodException ignored) {
            return Viewer.class.getMethod("spawnParticles", ParticleEffect.class, double.class, double.class, double.class);
        }
    }

    private void fallback(PlatformCommandSource source, VisualizationData data, String reason) {
        service.log("Starbeam viz: " + reason + "; falling back to coordinate data");
        if (source != null) {
            source.sendMessage("[Starbeam] " + reason + "; showing coordinate data instead:");
            for (String line : data.lines()) {
                source.sendMessage("[Starbeam] " + line);
            }
        }
    }
}
