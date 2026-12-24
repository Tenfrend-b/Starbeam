package dev.starbeam.paper;

import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Minimal in-process Bukkit fixture for the Paper lifecycle tests. Paper has no existing service
 * harness (only scheduler/server proxy fixtures), so this provides a just-large-enough fake
 * {@link Server}/{@link World}/{@link Chunk}/{@link ChunkSnapshot}/{@link Block} built from JDK
 * dynamic proxies plus a real (reflection-wired) {@link JavaPlugin} instance.
 *
 * <p>It supports only what {@link RegionService}/{@link StarbeamService} use on the non-Folia
 * path: world block get/set, chunk snapshots for the baseline scan, block data creation for
 * {@code applyWorldEdits}, plugin data folder/logger/server and no BentoBox plugin. No real server,
 * scheduler ticks or network are involved.</p>
 */
final class PaperTestHarness implements AutoCloseable {
    final Path dataFolder;
    final String worldName;
    final Map<Long, Material> blocks = new ConcurrentHashMap<>();
    final World world;
    final JavaPlugin plugin;
    final Server server;
    private final Object previousServer;

    PaperTestHarness(Path tempDir) throws Exception {
        this(tempDir, "test_world");
    }

    PaperTestHarness(Path tempDir, String worldName) throws Exception {
        this.dataFolder = Files.createDirectories(tempDir.resolve("data"));
        this.worldName = worldName;
        this.world = makeWorld();
        this.server = makeServer();
        Object old;
        try {
            Field f = Class.forName("org.bukkit.Bukkit").getDeclaredField("server");
            f.setAccessible(true);
            old = f.get(null);
            f.set(null, server);
        } catch (Throwable t) {
            throw new IllegalStateException("cannot install fake Bukkit server", t);
        }
        this.previousServer = old;
        Logger logger = Logger.getLogger("StarbeamTest");
        logger.setLevel(Level.SEVERE);
        FakePlugin p = allocatePlugin(logger);
        setField(JavaPlugin.class, "server", p, server);
        setField(JavaPlugin.class, "dataFolder", p, dataFolder.toFile());
        setField(JavaPlugin.class, "isEnabled", p, true);
        this.plugin = p;
    }

    /**
     * JavaPlugin's constructor insists on being loaded by a PluginClassLoader (which only exists
     * in a real server), so the fixture allocates the subclass without running the constructor and
     * wires only the fields the Paper lifecycle code reads.
     */
    private static final class FakePlugin extends JavaPlugin {
        Logger logger;

        @Override
        public Logger getLogger() {
            return logger;
        }
    }

