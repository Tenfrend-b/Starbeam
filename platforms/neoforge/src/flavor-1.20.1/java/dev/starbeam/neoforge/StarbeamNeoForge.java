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
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LevelAccessor;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.event.level.ExplosionEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Starbeam 1.1 NeoForge adapter entrypoint for Minecraft 1.20.1 (legacy NeoForge 47.1.106).
 *
 * <p>NeoForge 1.20.1 is the Forge-47 fork: annotations/events are {@code net.minecraftforge.*}, the
 * runtime is SRG-named, and the command permission API is {@code m_6761_(int)} (hasPermission),
 * feedback {@code m_288197_(Supplier<Component>, boolean)} (sendSuccess), entity {@code m_81373_()}.
 * Only this class and {@code NeoForgePlatformWorld} contain SRG references; all functionality is
 * in the shared PlatformService ({@code /starbeam ...} is the same command set on every version).</p>
 */
@Mod(StarbeamNeoForge.MOD_ID)
public final class StarbeamNeoForge extends StarbeamNeoForgeApi {
    public static final String MOD_ID = "starbeam";
    private static final Logger LOG = LoggerFactory.getLogger("starbeam");

    public StarbeamNeoForge() {
        IEventBus bus = MinecraftForge.EVENT_BUS;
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
        NeoForgeService.get().start(event.getServer(), overworld(event.getServer()));
    }

    private static void onServerStarted(ServerStartedEvent event) {
        NeoForgeService.get().start(event.getServer(), overworld(event.getServer()));
    }

    private static void onServerStopping(ServerStoppingEvent event) {
        NeoForgeService.get().stop();
    }

    /** SRG name of {@code MinecraftServer.overworld()}: {@code m_129783_()}. */
    private static ServerLevel overworld(net.minecraft.server.MinecraftServer server) {
        return server.m_129783_();
    }

    private static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            NeoForgeService.get().tick();
        }
    }

    private static void onBreak(BlockEvent.BreakEvent event) {
        notifyPos(event.getLevel(), event.getPos());
        BlockPos p = event.getPos();
        if (p != null) {
            NeoForgeService.get().trackBreakEvent(playerName(event.getPlayer()), p.m_123341_(), p.m_123342_(), p.m_123343_());
        }
    }

    private static void onEntityPlace(BlockEvent.EntityPlaceEvent event) {
        notifyPos(event.getLevel(), event.getPos());
        BlockPos p = event.getPos();
        if (p != null && event.getEntity() instanceof net.minecraft.world.entity.player.Player pl) {
            NeoForgeService.get().trackPlaceEvent(playerName(pl), p.m_123341_(), p.m_123342_(), p.m_123343_());
        }
    }

    private static void onNeighborNotify(BlockEvent.NeighborNotifyEvent event) {
        notifyPos(event.getLevel(), event.getPos());
        BlockPos p = event.getPos();
        if (p != null) {
            NeoForgeService.get().trackServerNotify(p.m_123341_(), p.m_123342_(), p.m_123343_());
        }
    }

    /** m_6302_() = getScoreboardName() (SRG). */
    private static String playerName(net.minecraft.world.entity.player.Player p) {
        return p == null ? "" : p.m_6302_();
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
                positions.add(new int[]{p.m_123341_(), p.m_123342_(), p.m_123343_()});
            }
        }
        NeoForgeService.get().notifyWorldBlocks(event.getLevel(), positions);
    }

    /** SRG getters on Vec3i: m_123341_=getX, m_123342_=getY, m_123343_=getZ. */
    private static void notifyPos(LevelAccessor level, BlockPos pos) {
        if (level == null || pos == null || !NeoForgeService.get().eventSyncEnabled()) {
            return;
        }
        NeoForgeService.get().notifyWorldBlock(level, pos.m_123341_(), pos.m_123342_(), pos.m_123343_());
    }

    private static void onRegisterCommands(RegisterCommandsEvent event) {
        // SRG names: Commands.m_82127_ = literal, Commands.m_82129_ = argument.
        event.getDispatcher().register(Commands.m_82127_("starbeam")
                .requires(StarbeamNeoForge::allowed)
                .executes(ctx -> runCommand(ctx, new String[0]))
                .then(Commands.m_82129_("args", StringArgumentType.greedyString())
                        .suggests(StarbeamNeoForge::suggest)
                        .executes(ctx -> runCommand(ctx, split(StringArgumentType.getString(ctx, "args"))))));
    }

    /** m_81373_() = getEntity(); m_6761_(int) = hasPermission(int). Console always allowed. */
    private static boolean allowed(CommandSourceStack src) {
        return src.m_81373_() == null || src.m_6761_(2);
    }

    private static int runCommand(CommandContext<CommandSourceStack> ctx, String[] args) {
        CommandSourceStack src = ctx.getSource();
        List<String> lines = new ArrayList<>();
        boolean ok = false;
        try {
            PlatformCommandSource pcs = PlatformCommandSource.of(src.m_81373_() == null ? "server" : "player",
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
            // m_288197_(Supplier<Component>, boolean) = sendSuccess; m_237115_(String) = Component.literal
            src.m_288197_(() -> Component.m_237115_(line), false);
        } catch (Throwable ignored) {
            // best effort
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
