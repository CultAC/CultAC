package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.utils.anticheat.NettyScheduler;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;

/** A watchdog fire the scheduler treats as idle is one whose tick would have changed nothing. */
class SetbackWatchdogTest {

    @Test
    void aRecentMovementWithoutKnockbackIsIdleAndAStalledOneIsNot() throws Exception {
        Method idle = NettyScheduler.class.getDeclaredMethod("idle", long.class);
        idle.setAccessible(true);
        try (var f = new JavaTickFixture()) {
            f.player.nettyScheduler.removeScheduler();
            long now = System.nanoTime();
            var movementTimes = f.player.checkManager.getSimulationProcessor().getLastMovementTime();
            assertTrue((boolean) idle.invoke(f.player.nettyScheduler, now), "no movement yet");
            movementTimes.add(now - 10_000_000L);
            assertTrue((boolean) idle.invoke(f.player.nettyScheduler, now));
            assertFalse((boolean) idle.invoke(f.player.nettyScheduler, now + 6_000_000_000L));
        }
    }
}
