package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A client walks past the floor's edge at +x and presses shift on the tick it starts to fall.
 * Player#maybeBackOffFromEdge holds its whole horizontal move, and deltaMovement keeps the input of that tick, which
 * some clients slow by the shift key already. The next tick shows which one the client kept.
 */
class JavaSneakEdgeEarlySlowTest {
    private static final ServerboundPlayerInput WALK =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput WALK_SNEAK =
            new ServerboundPlayerInput(true, false, false, false, false, true, false);
    private static final double FRICTION = 0.6F * 0.91F;
    private static final double SNEAKING = 0.3F;
    private static final double WALKING = (double) 0.98F * (double) 0.1F;
    private static final double STEADY = WALKING / (1.0 - FRICTION) * FRICTION;
    private static final double AIR = (double) (0.98F * 0.3F) * (double) 0.02F;
    private static final double FALL = -0.0784000015258789;
    private static final double START_X = 9.2;
    private static final double HELD_X = START_X + STEADY + WALKING;

    @ParameterizedTest
    @ValueSource(doubles = {1.0, SNEAKING})
    void fallingOnWithEitherInputOfTheHeldTickIsExact(double multiplier) throws Exception {
        try (var f = held()) {
            double delta = (STEADY + WALKING * multiplier) * FRICTION + AIR;
            for (int tick = 0; tick < 3; tick++) {
                PredictionResult result = fall(f, tick, delta);
                assertTrue(exact(result), "tick " + tick + " " + describe(result));
            }
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = {0.0, 0.6, 1.3})
    void fallingOnWithAnyOtherInputOfTheHeldTickFlags(double multiplier) throws Exception {
        try (var f = held()) {
            PredictionResult result = fall(f, 0, (STEADY + WALKING * multiplier) * FRICTION + AIR);
            assertFalse(exact(result), describe(result));
        }
    }

    private static JavaTickFixture start() throws Exception {
        var f = new JavaTickFixture();
        f.player.xRot = -90.0F;
        f.place(new Vec3(START_X, FLOOR_Y, 0.5), new Vec3(STEADY, FALL, 0.0));
        f.input(WALK);
        return f;
    }

    private static JavaTickFixture held() throws Exception {
        var f = start();
        PredictionResult past = f.tick(new Vec3(HELD_X, FLOOR_Y, 0.5), true);
        assertTrue(exact(past), "past the edge " + describe(past));
        f.input(WALK_SNEAK);
        PredictionResult press = f.tick(new Vec3(HELD_X, FLOOR_Y + FALL, 0.5), false);
        assertTrue(exact(press), "press " + describe(press));
        return f;
    }

    private static PredictionResult fall(JavaTickFixture f, int tick, double delta) {
        double x = HELD_X;
        double y = FLOOR_Y + FALL;
        double dy = FALL;
        double dx = delta;
        for (int i = 0; i <= tick; i++) {
            if (i > 0) dx = dx * 0.91F + AIR;
            dy = (dy - 0.08) * 0.98F;
            x += dx;
            y += dy;
        }
        return f.tick(new Vec3(x, y, 0.5), false);
    }
}
