package dev.starbeam.paper.compat;

import org.bukkit.Particle;

import java.lang.reflect.Field;

/**
 * Cross-version particle constant lookup.
 *
 * <p>Minecraft 1.20.5 renamed the red dust particle from {@code REDSTONE} to {@code DUST} (Spigot
 * 1.20.6/26.x no longer expose the old constant). The plugin source is shared by every matrix
 * target, so the constant is resolved reflectively at runtime: {@code DUST} when present,
 * otherwise {@code REDSTONE}. {@code Particle.DustOptions} itself is unchanged.</p>
 */
public final class ParticleCompat {
    private static final Particle RED_DUST = resolveRedDust();

    private ParticleCompat() {
    }

    /** Red dust particle ({@code DUST} on 1.20.6+/26.x, {@code REDSTONE} on 1.20.1/1.20.4), or null. */
    public static Particle redDust() {
        return RED_DUST;
    }

    private static Particle resolveRedDust() {
        for (String name : new String[]{"DUST", "REDSTONE"}) {
            try {
                Field field = Particle.class.getField(name);
                Object value = field.get(null);
                if (value instanceof Particle particle) {
                    return particle;
                }
            } catch (Throwable ignored) {
                // Constant not present on this API line; try the next name.
            }
        }
        return null;
    }
}
