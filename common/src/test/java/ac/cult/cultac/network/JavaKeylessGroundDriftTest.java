package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/** A client on stone holding no key slows by ground friction alone when no entity overlaps it. */
class JavaKeylessGroundDriftTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final Vec3 GROUND = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final double STANDING_Y = (0 - 0.08) * 0.98F;
    private static final double GROUND_FRICTION = 0.6F * 0.91F;
    private static final double WALK_STEP = (double) 0.98F * (double) (0.1F * (0.21600002F / (0.6F * 0.6F * 0.6F)));
    private static final Vec3 STEADY = new Vec3(0.01212909610919155, 0, -0.003022728009732134);
    private static final Vec3 RELEASED = new Vec3(0.01225141876069813, 0, -0.030254555917167636);

    @Test
    void aKeylessDriftThatKeepsItsSpeedFlags() throws Exception {
        try (var f = onGround(new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11), STEADY)) {
            assertDriftFlags(f, STEADY);
        }
    }

    @Test
    void aKeylessDriftThatKeepsItsSpeedFlagsOn26_3() throws Exception {
        try (var f = onGround(new JavaTickFixture(), STEADY)) {
            assertDriftFlags(f, STEADY);
        }
    }

    @Test
    void aKeylessDecaySlowerThanFrictionFlags() throws Exception {
        try (var f = onGround(new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11), RELEASED)) {
            assertDriftFlags(f, RELEASED);
        }
    }

    @Test
    void aKeylessSlideSlowsByFriction() throws Exception {
        try (var f = onGround(new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11), RELEASED)) {
            Vec3 move = RELEASED;
            Vec3 at = GROUND;
            for (int tick = 0; tick < 4; tick++) {
                at = at.add(move);
                assertExact(f.tick(at, true));
                move = move.multiply(GROUND_FRICTION, 0, GROUND_FRICTION);
            }
        }
    }

    @Test
    void aPressAfterAReleaseMovesByFrictionAndInput() throws Exception {
        try (var f = released()) {
            Vec3 at = GROUND.add(0, 0, WALK_STEP + WALK_STEP * GROUND_FRICTION);
            double z = WALK_STEP * GROUND_FRICTION * GROUND_FRICTION + WALK_STEP;
            assertExact(f.tick(at.add(0, 0, z), true));
        }
    }

    @Test
    void aPressAfterAReleaseWithAPushAlongTheLastMoveFlags() throws Exception {
        try (var f = released()) {
            double slid = WALK_STEP * GROUND_FRICTION;
            Vec3 at = GROUND.add(0, 0, WALK_STEP + slid);
            double z = pushed(slid) + WALK_STEP;
            assertFlagged(f.tick(at.add(0, 0, z), true));
        }
    }

    /** A 1.21.11 client that walked forward for a tick and released its keys for the next. */
    private static JavaTickFixture released() throws Exception {
        JavaTickFixture f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
        f.place(GROUND, new Vec3(0, STANDING_Y, 0));
        f.input(FORWARD);
        Vec3 at = GROUND.add(0, 0, WALK_STEP);
        assertExact(f.tick(at, true));
        f.input(NONE);
        assertExact(f.tick(at.add(0, 0, WALK_STEP * GROUND_FRICTION), true));
        f.input(FORWARD);
        return f;
    }

    private static JavaTickFixture onGround(JavaTickFixture f, Vec3 move) {
        f.place(GROUND, new Vec3(move.x, STANDING_Y, move.z));
        f.input(NONE);
        return f;
    }

    /** The first move carries {@code first}; each later one adds Entity#push along the last move to its friction. */
    private static void assertDriftFlags(JavaTickFixture f, Vec3 first) throws Exception {
        Vec3 move = first;
        Vec3 at = GROUND.add(move);
        assertExact(f.tick(at, true));
        move = new Vec3(pushedAxis(move.x, move), 0, pushedAxis(move.z, move));
        assertFlagged(f.tick(at.add(move), true));
    }

    private static double pushed(double z) {
        return pushedAxis(z, new Vec3(0, 0, z));
    }

    private static double pushedAxis(double axis, Vec3 move) {
        double absMax = Math.max(Math.abs(move.x), Math.abs(move.z));
        double root = Math.sqrt(absMax);
        double scale = Math.min(1.0D, 1.0D / root);
        return axis * GROUND_FRICTION + axis / root * scale * 0.05F;
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }

    private static void assertFlagged(PredictionResult result) {
        assertFalse(result.getFlags().isEmpty(), describe(result));
    }
}
