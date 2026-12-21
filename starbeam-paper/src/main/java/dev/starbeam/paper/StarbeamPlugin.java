package dev.starbeam.paper;

import dev.starbeam.paper.api.StarbeamAPI;
import dev.starbeam.paper.compat.SchedulerCompat;
import dev.starbeam.paper.compat.ServerCompat;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import static dev.starbeam.paper.Messages.tr;

/**
 * Starbeam plugin entry point for the whole Bukkit family (Paper, Spigot, Bukkit/CraftBukkit,
 * Purpur, Folia). The compiled classes only reference the Bukkit/Spigot API; Folia scheduling and
 * Paper-only probes go through {@code dev.starbeam.paper.compat}.
 */
public final class StarbeamPlugin extends JavaPlugin {
    private DomainConfig config;
    private BentoBoxHook bento;
    private StarbeamService service;
    private CoreProtectBridge coreProtect;
    private StarbeamApiImpl api;
    private SchedulerCompat scheduler;

    @Override
    public void onEnable() {
        // Must exist before any component (service/listener/command) can schedule work. On Folia
        // this reflects into GlobalRegionScheduler/AsyncScheduler; elsewhere it is the normal
        // BukkitScheduler. Detection/resolution failures never abort plugin enable.
        scheduler = SchedulerCompat.create(this);
        getLogger().info("Scheduler backend: " + scheduler.describe());
        saveDefaultConfig();
        config = DomainConfig.load(getConfig());
        Messages.init(this, Messages.resolveLanguage(this, config.language));
        bento = new BentoBoxHook();
        service = new StarbeamService(this, config, bento);
        api = new StarbeamApiImpl(this, service);
        getServer().getServicesManager().register(StarbeamAPI.class, api, this, ServicePriority.Normal);
        getLogger().info("Public API registered: dev.starbeam.paper.api.StarbeamAPI (Bukkit ServicesManager)");
        getLogger().info("Starbeam config: " + config.describe());
        getServer().getPluginManager().registerEvents(new StarbeamListener(this, service), this);
        StarbeamCommand cmd = new StarbeamCommand(this, service);
        if (getCommand("starbeam") != null) {
            getCommand("starbeam").setExecutor(cmd);
            getCommand("starbeam").setTabCompleter(cmd);
        }
        if (getServer().getPluginManager().getPlugin("CoreProtect") != null) {
            try {
                coreProtect = new CoreProtectBridge(this, service);
                coreProtect.register();
                getLogger().info("CoreProtect integration registered (async pre-log block events)");
            } catch (Throwable t) {
                getLogger().warning("CoreProtect integration unavailable: " + t);
                coreProtect = null;
            }
        } else {
            getLogger().info("CoreProtect not present; using Bukkit event bridge + commands");
        }
        if (bento.available()) {
            try {
                getServer().getPluginManager().registerEvents(new BentoBoxEvents(this, service), this);
                getLogger().info("BentoBox island lifecycle integration registered (created/reset/deleted -> full baseline rebuild)");
            } catch (Throwable t) {
                getLogger().warning("BentoBox island event integration unavailable: " + t);
            }
        }
        // BentoBox/BSkyBlock worlds are created after plugin enable; wait for the configured world
        // (and the BentoBox island manager) before building the full baseline.
        scheduler.runLater(this::delayedInit, 20L);
    }

    private int initAttempts;

    private void delayedInit() {
        if (service.ready()) {
            return;
        }
        initAttempts++;
        boolean ok;
        try {
            ok = service.init();
        } catch (StarbeamService.RegionLayoutException e) {
            getLogger().severe(tr("plugin.fatal_layout", e.getMessage()));
            if (!ServerCompat.isStopping(getServer())) {
                try {
                    getServer().shutdown();
                } catch (Throwable ignored) {
                }
            }
            return;
        } catch (Throwable t) {
            getLogger().severe("Starbeam init failed: " + t);
            if (initAttempts < 60) {
                scheduler.runLater(this::delayedInit, 20L);
            }
            return;
        }
        if (ok) {
            getLogger().info(tr("plugin.ready", initAttempts, service.statusLine()));
            return;
        }
        if (initAttempts < 60) {
            scheduler.runLater(this::delayedInit, 20L);
        } else {
            getLogger().severe("Starbeam baseline failed after " + initAttempts + " attempts; commands will report not ready");
        }
    }

    @Override
    public void onDisable() {
        if (api != null) {
            getServer().getServicesManager().unregister(StarbeamAPI.class, api);
        }
        if (service != null) {
            try {
                service.shutdown();
            } catch (Throwable t) {
                getLogger().warning("Shutdown failed: " + t);
            }
        }
    }

    public StarbeamService service() {
        return service;
    }

    public DomainConfig domainConfig() {
        return config;
    }

    public CoreProtectBridge coreProtect() {
        return coreProtect;
    }

    /** Shared scheduler adapter (Folia region schedulers or the classic BukkitScheduler). */
    public SchedulerCompat scheduler() {
        return scheduler;
    }
}
