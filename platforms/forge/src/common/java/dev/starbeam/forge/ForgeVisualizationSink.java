package dev.starbeam.forge;

import dev.starbeam.platform.audit.VisualizationData;
import dev.starbeam.platform.audit.VisualizationSink;
import dev.starbeam.platform.command.PlatformCommandSource;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.List;

/**
 * Forge particle renderer for the shared {@code /starbeam viz} data.
 *
 * <p>{@link VisualizationData} carries world-coordinate A cells ({@code aCells}) and, in ghost
 * mode, physically enclosed non-A air cells ({@code ghosts}). This sink refreshes them with
 * particles ten times per second until {@link VisualizationData#endAtMillis()}; A cells and ghosts
 * use distinct particle types. Points are sampled evenly when the list exceeds the per-refresh
 * budget so a 20k-point group does not stall the server thread. The actual particle constant and
 * {@code ServerLevel.sendParticles} signature are resolved reflectively in {@link ForgeParticles},
 * so the same sink compiles for SRG (1.20.1/1.20.4) and Mojang-name (1.20.6/26.x) runtimes.</p>
 */
public final class ForgeVisualizationSink implements VisualizationSink {

    private static final Logger LOGGER = LogManager.getLogger(StarbeamForge.MODID);
    private static final int REFRESH_EVERY_TICKS = 10;
    private static final int MAX_A_POINTS = 1200;
    private static final int MAX_GHOST_POINTS = 600;

    private final MinecraftServer server;
    private volatile VisualizationData data;
    private volatile PlatformCommandSource source;
    private int tickCounter;

    public ForgeVisualizationSink(MinecraftServer server) {
        this.server = server;
    }

    @Override
    public void show(PlatformCommandSource source, VisualizationData data) {
        this.source = source;
        this.data = data;
        this.tickCounter = 0;
        if (data != null) {
            LOGGER.info("Starbeam viz particles started: aCells={} ghosts={} radius={} seconds={} truncated={}",
                    data.aCells().size(), data.ghosts().size(), data.radius(), data.seconds(), data.truncated());
        }
    }

    @Override
    public void stop(PlatformCommandSource source) {
        this.data = null;
        this.source = null;
    }

    /** Called from the server tick (END phase) on the server thread. */
    void tick() {
        VisualizationData d = this.data;
        if (d == null) {
            return;
        }
        if (System.currentTimeMillis() > d.endAtMillis()) {
            this.data = null;
            LOGGER.info("Starbeam viz particles ended");
            return;
        }
        if ((++tickCounter % REFRESH_EVERY_TICKS) != 0) {
            return;
        }
        ServerLevel level;
        try {
            level = Compat.overworld(server);
        } catch (Throwable t) {
            return;
        }
        if (level == null) {
            return;
        }
        sendSampled(level, d.aCells(), MAX_A_POINTS, false);
        if (d.ghostsRequested()) {
            sendSampled(level, d.ghosts(), MAX_GHOST_POINTS, true);
        }
    }

    private static void sendSampled(ServerLevel level, List<int[]> points, int max, boolean ghost) {
        if (points == null || points.isEmpty()) {
            return;
        }
        int n = points.size();
        int step = Math.max(1, (n + max - 1) / max);
        for (int i = 0; i < n; i += step) {
            int[] p = points.get(i);
            if (p != null && p.length >= 3) {
                ForgeParticles.send(level, p[0] + 0.5, p[1] + 0.5, p[2] + 0.5, ghost);
            }
        }
    }
}
