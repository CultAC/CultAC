package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.utils.math.Vec3;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ClientTickEndTimeoutTest {
    private static final long MINUTE = TimeUnit.SECONDS.toNanos(60);
    private static final Vec3 STANDING = new Vec3(0.5, FLOOR_Y, 0.5);

    @Test
    void aLongStallClosesOnlyOneTickAndDoesNotCatchUp() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.nettyScheduler.removeScheduler();
            f.place(STANDING, Vec3.ZERO);
            f.tick(STANDING, true);
            f.player.clientTickEndTimeout.onTickEnd(0);
            long ticks = f.player.packetStateData.acceptedClientTick;

            f.player.clientTickEndTimeout.poll(100 * MINUTE);
            f.player.clientTickEndTimeout.poll(100 * MINUTE);

            assertEquals(ticks + 1, f.player.packetStateData.acceptedClientTick);
            assertFalse(f.player.clientTickEndTimeout.needsPoll(101 * MINUTE - 1));
        }
    }

    @Test
    void aRealTickEndRestartsTheDeadline() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.nettyScheduler.removeScheduler();
            f.place(STANDING, Vec3.ZERO);
            f.player.clientTickEndTimeout.onTickEnd(System.nanoTime() - MINUTE);
            f.tickEnd();
            long now = System.nanoTime();
            long ticks = f.player.packetStateData.acceptedClientTick;

            f.player.clientTickEndTimeout.poll(now + TimeUnit.SECONDS.toNanos(59));
            assertEquals(ticks, f.player.packetStateData.acceptedClientTick);
            f.player.clientTickEndTimeout.poll(now + MINUTE);
            assertEquals(ticks + 1, f.player.packetStateData.acceptedClientTick);
        }
    }

    @Test
    void answeringTransactionsDoesNotPostponeRecovery() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.player.nettyScheduler.removeScheduler();
            f.place(STANDING, Vec3.ZERO);
            f.tick(STANDING, true);
            f.player.clientTickEndTimeout.onTickEnd(0);
            long ticks = f.player.packetStateData.acceptedClientTick;

            f.pongThrough(f.player.sendTrailingTransaction());
            f.player.clientTickEndTimeout.poll(MINUTE);

            assertEquals(ticks + 1, f.player.packetStateData.acceptedClientTick);
        }
    }
}