    private static FakePlugin allocatePlugin(Logger logger) throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeClass.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        FakePlugin p = (FakePlugin) unsafeClass.getMethod("allocateInstance", Class.class)
                .invoke(unsafe, FakePlugin.class);
        p.logger = logger;
        return p;
    }

    private static long key(int x, int y, int z) {
        return (((long) (x + 8192)) << 32) | (((long) (y + 8192)) << 16) | (z + 8192);
    }

    Material get(int x, int y, int z) {
        Material m = blocks.get(key(x, y, z));
        return m == null ? Material.AIR : m;
    }

    void set(int x, int y, int z, Material m) {
        if (m == null || m == Material.AIR) {
            blocks.remove(key(x, y, z));
        } else {
            blocks.put(key(x, y, z), m);
        }
    }

    void clearWorld() {
        blocks.clear();
    }

    void fill(int x0, int y0, int z0, int x1, int y1, int z1, Material m) {
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    set(x, y, z, m);
                }
            }
        }
    }

    private Object proxy(Class<?> iface, java.lang.reflect.InvocationHandler handler) {
        return Proxy.newProxyInstance(PaperTestHarness.class.getClassLoader(), new Class<?>[]{iface}, handler);
    }

    private static Object identity(Object proxy, java.lang.reflect.Method method, Object[] args) {
        switch (method.getName()) {
            case "toString":
                return proxy.getClass().getSimpleName() + "Proxy";
            case "hashCode":
                return System.identityHashCode(proxy);
            case "equals":
                return proxy == (args == null ? null : args[0]);
            default:
                return null;
        }
    }

    private World makeWorld() {
        return (World) proxy(World.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getName":
                    return worldName;
                case "getMinHeight":
                    return -64;
                case "getMaxHeight":
                    return 320;
                case "getChunkAt": {
                    if (args != null && args.length == 2 && args[0] instanceof Integer) {
                        return makeChunk((Integer) args[0], (Integer) args[1]);
                    }
                    return null;
                }
                case "getBlockAt": {
                    if (args != null && args.length == 3 && args[0] instanceof Integer) {
                        return makeBlock((Integer) args[0], (Integer) args[1], (Integer) args[2]);
                    }
                    return null;
                }
                case "isChunkLoaded":
                    return true;
                case "getWorldFolder":
                    return dataFolder.resolve("world").toFile();
                case "getUID":
                    return new java.util.UUID(0L, 1L);
                default:
                    return identity(proxy, method, args);
            }
        });
    }

    private Chunk makeChunk(int cx, int cz) {
        return (Chunk) proxy(Chunk.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getX":
                    return cx;
                case "getZ":
                    return cz;
                case "getWorld":
                    return world;
                case "getChunkSnapshot":
                    return makeChunkSnapshot(cx, cz);
                default:
                    return identity(proxy, method, args);
            }
        });
    }

    private ChunkSnapshot makeChunkSnapshot(int cx, int cz) {
        return (ChunkSnapshot) proxy(ChunkSnapshot.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getX":
                    return cx;
                case "getZ":
                    return cz;
                case "getWorldName":
                    return worldName;
                case "getBlockType": {
                    int lx = (Integer) args[0];
                    int ly = (Integer) args[1];
                    int lz = (Integer) args[2];
                    return get((cx << 4) + lx, ly, (cz << 4) + lz);
                }
                default:
                    return identity(proxy, method, args);
            }
        });
    }

    private Block makeBlock(int x, int y, int z) {
        return (Block) proxy(Block.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getType":
                    return get(x, y, z);
                case "setBlockData": {
                    BlockData data = (BlockData) args[0];
                    set(x, y, z, data.getMaterial());
                    return null;
                }
                case "getX":
                    return x;
                case "getY":
                    return y;
                case "getZ":
                    return z;
                case "getWorld":
                    return world;
                default:
                    return identity(proxy, method, args);
            }
        });
    }

    private Server makeServer() {
        Logger serverLogger = Logger.getLogger("StarbeamTestServer");
        serverLogger.setLevel(Level.SEVERE);
        PluginManager pm = (PluginManager) proxy(PluginManager.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getPlugin":
                    return null;
                case "getPlugins":
                    return new Plugin[0];
                case "isPluginEnabled":
                    return false;
                default:
                    return identity(proxy, method, args);
            }
        });
        BukkitScheduler scheduler = (BukkitScheduler) proxy(BukkitScheduler.class,
                (proxy, method, args) -> identity(proxy, method, args));
        return (Server) proxy(Server.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getName":
                    return "FakeServer";
                case "getVersion":
                    return "1.20.1";
                case "getBukkitVersion":
                    return "1.20.1-R0.1-SNAPSHOT";
                case "getLogger":
                    return serverLogger;
                case "getWorld": {
                    String name = args == null || args.length == 0 ? null : String.valueOf(args[0]);
                    return worldName.equals(name) ? world : null;
                }
                case "getWorlds":
                    return new ArrayList<>(List.of(world));
                case "getPluginManager":
                    return pm;
                case "getScheduler":
                    return scheduler;
                case "isPrimaryThread":
                    return true;
                case "getOnlinePlayers":
                    return List.of();
                case "createBlockData": {
                    final Material material = (Material) args[0];
                    return proxy(BlockData.class, (bdProxy, bdMethod, bdArgs) -> {
                        switch (bdMethod.getName()) {
                            case "getMaterial":
                                return material;
                            case "getAsString":
                                return material.name();
                            case "clone":
                                return bdProxy;
                            case "getSoundGroup":
                                return null;
                            default:
                                return identity(bdProxy, bdMethod, bdArgs);
                        }
                    });
                }
                case "shutdown":
                    return null;
                default:
                    return identity(proxy, method, args);
            }
        });
    }

    private static void setField(Class<?> cls, String name, Object target, Object value) throws Exception {
        Field f = cls.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    @Override
    public void close() {
        try {
            Field f = Class.forName("org.bukkit.Bukkit").getDeclaredField("server");
            f.setAccessible(true);
            f.set(null, previousServer);
        } catch (Throwable ignored) {
        }
    }
}
