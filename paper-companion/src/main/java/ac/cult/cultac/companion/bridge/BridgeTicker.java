package ac.cult.cultac.companion.bridge;

import ac.cult.cultac.bridge.protocol.BridgeMessage.ServerStats;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Global-region task, run once a second: publishes server stats, and has each player's thread publish any change to
 * that player's facts.
 */
final class BridgeTicker implements Runnable {
    private final BridgeService service;
    private final BridgeScheduler scheduler;

    BridgeTicker(BridgeService service, BridgeScheduler scheduler) {
        this.service = service;
        this.scheduler = scheduler;
    }

    @Override
    public void run() {
        for (BridgeSession session : service.readySessions()) {
            if (session.player instanceof Player player)
                scheduler.player(player, () -> service.sendPlayerFacts(session), null, 1);
        }
        BridgeSession session = service.anySession();
        if (session != null) session.send(new ServerStats((float) Bukkit.getTPS()[0]));
    }
}
