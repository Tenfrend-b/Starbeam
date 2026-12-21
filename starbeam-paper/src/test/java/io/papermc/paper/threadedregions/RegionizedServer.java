package io.papermc.paper.threadedregions;

/**
 * Test-only stand-in for Folia's runtime-only marker class. It is deliberately absent from
 * {@code src/main} and from the built plugin jar: production code only probes for it by name.
 */
public final class RegionizedServer {
    private RegionizedServer() {
    }
}
