package dev.starbeam.fabric;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Fabric {@link ModInitializer} entrypoint ({@code fabric.mod.json} → {@code entrypoints.main}).
 *
 * <p>Lifecycle:
 * <ul>
 *   <li>{@code SERVER_STARTED}: build the configured regions (overworld and/or other dimensions)
 *       as {@code RegionSpec}s, install the {@link PlatformWorldFactory}, start the shared
 *       {@code PlatformService} (multi-region hosts, archives, audits, commands, perf, i18n) and
 *       run the initial baseline scans synchronously on the server thread. A failed start is logged
 *       and never crashes the server; {@link StarbeamFabric#lastFailure()} records why.</li>
 *   <li>{@code END_SERVER_TICK}: scan the optional fallback watcher chunks, then
 *       {@code service.tick()} (shared event bridge flush + per-region host ticks + visualization
 *       refresh).</li>
 *   <li>{@code SERVER_STOPPING}: close the bridge (if any), stop visualizations and close the
 *       service/hosts (idempotent).</li>
 * </ul>
 *
 * <p>Block-change sources:
 * <ul>
 *   <li><b>Mixin {@code LevelChunk.setBlockState}</b> ({@link FabricBlockHook}): every server-side
 *       block-state write — player placement/breaking, pistons, explosions, fluid flow, dispensers,
 *       commands, worldgen edits, other mods' direct {@code setBlock} calls — is reported to
 *       {@code service.notifyBlockChanged(world, x, y, z)} after the write. This is the complete
 *       coverage path (legacy 1.20.x and modern 26.x variants compiled per target).</li>
 *   <li>{@link PlayerBlockBreakEvents#AFTER}: extra immediate dirty neighbourhood around a broken
 *       block (radius {@code breakDirtyRadius + 1}).</li>
 *   <li>{@link UseBlockCallback}: fires before placement/use; the clicked cell, the adjacent cell
 *       and a small neighbourhood are queued as notifications and diffed at {@code END_SERVER_TICK}
 *       after the world mutation.</li>
 *   <li>{@link FabricChunkWatcher}: event-independent fallback re-reading a few chunks per tick
 *       against the baseline shadow (catches anything that might evade a notification and picks up
 *       chunks that load after start).</li>
 *   <li>Other mods: {@link StarbeamFabric#api()}, {@code notifyWorldBlockChanged},
 *       {@code notifyBlockChanged(world, x, y, z)}, {@code requestResync},
 *       {@code service().registerBlockStateOracle(...)}.</li>
 * </ul>
 */
public final class StarbeamFabricMod implements ModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("starbeam-fabric");

    @Override
    public void onInitialize() {
        LOG.info("[starbeam] initializing Fabric adapter (Starbeam 1.1)");
        ServerLifecycleEvents.SERVER_STARTED.register(this::onServerStarted);
        ServerLifecycleEvents.SERVER_STOPPING.register(this::onServerStopping);
        ServerTickEvents.END_SERVER_TICK.register(this::onEndTick);
        CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> FabricCommands.register(dispatcher));
        registerBlockEvents();
    }

    private void onServerStarted(MinecraftServer server) {
        try {
            StarbeamFabric.start(server);
        } catch (Throwable t) {
            // StarbeamFabric.start already logs; keep the server alive even if logging itself failed.
            LOG.error("[starbeam] unexpected start failure", t);
        }
    }

    private void onServerStopping(MinecraftServer server) {
        try {
            StarbeamFabric.stop();
        } catch (Throwable t) {
            LOG.error("[starbeam] unexpected stop failure", t);
        }
    }

    private void onEndTick(MinecraftServer server) {
        StarbeamFabric.Session s = StarbeamFabric.currentSession();
        if (s == null || s.server != server) {
            return;
        }
        s.tick();
    }

    private void registerBlockEvents() {
        // Player break: AFTER the world has the new (air) state. Notify the broken cell + neighbours
        // immediately; the Mixin also reports the write itself. Events are an extra prompt path.
        PlayerBlockBreakEvents.AFTER.register((world, player, pos, state, blockEntity) -> {
            StarbeamFabric.Session s = StarbeamFabric.currentSession();
            if (s == null) {
                return;
            }
            StarbeamFabric.onPlayerBreak(world, pos, s.cfg.breakDirtyRadius + 1);
        });

        // Use / placement: fires BEFORE the world changes. Queue the clicked cell, the cell against
        // the clicked face and a small neighbourhood; the shared service's event bridge applies
        // them on the tick, after the mutation. The Mixin reports the actual write as well.
        UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
            StarbeamFabric.Session s = StarbeamFabric.currentSession();
            if (s == null) {
                return InteractionResult.PASS;
            }
            BlockHitResult hit = hitResult;
            BlockPos clicked = hit.getBlockPos();
            BlockPos adjacent = clicked.relative(hit.getDirection());
            StarbeamFabric.onUseBlock(world, clicked, adjacent, s.cfg.useDirtyRadius + 1);
            return InteractionResult.PASS;
        });
    }
}
