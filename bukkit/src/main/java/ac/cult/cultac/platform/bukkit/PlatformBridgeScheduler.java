package ac.cult.cultac.platform.bukkit;

import ac.cult.cultac.companion.bridge.BridgeScheduler;
import ac.cult.cultac.platform.api.scheduler.PlatformScheduler;
import ac.cult.cultac.platform.api.scheduler.TaskHandle;
import ac.cult.cultac.platform.bukkit.entity.BukkitCultEntity;
import ac.cult.cultac.platform.bukkit.world.BukkitPlatformWorld;
import ac.grim.grimac.api.plugin.GrimPlugin;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

/**
 * The companion bridge's work on CultAC's platform scheduler, so it runs on Folia and stops with its runtime; dropped
 * once the plugin is disabled.
 */
record PlatformBridgeScheduler(PlatformScheduler scheduler, GrimPlugin owner) implements BridgeScheduler {
    @Override
    public void global(Runnable task) {
        if (!CultACBukkitLoaderPlugin.LOADER.isEnabled()) return;
        scheduler.getGlobalRegionScheduler().run(owner, task);
    }

    @Override
    public void player(Player player, Runnable task, @Nullable Runnable retired, long delayTicks) {
        if (!CultACBukkitLoaderPlugin.LOADER.isEnabled()) return;
        TaskHandle scheduled = scheduler
                .getEntityScheduler()
                .runDelayed(new BukkitCultEntity(player), owner, task, retired, delayTicks);
        if (scheduled == null && retired != null) retired.run();
    }

    @Override
    public void region(Location location, Runnable task) {
        if (!CultACBukkitLoaderPlugin.LOADER.isEnabled()) return;
        scheduler
                .getRegionScheduler()
                .execute(
                        owner,
                        new BukkitPlatformWorld(location.getWorld()),
                        location.getBlockX() >> 4,
                        location.getBlockZ() >> 4,
                        task);
    }

    @Override
    public Runnable repeat(Runnable task, long delayTicks, long periodTicks) {
        return scheduler.getGlobalRegionScheduler().runAtFixedRate(owner, task, delayTicks, periodTicks)::cancel;
    }
}
