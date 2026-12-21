package dev.starbeam.platform.oracle;

import dev.starbeam.platform.api.BlockClassification;
import dev.starbeam.platform.api.BlockStateOracle;
import dev.starbeam.platform.api.PlatformWorld;

import java.util.Locale;

/**
 * Built-in acceptance/demo takeover oracle (the loader-neutral port of Paper's DemoBarrierOracle):
 * only STONE is dense (BARRIER); every other block (including air and decorative solids) is PASSABLE.
 * Registered through {@code /starbeam oracle demo on|off} so the takeover path and same-class
 * decoration replacement can be exercised without an external mod. Production mods register their
 * own oracle via {@code service.registerBlockStateOracle(...)}.
 *
 * <p>One instance is created per region and closes over that region's {@link PlatformWorld} so the
 * block identifier ({@link PlatformWorld#blockType}) can be inspected. Adapters whose archive/glass
 * block names do not report stone should not use the demo oracle.</p>
 */
public final class DemoBarrierOracle implements BlockStateOracle {
    private final PlatformWorld world;

    public DemoBarrierOracle(PlatformWorld world) {
        this.world = world;
    }

    @Override
    public BlockClassification classify(int x, int y, int z, boolean passableByDefault) {
        String t = world == null ? null : world.blockType(x, y, z);
        if (t == null) {
            return passableByDefault ? BlockClassification.PASSABLE : BlockClassification.BARRIER;
        }
        String s = t.trim().toLowerCase(Locale.ROOT);
        int colon = s.indexOf(':');
        if (colon >= 0) {
            s = s.substring(colon + 1);
        }
        return s.equals("stone") ? BlockClassification.BARRIER : BlockClassification.PASSABLE;
    }

    @Override
    public int priority() {
        return 0;
    }
}
