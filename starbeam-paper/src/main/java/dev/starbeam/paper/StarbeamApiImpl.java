package dev.starbeam.paper;

import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.runtime.StarbeamRuntime;
import dev.starbeam.paper.api.GroupInfo;
import dev.starbeam.paper.api.BlockStateOracle;
import dev.starbeam.paper.api.RegionInfo;
import dev.starbeam.paper.api.SealQueryResult;
import dev.starbeam.paper.api.SealVerdict;
import dev.starbeam.paper.api.StarbeamAPI;
import org.bukkit.Location;
import org.bukkit.World;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Implementation of the public StarbeamAPI; routes every operation by world-coordinate region. */
final class StarbeamApiImpl implements StarbeamAPI {
    private final StarbeamPlugin plugin;
    private final StarbeamService service;

    StarbeamApiImpl(StarbeamPlugin plugin, StarbeamService service) {
        this.plugin = plugin;
        this.service = service;
    }

    @Override
    public SealQueryResult query(Location location) {
        if (location == null || location.getWorld() == null) {
            return unavailable("INVALID_LOCATION", null, 0, 0);
        }
        return query(location.getWorld(), location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    @Override
    public SealQueryResult query(World world, int x, int y, int z) {
        if (world == null || service.world() == null || !world.getName().equals(service.world().getName())) {
            return unavailable("WRONG_WORLD", activeRuntime(), 0, 0);
        }
        StarbeamService.Region r = service.regionAt(world, x, y, z);
        if (r == null) {
            return unavailable("OUT_OF_DOMAIN", activeRuntime(), 0, 0);
        }
        RegionService rs = r.service;
        if (rs == null || rs.runtime() == null) {
            return pending("REGION_NOT_LOADED", r.id, 0, 0);
        }
        long local = rs.localOf(x, y, z);
        if (local < 0) {
            return unavailable("OUT_OF_DOMAIN", rs.runtime(), 0, 0);
        }
        return convert(rs.runtime().tryCurrent(local), rs, r.id);
    }

    @Override
    public SealVerdict verdict(Location location) {
        return query(location).verdict();
    }

    @Override
    public boolean isSealed(Location location) {
        return query(location).verdict() == SealVerdict.SEALED;
    }

    @Override
    public Optional<GroupInfo> groupAt(Location location) {
        if (location == null || location.getWorld() == null) {
            return Optional.empty();
        }
        StarbeamService.Region r = service.regionAt(location);
        if (r == null || r.service == null || r.service.runtime() == null || service.world() == null
                || !location.getWorld().getName().equals(service.world().getName())) {
            return Optional.empty();
        }
        RegionService rs = r.service;
        long local = rs.localOf(location.getBlockX(), location.getBlockY(), location.getBlockZ());
        if (local < 0) {
            return Optional.empty();
        }
        dev.starbeam.engine.runtime.SealQueryResult q = rs.runtime().tryCurrent(local);
        if (!(q instanceof dev.starbeam.engine.runtime.SealQueryResult.Current c)) {
            return Optional.empty();
        }
        int g = c.groupId();
        if (g < 0) {
            int[] touch = c.groupsTouching();
            if (touch.length != 1) {
                return Optional.empty();
            }
            g = touch[0];
        }
        GroupInfo info = groupInfo(rs, r.id, g);
        if (info == null) {
            return Optional.empty();
        }
        // Do not return a group view if the published state moved on after the point query
        // (the group id/size/verdict could belong to a different partition now).
        if (!rs.quiescent() || rs.runtime().appliedRevision() != c.revision()) {
            return Optional.empty();
        }
        return Optional.of(info);
    }

    @Override
    public List<GroupInfo> groups() {
        List<GroupInfo> out = new ArrayList<>();
        for (StarbeamService.Region r : service.regions()) {
            RegionService rs = r.service;
            // Only quiescent regions expose group verdicts: a backlogged worker or an in-progress
            // resync means the map (and therefore SEALED/OPEN) may lag the real world.
            if (rs == null || rs.engine() == null || rs.runtime() == null || !rs.quiescent()) {
                continue;
            }
            long revBefore = rs.runtime().appliedRevision();
            List<GroupInfo> regionOut = new ArrayList<>();
            synchronized (rs.engine()) {
                for (int g : rs.engine().groupIds()) {
                    GroupInfo gi = groupInfo(rs, r.id, g);
                    if (gi != null) {
                        regionOut.add(gi);
                    }
                }
            }
            // A batch may have been accepted while we held the engine lock (the worker waits for
            // the lock) or been applied right after we released it; discard the snapshot unless the
            // region is still quiescent at the same applied revision, so no stale SEALED verdict
            // escapes through this diagnostics API.
            if (rs.quiescent() && rs.runtime().appliedRevision() == revBefore) {
                out.addAll(regionOut);
            }
        }
        return out;
    }

    private GroupInfo groupInfo(RegionService rs, String regionId, int g) {
        if (g < 0 || rs.engine() == null) {
            return null;
        }
        SealEngine e = rs.engine();
        int size;
        boolean open;
        synchronized (e) {
            if (e.sizeOf(g) <= 0) {
                return null;
            }
            size = e.sizeOf(g);
            open = e.isOpen(g);
        }
        // 1.1 is tree-free: no root/anchor coordinates in the public view.
        return new GroupInfo(regionId, g, open ? SealVerdict.OPEN : SealVerdict.SEALED, size);
    }

    @Override
    public List<RegionInfo> regions() {
        List<RegionInfo> out = new ArrayList<>();
        for (StarbeamService.Region r : service.regions()) {
            out.add(regionInfo(r));
        }
        return out;
    }

    @Override
    public Optional<RegionInfo> regionAt(Location location) {
        StarbeamService.Region r = service.regionAt(location);
        return r == null ? Optional.empty() : Optional.of(regionInfo(r));
    }

    @Override
    public List<RegionInfo> regionsOwnedBy(UUID playerId) {
        List<RegionInfo> out = new ArrayList<>();
        if (playerId == null) {
            return out;
        }
        String want = playerId.toString();
        for (StarbeamService.Region r : service.regions()) {
            if (want.equalsIgnoreCase(r.owner)) {
                out.add(regionInfo(r));
            }
        }
        return out;
    }

    private RegionInfo regionInfo(StarbeamService.Region r) {
        RegionService rs = r.service;
        boolean loaded = rs != null;
        String status = "UNLOADED";
        long rev = 0, epoch = 0;
        int groups = 0, air = 0;
        if (rs != null) {
            StarbeamRuntime rt = rs.runtime();
            status = rt == null ? "STARTING" : rt.status().name();
            rev = rt == null ? 0 : rt.appliedRevision();
            epoch = rt == null ? 0 : rt.epoch();
            if (rs.engine() != null) {
                groups = rs.engine().activeGroups();
                air = rs.engine().aCount();
            } else {
                loaded = false;
            }
        }
        UUID owner = null;
        if (r.owner != null) {
            try {
                owner = UUID.fromString(r.owner);
            } catch (IllegalArgumentException ignored) {
            }
        }
        return new RegionInfo(r.id, r.worldName, r.originX, r.originY, r.originZ,
                r.sizeX, r.sizeY, r.sizeZ, owner, r.islandId, loaded, status, rev, epoch, groups, air);
    }

    @Override
    public RegionInfo loadRegion(String regionId) {
        service.loadRegion(regionId);
        StarbeamService.Region r = service.regionById(regionId);
        return r == null ? null : regionInfo(r);
    }

    @Override
    public RegionInfo saveRegion(String regionId) {
        service.saveRegion(regionId);
        StarbeamService.Region r = service.regionById(regionId);
        return r == null ? null : regionInfo(r);
    }

    @Override
    public List<RegionInfo> saveAllRegions() {
        service.saveAllRegions();
        List<RegionInfo> out = new ArrayList<>();
        for (StarbeamService.Region r : service.regions()) {
            if (r.service != null) {
                out.add(regionInfo(r));
            }
        }
        return out;
    }

    @Override
    public List<RegionInfo> saveRegionsOwnedBy(UUID playerId) {
        service.saveRegionsOwnedBy(playerId);
        List<RegionInfo> out = new ArrayList<>();
        String owner = playerId == null ? null : playerId.toString();
        if (owner == null) {
            return out;
        }
        for (StarbeamService.Region r : service.regions()) {
            if (r.service != null && r.owner != null && r.owner.equalsIgnoreCase(owner)) {
                out.add(regionInfo(r));
            }
        }
        return out;
    }

    @Override
    public RegionInfo unloadRegion(String regionId) {
        service.unloadRegion(regionId);
        StarbeamService.Region r = service.regionById(regionId);
        return r == null ? null : regionInfo(r);
    }

    @Override
    public void registerBlockStateOracle(BlockStateOracle oracle) {
        service.registerBlockStateOracle(oracle);
    }

    @Override
    public void registerBlockStateOracle(BlockStateOracle oracle, int priority) {
        service.registerBlockStateOracle(oracle, priority);
    }

    @Override
    public boolean unregisterBlockStateOracle(BlockStateOracle oracle) {
        return service.unregisterBlockStateOracle(oracle);
    }

    @Override
    public List<BlockStateOracle> blockStateOracles() {
        return service.blockStateOracles();
    }

    @Override
    public boolean isTakeoverMode() {
        return service.takeoverActive();
    }

    @Override
    public long revision() {
        RegionService rs = activeLoaded();
        return rs == null ? -1 : rs.runtime().appliedRevision();
    }

    @Override
    public long epoch() {
        RegionService rs = activeLoaded();
        return rs == null ? -1 : rs.runtime().epoch();
    }

    @Override
    public String status() {
        RegionService rs = activeLoaded();
        return rs == null ? (service.regions().isEmpty() ? "NO_REGION" : "NO_LOADED_REGION")
                : rs.runtime().status().name();
    }

    private RegionService activeLoaded() {
        StarbeamService.Region t = service.testRegion();
        if (t != null && t.service != null && t.service.runtime() != null) {
            return t.service;
        }
        for (StarbeamService.Region r : service.regions()) {
            if (r.service != null && r.service.runtime() != null) {
                return r.service;
            }
        }
        return null;
    }

    private StarbeamRuntime activeRuntime() {
        RegionService rs = activeLoaded();
        return rs == null ? null : rs.runtime();
    }

    @Override
    public void notifyBlockChanged(Location location) {
        if (location == null) {
            return;
        }
        notifyBlocksChanged(List.of(location));
    }

    @Override
    public void notifyBlocksChanged(Collection<Location> locations) {
        if (locations == null || locations.isEmpty() || service.world() == null) {
            return;
        }
        final List<int[]> coords = new ArrayList<>(locations.size());
        final String worldName = service.world().getName();
        for (Location l : locations) {
            if (l != null && l.getWorld() != null && worldName.equals(l.getWorld().getName())) {
                coords.add(new int[]{l.getBlockX(), l.getBlockY(), l.getBlockZ()});
            }
        }
        if (coords.isEmpty()) {
            return;
        }
        // Manager routes by region and ignores coordinates whose region is currently unloaded
        // (an unloaded region is rebuilt from the real world when loaded again). On the main thread
        // the positions join the listener's coalescing pending set, so a backlogged worker never
        // loses them (they are merged and diffed once the region is quiescent).
        plugin.scheduler().run(() -> service.queueWorldSync(coords));
    }

    @Override
    public void requestResync() {
        plugin.scheduler().run(() -> {
            plugin.getLogger().info("API requestResync -> rebuilding loaded region baselines");
            service.rebuildBaseline();
        });
    }

    @Override
    public SealQueryResult awaitCurrent(Location location, long timeoutMs) {
        if (location == null || location.getWorld() == null || service.world() == null) {
            return unavailable("INVALID_LOCATION", activeRuntime(), 0, 0);
        }
        StarbeamService.Region r = service.regionAt(location);
        if (r == null) {
            return unavailable("OUT_OF_DOMAIN", activeRuntime(), 0, 0);
        }
        RegionService rs = r.service;
        if (rs == null || rs.runtime() == null) {
            return pending("REGION_NOT_LOADED", r.id, 0, 0);
        }
        long local = rs.localOf(location.getBlockX(), location.getBlockY(), location.getBlockZ());
        if (local < 0) {
            return unavailable("OUT_OF_DOMAIN", rs.runtime(), 0, 0);
        }
        return convert(rs.runtime().awaitCurrent(local, rs.runtime().epoch(),
                rs.policyVersion(), timeoutMs), rs, r.id);
    }

    private SealQueryResult convert(dev.starbeam.engine.runtime.SealQueryResult q, RegionService rs, String regionId) {
        StarbeamRuntime rt = rs.runtime();
        long applied = rt == null ? 0 : rt.appliedRevision();
        if (q instanceof dev.starbeam.engine.runtime.SealQueryResult.Current c) {
            // 1.1 Current has firstCell (opaque representative) instead of root/anchor; the public
            // result deliberately exposes no tree/representative coordinates.
            return new SealQueryResult("SEALED".equals(c.verdict()) ? SealVerdict.SEALED : SealVerdict.OPEN,
                    c.reason(), c.revision(), c.epoch(), c.observedRevision(), c.requiredRevision(),
                    c.groupId(), c.groupSize(), c.a(), c.barrier(), c.columnMask(), c.allSixHit(),
                    c.groupsTouching());
        }
        if (q instanceof dev.starbeam.engine.runtime.SealQueryResult.Pending p) {
            return new SealQueryResult(SealVerdict.PENDING, p.reason(), applied, p.epoch(),
                    p.observedRevision(), p.requiredRevision(), -1, 0,
                    false, false, 0, false, new int[0]);
        }
        if (q instanceof dev.starbeam.engine.runtime.SealQueryResult.Unavailable u) {
            return new SealQueryResult(SealVerdict.UNAVAILABLE, u.reason(), applied, u.epoch(),
                    u.observedRevision(), u.requiredRevision(), -1, 0,
                    false, false, 0, false, new int[0]);
        }
        return unavailable("INCONSISTENT_SNAPSHOT", rt, 0, 0);
    }

    private SealQueryResult pending(String reason, String regionId, long observed, long required) {
        return new SealQueryResult(SealVerdict.PENDING, reason, 0, 0, observed, required,
                -1, 0, false, false, 0, false, new int[0]);
    }

    private SealQueryResult unavailable(String reason, StarbeamRuntime rt, long observed, long required) {
        long rev = rt == null ? -1 : rt.appliedRevision();
        long ep = rt == null ? -1 : rt.epoch();
        return new SealQueryResult(SealVerdict.UNAVAILABLE, reason, rev, ep, observed, required,
                -1, 0, false, false, 0, false, new int[0]);
    }
}
