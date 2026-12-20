package dev.starbeam.paper;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.Optional;

/**
 * Soft, reflection-only BentoBox/BSkyBlock integration. No BentoBox classes are packaged, so
 * Starbeam still runs on servers without BentoBox. The hook resolves the island that contains a
 * location; the service uses its centre to derive the 1024^3 domain origin and to report island
 * identity in diagnostics/archive headers.
 */
public final class BentoBoxHook {
    private final boolean available;
    private Object bentoBox;
    private Object islandsManager;
    private Method getIslandAt;
    private Method getCenter;
    private Method getOwner;
    private Method getRange;
    private Method getProtectionRange;
    private Method getMembers;
    private Method listIslands;
    private Method getUniqueId;
    private Method isDeleted;
    private String unavailableReason = "";

    public BentoBoxHook() {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("BentoBox");
        if (plugin == null || !plugin.isEnabled()) {
            available = false;
            bentoBox = null;
            islandsManager = null;
            getIslandAt = null;
            getCenter = null;
            getOwner = null;
            getRange = null;
            getProtectionRange = null;
            getMembers = null;
            unavailableReason = "BentoBox not installed/enabled";
            return;
        }
        Object bb = null;
        Object im = null;
        try {
            Class<?> bbClass = Class.forName("world.bentobox.bentobox.BentoBox");
            bb = bbClass.getMethod("getInstance").invoke(null);
            im = bbClass.getMethod("getIslands").invoke(bb);
            Class<?> imClass = Class.forName("world.bentobox.bentobox.managers.IslandsManager");
            getIslandAt = imClass.getMethod("getIslandAt", Location.class);
            Class<?> islandClass = Class.forName("world.bentobox.bentobox.database.objects.Island");
            getCenter = islandClass.getMethod("getCenter");
            getOwner = islandClass.getMethod("getOwner");
            getRange = islandClass.getMethod("getRange");
            getProtectionRange = islandClass.getMethod("getProtectionRange");
            getMembers = islandClass.getMethod("getMembers");
            listIslands = imClass.getMethod("getIslands", World.class);
            getUniqueId = islandClass.getMethod("getUniqueId");
            isDeleted = islandClass.getMethod("isDeleted");
        } catch (Throwable t) {
            available = false;
            bentoBox = null;
            islandsManager = null;
            getIslandAt = null;
            getCenter = null;
            getOwner = null;
            getRange = null;
            getProtectionRange = null;
            getMembers = null;
            unavailableReason = "reflection failed: " + t;
            return;
        }
        available = true;
        bentoBox = bb;
        islandsManager = im;
    }

    public boolean available() {
        return available;
    }

    public String unavailableReason() {
        return unavailableReason;
    }

    public static final class IslandInfo {
        public String world;
        public int centerX, centerY, centerZ;
        public int range;
        public int protectionRange;
        public String owner;
        public String uniqueId;
        public boolean deleted;
        public int memberCount;

        @Override
        public String toString() {
            return "island(world=" + world + " center=(" + centerX + "," + centerY + "," + centerZ + ") range="
                    + range + " protection=" + protectionRange + " owner=" + owner + " members=" + memberCount + ")";
        }
    }

    /** Returns the BentoBox island at the given world X/Z (y is used as supplied). */
    public IslandInfo islandAt(World world, int x, int y, int z) {
        if (!available || world == null) {
            return null;
        }
        try {
            Location loc = new Location(world, x, y, z);
            Object opt = getIslandAt.invoke(islandsManager, loc);
            if (!(opt instanceof Optional<?> o) || o.isEmpty()) {
                return null;
            }
            return readIsland(o.get(), world);
        } catch (Throwable t) {
            return null;
        }
    }

    /** All BentoBox islands in the given world (server-side list, no player required). */
    public java.util.List<IslandInfo> islands(World world) {
        java.util.List<IslandInfo> out = new java.util.ArrayList<>();
        if (!available || world == null || listIslands == null) {
            return out;
        }
        try {
            Object result = listIslands.invoke(islandsManager, world);
            if (result instanceof java.util.Collection<?> c) {
                for (Object island : c) {
                    IslandInfo info = readIsland(island, world);
                    if (info != null) {
                        out.add(info);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private IslandInfo readIsland(Object island, World world) {
        if (island == null) {
            return null;
        }
        try {
            Location center = (Location) getCenter.invoke(island);
            IslandInfo info = new IslandInfo();
            info.world = center != null && center.getWorld() != null ? center.getWorld().getName() : world.getName();
            if (center != null) {
                info.centerX = center.getBlockX();
                info.centerY = center.getBlockY();
                info.centerZ = center.getBlockZ();
            }
            info.range = ((Number) getRange.invoke(island)).intValue();
            info.protectionRange = ((Number) getProtectionRange.invoke(island)).intValue();
            Object owner = getOwner.invoke(island);
            info.owner = owner == null ? "-" : owner.toString();
            Object members = getMembers.invoke(island);
            if (members instanceof java.util.Map<?, ?> m) {
                info.memberCount = m.size();
            }
            if (getUniqueId != null) {
                Object uid = getUniqueId.invoke(island);
                info.uniqueId = uid == null ? null : uid.toString();
            }
            if (isDeleted != null) {
                Object d = isDeleted.invoke(island);
                info.deleted = d instanceof Boolean b && b;
            }
            return info;
        } catch (Throwable t) {
            return null;
        }
    }
}
