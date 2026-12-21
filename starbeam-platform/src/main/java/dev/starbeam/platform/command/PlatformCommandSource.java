package dev.starbeam.platform.command;

import java.util.function.Consumer;

/**
 * Loader-neutral command sender for {@link PlatformCommandService}. Adapters wrap their own sender
 * (Brigadier source, Sponge CommandCause, console) in this tiny interface; the shared layer prefixes
 * replies with {@code [Starbeam] } and never touches platform types.
 */
public interface PlatformCommandSource {
    /** Permission node checked by adapters before executing admin commands. */
    String PERMISSION = "starbeam.admin";

    /** Sender name for diagnostics (player name or "CONSOLE"). */
    String name();

    /** Permission check; console normally returns true for all nodes. */
    boolean hasPermission(String permission);

    /** Sends one already-localised line to the sender. */
    void sendMessage(String line);

    /**
     * World name used to resolve relative/default region context; may be null, in which case the
     * service uses its configured default/primary world. Must match {@code RegionSpec.world()} strings.
     */
    default String worldName() {
        return null;
    }

    /** World position of the sender (used by context-dependent commands); 0 for console. */
    default int x() {
        return 0;
    }

    default int y() {
        return 0;
    }

    default int z() {
        return 0;
    }

    /** True for a player/entity sender, false for console/remote senders. */
    default boolean isPlayer() {
        return false;
    }

    /**
     * Convenience factory for tests, consoles and simple adapters.
     *
     * @param name    sender name
     * @param admin   true grants {@link #PERMISSION} (and every other node)
     * @param world   world name for context (may be null)
     * @param x,y,z   sender position (world coordinates)
     * @param out     line sink (receives already-prefixed lines as sent by the command service)
     */
    static PlatformCommandSource of(String name, boolean admin, String world, int x, int y, int z,
                                    Consumer<String> out) {
        if (out == null) {
            throw new IllegalArgumentException("out");
        }
        return new PlatformCommandSource() {
            @Override
            public String name() {
                return name == null ? "sender" : name;
            }

            @Override
            public boolean hasPermission(String permission) {
                return admin || permission == null;
            }

            @Override
            public void sendMessage(String line) {
                out.accept(line);
            }

            @Override
            public String worldName() {
                return world;
            }

            @Override
            public int x() {
                return x;
            }

            @Override
            public int y() {
                return y;
            }

            @Override
            public int z() {
                return z;
            }
        };
    }
}
