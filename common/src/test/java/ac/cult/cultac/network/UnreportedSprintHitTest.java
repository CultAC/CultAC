package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.SprintingAttacker.TARGET;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * Toggle-sprint mods call LocalPlayer#setSprinting(true) at the start of every client tick while forward is held.
 * Minecraft#tick handles the attack key next, so Player#attack damps X/Z by 0.6 and clears a sprint that
 * LocalPlayer#sendIsSprintingIfNeeded never reported.
 */
class UnreportedSprintHitTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    @Test
    void aFullStrengthHitWithForwardHeldMayDamp() throws Exception {
        for (double damping : new double[] {0.6D, 1.0D}) {
            try (var s = unreported(FORWARD)) {
                s.attack(TARGET);
                PredictionResult hit = s.move(damping);
                assertTrue(exact(hit), damping + ": " + describe(hit));
                assertEquals(0, hit.getSimulationContext().getMinAttackSlow(), describe(hit));
                PredictionResult after = s.move(1.0D);
                assertTrue(exact(after), damping + ": " + describe(after));
                assertEquals(0.0D, s.keepSprint());
            }
        }
    }

    @Test
    void oneAttackDampsOnce() throws Exception {
        try (var s = unreported(FORWARD)) {
            s.attack(TARGET);
            s.attack(TARGET + 1);
            assertRejected(s.move(0.36D), "Strafe");
        }
    }

    @Test
    void theDampingNeedsTheHit() throws Exception {
        try (var s = unreported(FORWARD)) {
            assertRejected(s.move(0.6D), "Strafe");
        }
        try (var s = unreported(FORWARD)) {
            s.attack(TARGET);
            assertTrue(exact(s.move(1.0D)));
            assertRejected(s.move(0.6D), "Strafe");
        }
    }

    @Test
    void theDampingNeedsForward() throws Exception {
        try (var s = unreported(NONE)) {
            s.attack(TARGET);
            assertRejected(s.move(0.6D), "Strafe");
        }
    }

    @Test
    void aServerVelocityIsDampedOnlyWhereTheClientCouldSprint() throws Exception {
        for (int food : new int[] {20, 6}) {
            for (double damping : new double[] {1.0D, 0.6D}) {
                try (var s = unreported(FORWARD)) {
                    s.f.player.food = food;
                    s.velocity(new Vec3(0.4D, 0.36D, -0.8D));
                    s.attack(TARGET);
                    PredictionResult hit = s.move(damping);
                    assertEquals(food > 6 || damping == 1.0D, exact(hit), food + " " + damping + describe(hit));
                }
            }
        }
    }

    @Test
    void aWeakHitDoesNotDamp() throws Exception {
        try (var s = unreported(FORWARD)) {
            s.attack(TARGET);
            assertTrue(exact(s.move(0.6D)));
            s.attack(TARGET);
            assertRejected(s.move(0.6D), "Strafe");
        }
    }

    @Test
    void aReportedSprintAfterItStillHasToDamp() throws Exception {
        try (var s = unreported(FORWARD)) {
            s.attack(TARGET);
            assertTrue(exact(s.move(0.6D)));
            for (int tick = 0; tick < 12; tick++) assertTrue(exact(s.move(1.0D)));
            s.startSprinting();
            assertTrue(exact(s.move(1.0D)));
            s.attack(TARGET);
            PredictionResult kept = s.move(1.0D);
            assertEquals(1, kept.getSimulationContext().getMinAttackSlow(), describe(kept));
            assertTrue(s.keepSprint() > 0, describe(kept));
        }
    }

    private static SprintingAttacker unreported(ServerboundPlayerInput keys) throws Exception {
        SprintingAttacker s = new SprintingAttacker(false);
        // Fast enough that no change of the held input makes up for the damping.
        for (int tick = 0; tick < 12; tick++) assertTrue(exact(s.move(1.0D)));
        s.stopSprinting(keys);
        PredictionResult walking = s.move(1.0D);
        assertTrue(exact(walking), describe(walking));
        return s;
    }
}
