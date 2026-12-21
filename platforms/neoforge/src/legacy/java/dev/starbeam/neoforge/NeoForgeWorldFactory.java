package dev.starbeam.neoforge;

import dev.starbeam.platform.PlatformWorldFactory;
import dev.starbeam.platform.RegionSpec;
import dev.starbeam.platform.api.PlatformWorld;
import net.minecraft.server.level.ServerLevel;

/** Legacy (1.20.1) factory: maps overworld {@link RegionSpec}s to SRG-named live views. */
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
