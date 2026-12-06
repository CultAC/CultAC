package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.anticheat.NettyScheduler;
import ac.cult.cultac.utils.data.SetBackData;
import ac.cult.cultac.utils.data.TransactionVel;
import ac.cult.cultac.utils.math.Vec3;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * Knockbacks arriving one after another age from the oldest the client has not proven: a later knockback does not
 * restart the wait for an earlier one.
 */
class RepeatedKnockbackLatencyTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final Vec3 STANDING = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final long MS = TimeUnit.MILLISECONDS.toNanos(1);
    /** max-knockback-ping-ms and the watchdog's 50 ms margin. */
    private static final int LIMIT_MS = 1_050;

    @Test
    void knockbacksLeftUnprovenAreSetBackOnceTheFirstPassesTheLimit() throws Exception {
        for (int gapMs : new int[] {1_000, 900, 500}) {
            try (var f = standing()) {
                long start = System.nanoTime();
                long firstSetback = -1;
                int setbacks = 0;
                SetBackData seen = null;
                long nextHit = start;
                for (long now = start; now <= start + 15_000 * MS; now += 60 * MS) {
                    while (nextHit <= now) {
                        hit(f, nextHit);
                        nextHit += gapMs * MS;
                    }
                    f.player.checkManager.getSimulationProcessor().getLastMovementTime().add(now - 10 * MS);
                    watchdog(f, now);
                    SetBackData required = f.player.getSetbackTeleportUtil().getRequiredSetBack();
                    if (required != null && required != seen) {
                        setbacks++;
                        if (firstSetback < 0) firstSetback = (now - start) / MS;
                    }
                    seen = required;
                }
                assertEquals(1, setbacks, gapMs + " ms apart");
                assertTrue(firstSetback >= LIMIT_MS && firstSetback < LIMIT_MS + 60, gapMs + " ms: " + firstSetback);
            }
        }
    }

    /**
     * A mount the client proved drops the player's own velocities that follow it (Entity#rideTick zeroes them); the
     * bound does not age one the engine no longer holds, however long its ping stays unanswered.
     */
    @Test
    void aVelocityTheMountDropsIsNotAged() throws Exception {
        try (var f = standing()) {
            long start = System.nanoTime();
            hit(f, start);
            f.player.checkManager.getKnockbackHandler().clearVelocitiesFromSourceEntity(f.player.entityID);
            int setbacks = 0;
            for (long now = start; now <= start + 5_000 * MS; now += 60 * MS) {
                f.player.checkManager.getSimulationProcessor().getLastMovementTime().add(now - 10 * MS);
                SetBackData before = f.player.getSetbackTeleportUtil().getRequiredSetBack();
                watchdog(f, now);
                if (f.player.getSetbackTeleportUtil().getRequiredSetBack() != before) setbacks++;
            }
            assertEquals(0, setbacks);
        }
    }

    /** A knockback sent at {@code sentAt} and its trailing ping; the ping's transaction. */
    private static int hit(JavaTickFixture f, long sentAt) throws Exception {
        int proof = f.velocity(new Vec3(0.3, 0.4, 0));
        TransactionVel sent = f.player.checkManager.getKnockbackHandler().lastSent;
        assertNotNull(sent);
        for (Field field : TransactionVel.class.getDeclaredFields()) {
            if (!field.getName().equals("sentAt")) continue;
            field.setAccessible(true);
            field.setLong(sent, sentAt);
        }
        return Math.max(proof, sent.getProofTransaction());
    }

    private static JavaTickFixture standing() throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        f.player.nettyScheduler.removeScheduler();
        f.place(STANDING, Vec3.ZERO);
        f.input(NONE);
        assertTrue(exact(f.tick(STANDING, true)));
        return f;
    }

    private static void watchdog(JavaTickFixture f, long now) throws Exception {
        Method knockback = NettyScheduler.class.getDeclaredMethod("watchdogKnockbackLatency", long.class);
        knockback.setAccessible(true);
        knockback.invoke(f.player.nettyScheduler, now);
        f.fixture.channel.runPendingTasks();
    }
}
