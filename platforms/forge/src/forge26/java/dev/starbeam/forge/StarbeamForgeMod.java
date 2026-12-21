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
import net.minecraftforge.eventbus.api.listener.Priority;
import net.minecraftforge.eventbus.api.listener.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Forge 26.x (Minecraft 26.1.2 / 26.2 / 26.3, Forge 64.x / 65.x / 66.x) entry point.
 *
 * <p>Forge 26.x replaced the 6.x event bus with EventBus 7: {@code @SubscribeEvent} moved to
 * {@code net.minecraftforge.eventbus.api.listener.SubscribeEvent}, priorities are byte constants
 * in {@code ...listener.Priority}, {@code TickEvent} is an interface with separate
 * {@code ServerTickEvent.Pre} / {@code ServerTickEvent.Post} record events (Post is the END
 * phase), and {@code MinecraftForge.EVENT_BUS} is a migration helper whose {@code register(Object)}
 * still accepts {@code @SubscribeEvent}-annotated listener objects. Block, explosion and piston
 * events keep the same {@code getLevel()/getPos()/getAffectedBlocks()} accessors.</p>
 *
 * <p>Everything else (config, shared service lifecycle, poll fallback, perf hooks, probe logging)
 * is shared with the 1.20.x entry point in {@code src/legacy-mod/java}.</p>
 */
@Mod(StarbeamForge.MODID)
public final class StarbeamForgeMod {

    private static final Logger LOGGER = LogManager.getLogger(StarbeamForge.MODID);

    public StarbeamForgeMod() {
        // EventBus 7 migration helper: discovers @SubscribeEvent methods and binds each one to its
        // event's own bus inside the Forge bus group.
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
     * Server tick END phase. {@code ServerTickEvent.Post} is the 26.x replacement for the old
     * {@code ServerTickEvent} with {@code phase == END}. LOWEST byte priority = run after other
     * mods' Post handlers, so this tick's world edits are already applied when the service diffs.
     */
    @SubscribeEvent(priority = Priority.LOWEST)
    public void onServerTick(TickEvent.ServerTickEvent.Post event) {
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
