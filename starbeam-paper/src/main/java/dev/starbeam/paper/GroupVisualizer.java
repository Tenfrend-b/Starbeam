package dev.starbeam.paper;

import static dev.starbeam.paper.Messages.tr;

import dev.starbeam.paper.compat.ParticleCompat;
import dev.starbeam.paper.compat.SchedulerCompat;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/**
 * Admin particle visualization for sealed-air groups: every A cell in loaded regions within
 * {@code radius} blocks of an online admin gets one white, stable END_ROD particle at the block
 * centre (x+0.5, y+0.5, z+0.5), refreshed once every 3 seconds (60 ticks). END_ROD with count=1,
 * zero offset and zero speed is the same stable single-point particle AirRide uses for its
 * GlassBounce/slope markers (com.tenfrend.airRide.slope.SlopeService$ParticleBatch).
 * In "ghost" mode, physically enclosed non-A air (see RegionService.auditGlassEnclosure) is marked
 * with red DUST.
 *
 * Usage: /starbeam viz [radius] [seconds] [ghost]   (default 32 blocks, 20 seconds)
 *        /starbeam viz stop
 */
final class GroupVisualizer {
    private static final int MAX_PARTICLES_PER_VIEWER = 20_000;

    private static final class Viewer {
        final Player player;
        final List<int[]> aCells = new ArrayList<>();
        final List<int[]> ghosts = new ArrayList<>();
        boolean truncated;

        Viewer(Player player) {
            this.player = player;
        }
    }

    private final StarbeamPlugin plugin;
    private final StarbeamService service;
    private final SchedulerCompat scheduler;
    private SchedulerCompat.TaskHandle task;
    private String activeDesc = "";

    GroupVisualizer(StarbeamPlugin plugin, StarbeamService service) {
        this.plugin = plugin;
        this.service = service;
        this.scheduler = plugin.scheduler() != null ? plugin.scheduler() : SchedulerCompat.create(plugin);
    }

