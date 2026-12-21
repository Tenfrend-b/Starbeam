package dev.starbeam.platform.audit;

import java.util.List;

/**
 * Pure data for the admin group visualization ({@code /starbeam viz}), the loader-neutral half of
 * Paper's {@code GroupVisualizer}. A {@link VisualizationSink} (particles/renderer hook) turns these
 * world-coordinate points into whatever the platform draws; without a sink the command still
 * reports the data/statistics.
 *
 * <p>{@link #aCells()} are world coordinates {@code {x,y,z}} of A (star-closed air) cells within
 * {@code radius} of {@code (centerX, centerY, centerZ)} in loaded regions. {@link #ghosts()} are
 * physically enclosed non-A air cells (from {@link GlassHouseAudit}) when ghost mode was requested.
 * Lists are capped at {@link #MAX_POINTS}; {@link #truncated()} reports a cap hit.</p>
 */
public final class VisualizationData {
    public static final int MAX_POINTS = 20_000;
    private final int centerX;
    private final int centerY;
    private final int centerZ;
    private final int radius;
    private final int seconds;
    private final boolean ghostsRequested;
    private final List<int[]> aCells;
    private final List<int[]> ghosts;
    private final boolean truncated;
    private final long endAtMillis;
    private final List<String> lines;

    public VisualizationData(int centerX, int centerY, int centerZ, int radius, int seconds,
                             boolean ghostsRequested, List<int[]> aCells, List<int[]> ghosts,
                             boolean truncated, long endAtMillis, List<String> lines) {
        this.centerX = centerX;
        this.centerY = centerY;
        this.centerZ = centerZ;
        this.radius = radius;
        this.seconds = seconds;
        this.ghostsRequested = ghostsRequested;
        this.aCells = List.copyOf(aCells);
        this.ghosts = List.copyOf(ghosts);
        this.truncated = truncated;
        this.endAtMillis = endAtMillis;
        this.lines = List.copyOf(lines);
    }

    public int centerX() {
        return centerX;
    }

    public int centerY() {
        return centerY;
    }

    public int centerZ() {
        return centerZ;
    }

    public int radius() {
        return radius;
    }

    public int seconds() {
        return seconds;
    }

    public boolean ghostsRequested() {
        return ghostsRequested;
    }

    /** World coordinates {@code {x,y,z}} of A cells to render (white points). */
    public List<int[]> aCells() {
        return aCells;
    }

    /** World coordinates {@code {x,y,z}} of enclosed ghost air to render (red points), or empty. */
    public List<int[]> ghosts() {
        return ghosts;
    }

    public boolean truncated() {
        return truncated;
    }

    /** Wall-clock deadline (epoch millis) after which the renderer should stop refreshing. */
    public long endAtMillis() {
        return endAtMillis;
    }

    /** Human-readable summary/sample lines for adapters that render as text or log. */
    public List<String> lines() {
        return lines;
    }
}
