package dev.starbeam.forge;

import dev.starbeam.platform.api.StarbeamPlatformAPI;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.event.level.ExplosionEvent;
import net.minecraftforge.event.level.PistonEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Forge entry point for Starbeam 1.1 on Minecraft 1.20.1 / 1.20.4 / 1.20.6
 * ({@code @Mod("starbeam")}, EventBus 6).
 *
 * <p>Registers itself on {@link MinecraftForge#EVENT_BUS} from the mod constructor and forwards
 * server lifecycle, server tick, command registration and block-change events into
 * {@link StarbeamForge}, which drives the shared {@code PlatformService}.</p>
 *
 * <h2>Event coverage</h2>
 * <ul>
 *   <li>{@link ServerStartedEvent} → create the shared service, scan every configured region.</li>
 *   <li>{@link TickEvent.ServerTickEvent} (END phase, LOWEST priority) → poll fallback (if due) then
 *       {@code service.tick()}.</li>
 *   <li>{@link ServerStoppingEvent} / {@link ServerStoppedEvent} → close the service (idempotent).</li>
 *   <li>{@link BlockEvent.BreakEvent} (player break, pre-change; perf + notify),
 *       {@link BlockEvent.EntityPlaceEvent} (player/entity place; includes EntityMultiPlaceEvent;
 *       perf + notify), {@link BlockEvent.FluidPlaceBlockEvent}, {@link BlockEvent.NeighborNotifyEvent}
 *       (piston moves, fluid flow, redstone, commands, mod setBlock, ...),
 *       {@link ExplosionEvent.Detonate} (every affected block position; also covers TNT, beds,
 *       end crystals, creeper and mod explosions) and {@link PistonEvent.Post} (piston base + face
 *       offset). Every notification marks the block and its six neighbours.</li>
 *   <li>{@link RegisterCommandsEvent} → registers {@code /starbeam} (aliases {@code /sb}, {@code /star})
 *       as a Brigadier bridge to the shared command backend.</li>
 * </ul>
 *
 * <p>Changes that raise no Forge block event at all (a mod writing chunk sections directly, or a
 * change applied after this adapter's END-phase tick) are picked up by the periodic poll fallback
 * configured by {@code pollTicks} (default 600 ticks = 30 s; 0 disables), which diffs the live
 * region against a snapshot and notifies the shared event bridge.</p>
 */
@Mod(StarbeamForge.MODID)
public final class StarbeamForgeMod {

    private static final Logger LOGGER = LogManager.getLogger(StarbeamForge.MODID);

    public StarbeamForgeMod() {
        // Gameplay/server bus: lifecycle, tick, block events, command registration.
        MinecraftForge.EVENT_BUS.register(this);
        LOGGER.info("Starbeam Forge adapter {} constructed (modid={}); service will be created on ServerStartedEvent",
                StarbeamForge.VERSION, StarbeamForge.MODID);
    }

    /** Static accessor for other mods: world-coordinate, multi-region API (same as {@link StarbeamForge#api()}). */
    public static StarbeamPlatformAPI api() {
        return StarbeamForge.api();
    }

    // ------------------------------------------------------------------ server lifecycle

    @SubscribeEvent
    public void onServerStarting(ServerStartingEvent event) {
        LOGGER.info("Starbeam Forge adapter: ServerStartingEvent received");
    }

    @SubscribeEvent
    public void onServerStarted(ServerStartedEvent event) {
        // Overworld and its spawn chunks are loaded at this point; scan on the server thread.
        StarbeamForge.start(event.getServer());
    }

    @SubscribeEvent
    public void onServerStopping(ServerStoppingEvent event) {
        StarbeamForge.stop();
    }

    @SubscribeEvent
    public void onServerStopped(ServerStoppedEvent event) {
        StarbeamForge.stop();
    }

    /** Commands are (re)registered on every reload; the bridge is safe to call repeatedly. */
    @SubscribeEvent
    public void onRegisterCommands(RegisterCommandsEvent event) {
        ForgeCommands.register(event.getDispatcher());
    }

    // ------------------------------------------------------------------ tick

    /**
     * Server tick. END phase only; LOWEST priority so other mods' END handlers (and the world
     * edits of this tick) have already run before the service diffs pending positions.
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        StarbeamForge.tick();
    }

    // ------------------------------------------------------------------ block events

    /** Player breaks a block (fired before the block is removed; may be cancelled). */
    @SubscribeEvent
    public void onBlockBreak(BlockEvent.BreakEvent event) {
        StarbeamForge.onBlockBreak(event.getLevel(), event.getPos(), event.getState(), event.getPlayer());
    }

    /** Player/entity places a block; EntityMultiPlaceEvent (beds, doors, ...) is dispatched here too. */
    @SubscribeEvent
    public void onEntityPlace(BlockEvent.EntityPlaceEvent event) {
        StarbeamForge.onBlockPlace(event.getLevel(), event.getPos(), event.getPlacedBlock(), event.getEntity());
    }

    /**
     * Neighbour updates: fired for piston moves, fluid flow, redstone changes, commands, explosion
     * aftermath, mod setBlock calls and other paths that notify neighbours.
     */
    @SubscribeEvent
    public void onNeighborNotify(BlockEvent.NeighborNotifyEvent event) {
        StarbeamForge.notifyAround(event.getLevel(), event.getPos());
    }

    /** Fluid converts a block (e.g. lava + water -> stone/obsidian); fires before the new state is set. */
    @SubscribeEvent
    public void onFluidPlace(BlockEvent.FluidPlaceBlockEvent event) {
        StarbeamForge.notifyAround(event.getLevel(), event.getPos());
        StarbeamForge.notifyAround(event.getLevel(), event.getLiquidPos());
    }

    /** Explosion: mark every block the explosion is about to change (and their neighbours). */
    @SubscribeEvent
    public void onExplosionDetonate(ExplosionEvent.Detonate event) {
        StarbeamForge.notifyExplosion(event.getLevel(), event.getAffectedBlocks());
    }

    /** Piston move finished: mark the piston base, the face-offset head position and neighbours. */
    @SubscribeEvent
    public void onPistonPost(PistonEvent.Post event) {
        StarbeamForge.notifyAround(event.getLevel(), event.getPos());
        StarbeamForge.notifyAround(event.getLevel(), event.getFaceOffsetPos());
    }
}
