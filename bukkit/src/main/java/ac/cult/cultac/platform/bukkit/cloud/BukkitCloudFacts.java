package ac.cult.cultac.platform.bukkit.cloud;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.cloud.CloudCapture;
import ac.cult.cultac.cloud.CloudService;
import ac.cult.cultac.cloud.SegmentBinder;
import ac.cult.cultac.cloud.bans.reports.BanReporter;
import ac.cult.cultac.platform.api.scheduler.PlatformScheduler;
import ac.cult.cultac.platform.bukkit.BukkitRuntimeRegistrations;
import ac.cult.cultac.platform.bukkit.entity.BukkitCultEntity;
import ac.cult.cultac.platform.bukkit.player.BukkitPlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.grim.grimac.api.plugin.GrimPlugin;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

/**
 * The upload's server side while it is on: binds every capture segment to this server, and reads each player's facts
 * on the thread that owns them a tick after they join, once join handlers have set them, and sends them to their
 * capture. Tasks go through the platform scheduler: Folia rejects Bukkit's legacy scheduler outright.
 */
public final class BukkitCloudFacts implements Listener {
    private static @Nullable BukkitCloudFacts running;

    private final Plugin plugin;
    private final GrimPlugin owner;
    private final PlatformScheduler scheduler;

    private BukkitCloudFacts(Plugin plugin, GrimPlugin owner, PlatformScheduler scheduler) {
        this.plugin = plugin;
        this.owner = owner;
        this.scheduler = scheduler;
    }

    /** The upload turned on: segments bind here, and the server's facts and every online player's are read. */
    public static void turnedOn(Plugin plugin) {
        turnedOn(plugin, CultAPI.INSTANCE.getGrimPlugin(), CultAPI.INSTANCE.getScheduler());
    }

    static synchronized void turnedOn(Plugin plugin, GrimPlugin owner, PlatformScheduler scheduler) {
        BukkitCloudFacts facts = running;
        if (facts == null) {
            BukkitCloudFacts created = new BukkitCloudFacts(plugin, owner, scheduler);
            running = facts = created;
            BanReporter.plugins(ServerBanList.look());
            CloudCapture.segmentBinder((player, bind, playing) -> {
                String name = CloudService.ownServerName();
                if (name != null) bind.accept(name);
            });
            scheduler
                    .getGlobalRegionScheduler()
                    .run(owner, () -> BukkitRuntimeRegistrations.registerEvents(created, plugin));
        }
        BukkitCloudFacts reading = facts;
        scheduler.getGlobalRegionScheduler().run(owner, () -> {
            CultAPI.INSTANCE.getPlatformServer().cloudFacts();
            reading.readOnline();
        });
    }

    /** The upload turned off: no segment binds and no join is read. */
    public static synchronized void turnedOff() {
        BukkitCloudFacts facts = running;
        if (facts == null) return;
        running = null;
        CloudCapture.segmentBinder(SegmentBinder.NONE);
        facts.scheduler.getGlobalRegionScheduler().run(facts.owner, () -> HandlerList.unregisterAll(facts));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        if (!CloudService.enabled()) return;
        Player joined = event.getPlayer();
        UUID id = joined.getUniqueId();
        scheduler.getEntityScheduler().execute(new BukkitCultEntity(joined), owner, () -> read(id), null, 1);
    }

    /** Each online player's facts are read on the thread that owns that player. */
    private void readOnline() {
        if (!CloudService.enabled()) return;
        for (Player online : Bukkit.getOnlinePlayers()) {
            UUID id = online.getUniqueId();
            scheduler.getEntityScheduler().run(new BukkitCultEntity(online), owner, () -> read(id), null);
        }
    }

    private static void read(UUID id) {
        CultPlayer player = CultAPI.INSTANCE.getPlayerDataManager().getPlayer(id);
        if (player == null) return;
        var platform = player.platformPlayer != null ? player.platformPlayer : player.user.getPlayer();
        if (platform instanceof BukkitPlatformPlayer bukkit && bukkit.readCloudFacts()) {
            CloudCapture.factsChanged(player);
        }
    }
}
