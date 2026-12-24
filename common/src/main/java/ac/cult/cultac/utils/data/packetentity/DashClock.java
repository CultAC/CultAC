package ac.cult.cultac.utils.data.packetentity;

import ac.cult.cultac.checks.impl.movement.timer.ItemUseBurst;
import ac.cult.cultac.player.CultPlayer;

/** The client ticks a mount's dash cooldown has counted. */
final class DashClock {
    private final CultPlayer player;
    // The client's clock at the dash.
    private long startedAt;
    private int counted;

    DashClock(CultPlayer player) {
        this.player = player;
    }

    void start() {
        startedAt = Math.max(player.vehicleData.tickClock, player.getPlayerClockAtLeast());
        counted = 0;
    }

    /** Whether the client can have run one more tick by now. */
    boolean hasTimeForTick() {
        long period = ItemUseBurst.periodNanos(player.packetStateData.serverTickRate, false);
        return (counted - 1) * period <= System.nanoTime() - startedAt;
    }

    void count() {
        counted++;
    }
}
