package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/** The piston pass before a travel is judged by the client's ground speed while the context holds no world yet. */
class JavaSpeedBeforeWorldTest {
    @Test
    void theGroundSpeedNeedsNoWorld() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 at = new Vec3(0.5, FLOOR_Y, 0.5);
            f.place(at, new Vec3(0, -0.08 * (double) 0.98F, 0));
            f.player.onGround = f.player.lastOnGround = true;
            PredictionResult rest = f.tick(at, true);
            assertTrue(exact(rest), describe(rest));
            SimulationContext context = rest.getSimulationContext();
            float speed = context.getMoveRelativeSpeed(f.player, true, false, false);
            assertEquals(0.1F, speed, 1.0E-6F);
            context.setWorldData(null);
            assertEquals(speed, context.getMoveRelativeSpeed(f.player, true, false, false));
        }
    }
}
