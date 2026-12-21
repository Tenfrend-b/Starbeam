package dev.starbeam.sponge;

import dev.starbeam.platform.command.PlatformCommandSource;
import net.kyori.adventure.text.Component;
import org.spongepowered.api.command.CommandCause;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.world.server.ServerLocation;

import java.util.Optional;

/**
 * Sponge {@link CommandCause} adapter for platform-core's {@link PlatformCommandSource}.
 *
 * <p>The shared {@code PlatformCommandService} uses only this loader-neutral interface (name,
 * permission, message sink, world/position for player-relative commands such as {@code at},
 * {@code viz} and {@code glass}). Console/system senders get {@code worldName() == null}, so the
 * command service falls back to the configured default world.</p>
 */
public final class SpongeCommandSource implements PlatformCommandSource {
    private final CommandCause cause;
    private final String name;
    private final String worldName;
    private final int x;
    private final int y;
    private final int z;
    private final boolean player;

    public SpongeCommandSource(CommandCause cause) {
        this.cause = cause;
        Optional<ServerPlayer> p = cause.first(ServerPlayer.class);
        this.player = p.isPresent();
        String n = cause.friendlyIdentifier().orElse(null);
        if (n == null || n.isBlank()) {
            n = cause.subject() != null ? cause.subject().identifier() : "console";
        }
        this.name = n == null || n.isBlank() ? "sender" : n;
        String w = null;
        int bx = 0;
        int by = 0;
        int bz = 0;
        Optional<ServerLocation> loc = cause.location();
        if (loc.isPresent()) {
            ServerLocation l = loc.get();
            w = l.worldKey().asString();
            bx = l.blockX();
            by = l.blockY();
            bz = l.blockZ();
        }
        this.worldName = w;
        this.x = bx;
        this.y = by;
        this.z = bz;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public boolean hasPermission(String permission) {
        return cause.hasPermission(permission);
    }

    @Override
    public void sendMessage(String line) {
        cause.sendMessage(Component.text(line == null ? "" : line));
    }

    @Override
    public String worldName() {
        return worldName;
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

    @Override
    public boolean isPlayer() {
        return player;
    }

    public CommandCause cause() {
        return cause;
    }
}
