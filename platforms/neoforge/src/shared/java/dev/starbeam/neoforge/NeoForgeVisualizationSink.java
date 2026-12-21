package dev.starbeam.neoforge;

import dev.starbeam.platform.audit.VisualizationData;
import dev.starbeam.platform.audit.VisualizationSink;
import dev.starbeam.platform.command.PlatformCommandSource;

import java.util.List;

/**
 * Particle sink for {@code /starbeam viz}: the shared service computes {@link VisualizationData}
 * (world-coordinate A cells and ghost-air cells); this sink sends one particle per cell through the
 * flavor's live world view ({@link NeoForgeParticles}). Rendering is best-effort; without a
 * particle-capable version the command still prints the visualization data text.
 */
public final class NeoForgeVisualizationSink implements VisualizationSink {
    private final NeoForgeService service;

    public NeoForgeVisualizationSink(NeoForgeService service) {
        this.service = service;
    }

    @Override
    public void show(PlatformCommandSource source, VisualizationData data) {
        if (data == null) {
            return;
        }
        try {
            int wantA = data.aCells() == null ? 0 : data.aCells().size();
            int wantG = data.ghosts() == null ? 0 : data.ghosts().size();
            int a = emit(data.aCells(), false);
            int g = emit(data.ghosts(), true);
            if (source != null) {
                if (a + g == 0 && wantA + wantG > 0) {
                    // e.g. 1.20.1: the world view has no particle mapping; the shared viz data text still lists cells.
                    source.sendMessage("viz particles: not supported on this Minecraft version; visualization data has aCells="
                            + wantA + " ghosts=" + wantG + " (text output above)");
                } else {
                    source.sendMessage("viz particles: aCells=" + a + " ghosts=" + g + " (markers sent to players in range)");
                }
            }
        } catch (Throwable t) {
            if (source != null) {
                source.sendMessage("viz particles failed (visualization data is still available in the command output): " + t);
            }
        }
    }

    private int emit(List<int[]> cells, boolean ghost) {
        if (cells == null || cells.isEmpty()) {
            return 0;
        }
        int sent = 0;
        for (int[] c : cells) {
            if (c != null && c.length >= 3 && service.particle(c[0], c[1], c[2], ghost)) {
                sent++;
            }
        }
        return sent;
    }
}
