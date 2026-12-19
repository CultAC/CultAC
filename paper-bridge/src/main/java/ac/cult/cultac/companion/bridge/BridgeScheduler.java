package ac.cult.cultac.companion.bridge;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

/**
 * Where the bridge runs server work. Folia has no main thread and rejects Bukkit's legacy scheduler, so a player's work
 * runs on the thread that owns the player, a block's on the thread that owns its region, and the rest on the global
 * region. Off Folia every one of them is the main thread. Work scheduled once the plugin is disabled is dropped.
 */
public interface BridgeScheduler {
    /** Runs the task on the global region on a later tick. */
    void global(Runnable task);

    /**
     * Runs the task on the thread that owns {@code player} after {@code delayTicks} (at least 1), or {@code retired}
     * instead when the player is removed first, inline when it already is. Either may never run once the plugin stops.
     */
    void player(Player player, Runnable task, @Nullable Runnable retired, long delayTicks);

    /** Runs the task on the thread that owns {@code location}'s region on a later tick. */
    void region(Location location, Runnable task);

    /** Runs the task on the global region every {@code periodTicks} after {@code delayTicks}; the result cancels it. */
    Runnable repeat(Runnable task, long delayTicks, long periodTicks);

    /** Paper's region-aware schedulers, owned by {@code plugin}. */
    static BridgeScheduler paper(Plugin plugin) {
        return new BridgeScheduler() {
            @Override
            public void global(Runnable task) {
                if (plugin.isEnabled()) Bukkit.getGlobalRegionScheduler().execute(plugin, task);
            }

            @Override
            public void player(Player player, Runnable task, @Nullable Runnable retired, long delayTicks) {
                if (!plugin.isEnabled()) return;
                if (!player.getScheduler().execute(plugin, task, retired, delayTicks) && retired != null) retired.run();
            }

            @Override
            public void region(Location location, Runnable task) {
                if (plugin.isEnabled()) Bukkit.getRegionScheduler().execute(plugin, location, task);
            }

            @Override
            public Runnable repeat(Runnable task, long delayTicks, long periodTicks) {
                return Bukkit.getGlobalRegionScheduler()
                        .runAtFixedRate(plugin, scheduled -> task.run(), delayTicks, periodTicks)::cancel;
            }
        };
    }
}
