package dev.starbeam.fabric;

import dev.starbeam.platform.audit.VisualizationData;
import dev.starbeam.platform.audit.VisualizationSink;
import dev.starbeam.platform.command.PlatformCommandSource;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Fabric renderer for {@code /starbeam viz}: turns the shared {@link VisualizationData} (world
 * coordinates of A cells and, in ghost mode, enclosed non-A air) into server-side particles.
 *
 * <p>No client mod is required: particles are sent by {@link ServerLevel#sendParticles} to
 * players near the points. A cells are shown as white {@code END_ROD} points; ghosts as red
 * {@code FLAME} points. The point list can be large (up to {@link VisualizationData#MAX_POINTS}),
 * so each refresh draws a rotating sample (400 A + 160 ghost points per refresh, one refresh every
 * 10 ticks) until {@link VisualizationData#endAtMillis()}; the full data set is still printed by
 * the command. {@link #stop(PlatformCommandSource)} (the {@code viz stop} command) or the deadline
 * ends a visualization.
 *
 * <p>All calls happen on the server thread (command execution and END_SERVER_TICK).
 */
final class FabricVisualizationSink implements VisualizationSink {
    private static final int REFRESH_EVERY_TICKS = 10;
    private static final int A_BUDGET = 400;
    private static final int GHOST_BUDGET = 160;

    private final StarbeamFabric.Session session;
    private final List<Active> active = new ArrayList<>();
    private long ticks;
    private long refreshes;
    private long pointsSent;

    FabricVisualizationSink(StarbeamFabric.Session session) {
        this.session = session;
    }

    private static final class Active {
        final String owner;
        final String world;
        final VisualizationData data;
        int cursor;

        Active(String owner, String world, VisualizationData data) {
            this.owner = owner;
            this.world = world;
            this.data = data;
        }
    }

    @Override
    public void show(PlatformCommandSource source, VisualizationData data) {
        if (source == null || data == null) {
            return;
        }
        String world = source.worldName();
        if (world == null || world.isBlank()) {
            world = StarbeamFabric.primaryWorld();
        }
        Active a = new Active(source.name(), world, data);
        synchronized (active) {
            active.removeIf(x -> x.owner.equals(a.owner));
            active.add(a);
        }
        render(a);
    }

    @Override
    public void stop(PlatformCommandSource source) {
        synchronized (active) {
            if (source == null) {
                active.clear();
            } else {
                active.removeIf(x -> x.owner.equals(source.name()));
            }
        }
    }

    /** Called from END_SERVER_TICK; refreshes the active point clouds and drops expired ones. */
    void tick() {
        ticks++;
        boolean hasWork;
        synchronized (active) {
            hasWork = !active.isEmpty();
        }
        if (!hasWork) {
            return;
        }
        long now = System.currentTimeMillis();
        List<Active> snapshot;
        synchronized (active) {
            Iterator<Active> it = active.iterator();
            while (it.hasNext()) {
                Active a = it.next();
                if (now > a.data.endAtMillis()) {
                    it.remove();
                }
            }
            snapshot = new ArrayList<>(active);
        }
        if (ticks % REFRESH_EVERY_TICKS != 0) {
            return;
        }
        refreshes++;
        for (Active a : snapshot) {
            render(a);
        }
    }

    private void render(Active a) {
        ServerLevel level = StarbeamFabric.levelFor(a.world);
        if (level == null) {
            return;
        }
        List<int[]> cells = a.data.aCells();
        draw(level, cells, a, A_BUDGET, ParticleTypes.END_ROD);
        List<int[]> ghosts = a.data.ghosts();
        if (!ghosts.isEmpty()) {
            draw(level, ghosts, a, GHOST_BUDGET, ParticleTypes.FLAME);
        }
    }

    private void draw(ServerLevel level, List<int[]> points, Active a, int budget, ParticleOptions particle) {
        int n = points.size();
        if (n == 0 || budget <= 0) {
            return;
        }
        int count = Math.min(budget, n);
        int start = (int) ((long) a.cursor++ * count % n);
        for (int i = 0; i < count; i++) {
            int[] c = points.get((start + i) % n);
            level.sendParticles(particle, c[0] + 0.5D, c[1] + 0.5D, c[2] + 0.5D, 1, 0.0D, 0.0D, 0.0D, 0.0D);
            pointsSent++;
        }
    }

    long refreshes() {
        return refreshes;
    }

    long pointsSent() {
        return pointsSent;
    }
}