    String stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        String old = activeDesc;
        activeDesc = "";
        return old.isEmpty() ? tr("viz.stop_none") : tr("viz.stopped", old);
    }

    String start(CommandSender sender, int radius, int seconds, boolean ghosts) {
        stop();
        // Player.spawnParticle has no force flag: clients receive particles within their view range
        // (~32 blocks), so cap the visualization radius to keep all requested points visible.
        int r = Math.max(4, Math.min(32, radius));
        int s = Math.max(2, Math.min(120, seconds));
        List<Player> admins = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.hasPermission("starbeam.admin")) {
                admins.add(p);
            }
        }
        if (sender instanceof Player sp && sp.isOnline() && sp.hasPermission("starbeam.admin") && !admins.contains(sp)) {
            admins.add(sp);
        }
        if (admins.isEmpty()) {
            return tr("viz.no_admin");
        }
        List<Viewer> viewers = new ArrayList<>();
        int totalA = 0, totalGhost = 0;
        for (Player admin : admins) {
            Location loc = admin.getLocation();
            Viewer v = new Viewer(admin);
            collectA(v, loc, r);
            if (ghosts) {
                collectGhosts(v, loc, r);
            }
            viewers.add(v);
            totalA += v.aCells.size();
            totalGhost += v.ghosts.size();
            admin.sendMessage(tr("viz.started_chat", ghosts ? tr("viz.ghost_suffix") : "", r, s));
            for (int i = 0; i < Math.min(3, v.aCells.size()); i++) {
                int[] c = v.aCells.get(i);
                admin.sendMessage(tr("viz.sample", i + 1, c[0], c[1], c[2]));
            }
            if (v.truncated) {
                admin.sendMessage(tr("viz.truncated", MAX_PARTICLES_PER_VIEWER));
            }
        }
        activeDesc = "radius=" + r + "s=" + s + " admins=" + viewers.size()
                + " A-cells=" + totalA + (ghosts ? " ghosts=" + totalGhost : "");
        final long endAt = System.currentTimeMillis() + s * 1000L;
        // Paper/Spigot/Purpur/Bukkit: BukkitScheduler#runTaskTimer; Folia: runAtFixedRate on the
        // global region scheduler. Particle packets are then emitted from each viewer's own region
        // thread (runAtRegion), so Player#spawnParticle is always called on the owning region thread.
        task = scheduler.runTimer(() -> {
            if (System.currentTimeMillis() >= endAt) {
                stop();
                return;
            }
            for (Viewer v : viewers) {
                if (!v.player.isOnline()) {
                    continue;
                }
                Location pl = v.player.getLocation();
                if (pl.getWorld() == null) {
                    continue;
                }
                scheduler.runAtRegion(pl.getWorld(), pl.getBlockX(), pl.getBlockZ(), () -> emitParticles(v));
            }
        }, 1L, 60L); // refresh each particle once every 3 seconds
        return tr("viz.start", viewers.size(), r, s, totalA, ghosts ? (" redGhost=" + totalGhost) : "");
    }

    /** Emits one refresh of a viewer's particles; on Folia runs on the player's region thread. */
    private void emitParticles(Viewer v) {
        if (!v.player.isOnline()) {
            return;
        }
        for (int[] c : v.aCells) {
            // Stable single white point, matching AirRide's SlopeService particle batch:
            // END_ROD, count=1, offset 0, speed 0. Use END_ROD instead of WHITE_ASH (basalt
            // delta ambient particles drift and cannot be attributed to one block).
            v.player.spawnParticle(Particle.END_ROD,
                    c[0] + 0.5, c[1] + 0.5, c[2] + 0.5, 1, 0.0, 0.0, 0.0, 0.0);
        }
        if (!v.ghosts.isEmpty()) {
            // REDSTONE was renamed to DUST in 1.20.5; ParticleCompat picks whichever
            // constant the running server's API provides (1.20.1/1.20.4 vs 1.20.6+/26.x).
            Particle redDust = ParticleCompat.redDust();
            if (redDust != null) {
                Particle.DustOptions red = new Particle.DustOptions(Color.RED, 1.25f);
                for (int[] c : v.ghosts) {
                    v.player.spawnParticle(redDust,
                            c[0] + 0.5, c[1] + 0.5, c[2] + 0.5, 1, 0.0, 0.0, 0.0, 0.0, red);
                }
            }
        }
    }

    private void collectA(Viewer v, Location center, int radius) {
        int cx = center.getBlockX(), cy = center.getBlockY(), cz = center.getBlockZ();
        long r2 = (long) radius * radius;
        for (StarbeamService.Region region : service.regions()) {
            RegionService rs = region.service;
            if (rs == null || !rs.ready()) {
                continue;
            }
            synchronized (rs.engine()) {
                for (int g : rs.engine().groupIds()) {
                    rs.engine().forEachMember(g, p -> {
                        int wx = dev.starbeam.engine.BinaryStarMap.px(p) + region.originX;
                        int wy = dev.starbeam.engine.BinaryStarMap.py(p) + region.originY;
                        int wz = dev.starbeam.engine.BinaryStarMap.pz(p) + region.originZ;
                        long dx = wx - cx, dy = wy - cy, dz = wz - cz;
                        if (dx * dx + dy * dy + dz * dz <= r2) {
                            if (v.aCells.size() < MAX_PARTICLES_PER_VIEWER) {
                                v.aCells.add(new int[]{wx, wy, wz});
                            } else {
                                v.truncated = true;
                            }
                        }
                        return true;
                    });
                }
            }
        }
    }

    private void collectGhosts(Viewer v, Location center, int radius) {
        StarbeamService.Region region = service.regionAt(center);
        if (region == null || region.service == null || !region.service.ready()) {
            return;
        }
        RegionService.GlassAudit audit = region.service.auditGlassEnclosure(
                center.getBlockX(), center.getBlockY(), center.getBlockZ(), radius);
        HashSet<Long> seen = new HashSet<>();
        // Only cells that are physically enclosed (flood fill cannot reach them) but are not A.
        // bbox-exterior air is intentionally not highlighted: a rectangular bbox of a non-box
        // glass house contains ordinary outside air.
        for (int[] p : audit.ghostAir) {
            long key = PlacementPerfTracker.key(p[0], p[1], p[2]);
            if (seen.add(key)) {
                v.ghosts.add(new int[]{p[0], p[1], p[2]});
            }
        }
    }
}
