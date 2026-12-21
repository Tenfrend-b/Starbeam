package dev.starbeam.neoforge;

/**
 * Optional particle capability implemented by the NeoForge world views that can render
 * {@code /starbeam viz} output ({@code VisualizationSink}). Coordinates are overworld world
 * coordinates. Versions without a particle mapping simply do not implement this interface; the
 * {@code viz} command still returns the visualization data text.
 */
public interface NeoForgeParticles {
    /** Emits one marker particle at the centre of the block ({@code ghost=false}: A cell; true: ghost air). */
    void particleWorld(int wx, int wy, int wz, boolean ghost);
}
