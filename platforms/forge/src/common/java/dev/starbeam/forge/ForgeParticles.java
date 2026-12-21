package dev.starbeam.forge;

import net.minecraft.server.level.ServerLevel;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Reflection-only particle sender for the visualization sink. Minecraft renamed particle classes
 * and {@code ServerLevel.sendParticles} overloads changed signatures across 1.20.1 -&gt; 26.x, and
 * 1.20.1/1.20.4 run SRG-named. Looking the method up by parameter types and picking the first two
 * {@code ParticleOptions}-typed constants from {@code ParticleTypes} works unchanged on every
 * supported runtime and needs no version-specific compile-time symbols.
 */
final class ForgeParticles {

    private static volatile boolean initialised;
    private static volatile Method sendParticles;
    private static volatile Object particleA;
    private static volatile Object particleB;
    private static volatile boolean sendIsStaticVoid;

    private ForgeParticles() {
    }

    static void send(ServerLevel level, double x, double y, double z, boolean ghost) {
        if (level == null) {
            return;
        }
        if (!initialised) {
            init(level);
        }
        Method m = sendParticles;
        Object particle = ghost && particleB != null ? particleB : particleA;
        if (m == null || particle == null) {
            return;
        }
        try {
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length == 10) {
                m.invoke(level, particle, x, y, z, 1, 0.0, 0.0, 0.0, 0.0, false);
            } else {
                m.invoke(level, particle, x, y, z, 1, 0.0, 0.0, 0.0, 0.0);
            }
        } catch (Throwable ignored) {
            // particles are cosmetic; never let a particle failure affect the tick
        }
    }

    private static void init(ServerLevel level) {
        synchronized (ForgeParticles.class) {
            if (initialised) {
                return;
            }
            try {
                Class<?> particleTypes = Class.forName("net.minecraft.core.particles.ParticleTypes");
                Class<?> particleOptions = Class.forName("net.minecraft.core.particles.ParticleOptions");
                Object a = null;
                Object b = null;
                for (Field f : particleTypes.getFields()) {
                    if (!particleOptions.isAssignableFrom(f.getType())) {
                        continue;
                    }
                    try {
                        Object v = f.get(null);
                        if (v == null) {
                            continue;
                        }
                        if (a == null) {
                            a = v;
                        } else if (b == null) {
                            b = v;
                            break;
                        }
                    } catch (Throwable ignored) {
                        // try next constant
                    }
                }
                Method found = null;
                for (Class<?> c = level.getClass(); c != null && found == null; c = c.getSuperclass()) {
                    for (Method m : c.getDeclaredMethods()) {
                        Class<?>[] ps = m.getParameterTypes();
                        if ((ps.length != 9 && ps.length != 10) || !particleOptions.isAssignableFrom(ps[0])) {
                            continue;
                        }
                        if (ps[1] != double.class || ps[2] != double.class || ps[3] != double.class
                                || ps[4] != int.class || ps[5] != double.class || ps[6] != double.class
                                || ps[7] != double.class || ps[8] != double.class) {
                            continue;
                        }
                        try {
                            m.setAccessible(true);
                        } catch (Throwable ignored) {
                            // try anyway
                        }
                        found = m;
                        break;
                    }
                }
                particleA = a;
                particleB = b;
                sendParticles = found;
                if (found == null || a == null) {
                    org.apache.logging.log4j.LogManager.getLogger(StarbeamForge.MODID)
                            .warn("Starbeam viz: could not resolve ServerLevel.sendParticles/ParticleTypes reflectively; particles disabled");
                }
            } catch (Throwable t) {
                sendParticles = null;
                particleA = null;
                particleB = null;
            } finally {
                initialised = true;
            }
        }
    }
}
