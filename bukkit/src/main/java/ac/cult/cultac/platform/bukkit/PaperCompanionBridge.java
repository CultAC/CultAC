package ac.cult.cultac.platform.bukkit;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.companion.bridge.PaperBridge;
import ac.cult.cultac.manager.init.start.StartableInitable;
import ac.cult.cultac.manager.init.stop.StoppableInitable;
import ac.cult.cultac.network.CompanionBridgeSettings;
import ac.cult.cultac.network.UpstreamInspection;

/**
 * The companion bridge for a CultAC Geyser extension in front of this server: the Bedrock sessions it inspects, and
 * which this server leaves to it, get the server actions the companion plugin would give them. Only connections that
 * carried the extension's valid mark are served.
 */
final class PaperCompanionBridge implements StartableInitable, StoppableInitable {
    private volatile PaperBridge bridge;

    @Override
    public void start() {
        byte[] key = CompanionBridgeSettings.backendKey();
        if (key == null) return;
        var loader = CultACBukkitLoaderPlugin.LOADER;
        var scheduler = new PlatformBridgeScheduler(CultAPI.INSTANCE.getScheduler(), CultAPI.INSTANCE.getGrimPlugin());
        var started = PaperBridge.start(loader, scheduler, key, loader.getLogger(), false, false, 0);
        if (started == null) return;
        bridge = started;
        UpstreamInspection.onInspected(connection -> started.attach(connection.channel()));
        // Connections marked before the bridge started.
        for (var connection : CultAPI.INSTANCE.getNetworkManager().connections()) {
            if (connection.inspectedUpstream()) started.attach(connection.channel());
        }
        CompanionBridgeSettings.logEnabled();
    }

    @Override
    public void stop() {
        UpstreamInspection.onInspected(null);
        var running = bridge;
        bridge = null;
        if (running != null) running.stop();
    }
}
