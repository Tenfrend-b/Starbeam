package dev.starbeam.neoforge;

import dev.starbeam.platform.PlatformWorldFactory;
import dev.starbeam.platform.RegionSpec;
import dev.starbeam.platform.api.PlatformWorld;
import net.minecraft.server.level.ServerLevel;

/**
 * Maps shared {@link RegionSpec}s to live views of the scanned overworld {@link ServerLevel}.
 * Regions in any other world are rejected (returns null); the adapter targets the overworld only.
 */
public final class NeoForgeWorldFactory implements PlatformWorldFactory {
    private final ServerLevel level;

    public NeoForgeWorldFactory(ServerLevel level) {
        this.level = level;
    }

    @Override
    public PlatformWorld create(RegionSpec spec) {
        if (spec == null || !NeoForgeService.WORLD.equals(spec.world())) {
            return null;
        }
        return new NeoForgePlatformWorld(level, spec);
    }

    @Override
    public void release(PlatformWorld world) {
        // Live view; nothing to release.
    }
}
