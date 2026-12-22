package ac.cult.cultac.companion.bridge;

import ac.cult.cultac.bridge.protocol.BridgeMessage.ServerStats;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Global-region task, run once a second: publishes server stats on every session, since each proxy reads only its own,
 * and has each player's thread publish any change to that player's facts.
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
        var stats = new ServerStats((float) Bukkit.getTPS()[0]);
        for (BridgeSession session : service.readySessions()) {
            session.send(stats);
            if (session.player instanceof Player player)
                scheduler.player(player, () -> service.sendPlayerFacts(session), null, 1);
        }
    }
}
