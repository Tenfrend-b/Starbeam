package dev.starbeam.neoforge;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import dev.starbeam.platform.PlatformService;
import dev.starbeam.platform.command.PlatformCommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.level.LevelAccessor;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import net.neoforged.neoforge.event.level.block.BreakBlockEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Starbeam 1.1 NeoForge adapter entrypoint for Minecraft 26.1.2 / 26.2 / 26.3
 * (NeoForge 26.1.2.130 / 26.2.0.95 / 26.3.0.119).
 *
 * <p>26.x event layout: break is {@code event.level.block.BreakBlockEvent} (not nested in
 * {@code BlockEvent}); {@code EntityPlaceEvent}/{@code NeighborNotifyEvent} stay nested;
 * server tick END is {@code ServerTickEvent.Post}; commands via {@code RegisterCommandsEvent};
 * permissions are a {@code PermissionSet} ({@code Permissions.COMMANDS_GAMEMASTER} = OP level 2).</p>
 *
 * <p>Everything functional lives in the shared {@code PlatformService} (see
 * {@link StarbeamNeoForgeApi}); this class only wires NeoForge events, the {@code /starbeam}
 * command to {@code PlatformCommandService}, and feedback.</p>
 */
@Mod(StarbeamNeoForge.MOD_ID)
public final class StarbeamNeoForge extends StarbeamNeoForgeApi {
    public static final String MOD_ID = "starbeam";
    private static final Logger LOG = LoggerFactory.getLogger("starbeam");

    public StarbeamNeoForge() {
        IEventBus bus = NeoForge.EVENT_BUS;
        bus.addListener(StarbeamNeoForge::onServerStarting);
        bus.addListener(StarbeamNeoForge::onServerStarted);
        bus.addListener(StarbeamNeoForge::onServerStopping);
        bus.addListener(StarbeamNeoForge::onServerTick);
        bus.addListener(StarbeamNeoForge::onBreak);
        bus.addListener(StarbeamNeoForge::onEntityPlace);
        bus.addListener(StarbeamNeoForge::onNeighborNotify);
        bus.addListener(StarbeamNeoForge::onExplosionDetonate);
        bus.addListener(StarbeamNeoForge::onRegisterCommands);
    }

    private static void onServerStarting(ServerStartingEvent event) {
        NeoForgeService.get().start(event.getServer(), event.getServer().overworld());
    }

    private static void onServerStarted(ServerStartedEvent event) {
        NeoForgeService.get().start(event.getServer(), event.getServer().overworld());
    }

    private static void onServerStopping(ServerStoppingEvent event) {
        NeoForgeService.get().stop();
    }

    private static void onServerTick(ServerTickEvent.Post event) {
        NeoForgeService.get().tick();
    }

    // ------------------------------------------------------------------
    // Block events -> shared event bridge (ignored when events=false poll-only mode)
    // ------------------------------------------------------------------

    private static void onBreak(BreakBlockEvent event) {
        notifyPos(event.getLevel(), event.getPos());
        BlockPos p = event.getPos();
        if (p != null) {
            NeoForgeService.get().trackBreakEvent(playerName(event.getPlayer()), p.getX(), p.getY(), p.getZ());
        }
    }

    private static void onEntityPlace(BlockEvent.EntityPlaceEvent event) {
        notifyPos(event.getLevel(), event.getPos());
        BlockPos p = event.getPos();
        if (p != null && event.getEntity() instanceof net.minecraft.world.entity.player.Player pl) {
            NeoForgeService.get().trackPlaceEvent(playerName(pl), p.getX(), p.getY(), p.getZ());
        }
    }

    private static void onNeighborNotify(BlockEvent.NeighborNotifyEvent event) {
        notifyPos(event.getLevel(), event.getPos());
        BlockPos p = event.getPos();
        if (p != null) {
            NeoForgeService.get().trackServerNotify(p.getX(), p.getY(), p.getZ());
        }
    }

    private static String playerName(net.minecraft.world.entity.player.Player p) {
        return p == null ? "" : p.getScoreboardName();
    }

    private static void onExplosionDetonate(ExplosionEvent.Detonate event) {
        if (!NeoForgeService.get().eventSyncEnabled()) {
            return;
        }
        List<BlockPos> affected = event.getAffectedBlocks();
        if (affected == null || affected.isEmpty()) {
            return;
        }
        List<int[]> positions = new ArrayList<>(affected.size());
        for (BlockPos p : affected) {
            if (p != null) {
                positions.add(new int[]{p.getX(), p.getY(), p.getZ()});
            }
        }
        NeoForgeService.get().notifyWorldBlocks(event.getLevel(), positions);
    }

    private static void notifyPos(LevelAccessor level, BlockPos pos) {
        if (level == null || pos == null || !NeoForgeService.get().eventSyncEnabled()) {
            return;
        }
        NeoForgeService.get().notifyWorldBlock(level, pos.getX(), pos.getY(), pos.getZ());
    }

    // ------------------------------------------------------------------
    // /starbeam command (full command set is implemented by the shared PlatformCommandService)
    // ------------------------------------------------------------------

    private static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("starbeam")
                .requires(StarbeamNeoForge::allowed)
                .executes(ctx -> runCommand(ctx, new String[0]))
                .then(Commands.argument("args", StringArgumentType.greedyString())
                        .suggests(StarbeamNeoForge::suggest)
                        .executes(ctx -> runCommand(ctx, split(StringArgumentType.getString(ctx, "args"))))));
    }

    private static boolean allowed(CommandSourceStack src) {
        return src.getEntity() == null || src.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
    }

    private static int runCommand(CommandContext<CommandSourceStack> ctx, String[] args) {
        CommandSourceStack src = ctx.getSource();
        List<String> lines = new ArrayList<>();
        boolean ok = false;
        try {
            PlatformCommandSource pcs = PlatformCommandSource.of(src.getEntity() == null ? "server" : "player",
                    allowed(src), NeoForgeService.WORLD, 0, 0, 0, lines::add);
            PlatformService svc = NeoForgeService.get().platform();
            if (svc == null) {
                lines.add("Starbeam service is not started yet");
            } else {
                ok = svc.commands().execute(pcs, args);
            }
        } catch (Throwable t) {
            lines.add("error: " + t);
            LOG.warn("[starbeam] command '{}' failed", String.join(" ", args), t);
        }
        for (String line : lines) {
            reply(src, line);
        }
        return ok ? 1 : 0;
    }

    private static void reply(CommandSourceStack src, String line) {
        if (line == null) {
            return;
        }
        LOG.info("[starbeam] {}", line);
        try {
            src.sendSuccess(() -> Component.literal(line), false);
        } catch (Throwable ignored) {
            // feedback is best effort; the log line above is authoritative
        }
    }

    private static CompletableFuture<Suggestions> suggest(CommandContext<CommandSourceStack> ctx, SuggestionsBuilder builder) {
        try {
            PlatformService svc = NeoForgeService.get().platform();
            if (svc != null) {
                for (String s : svc.commands().complete(split(builder.getRemaining()))) {
                    if (s != null) {
                        builder.suggest(s);
                    }
                }
            }
        } catch (Throwable ignored) {
            // no suggestions on error
        }
        return builder.buildFuture();
    }

    private static String[] split(String s) {
        String t = s == null ? "" : s.trim();
        return t.isEmpty() ? new String[0] : t.split("\\s+");
    }
}
