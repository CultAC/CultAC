package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A flagged move that no setback followed is still the client's move: LivingEntity#travel's next deltaMovement is that
 * move times the friction, whatever the engine had predicted for it.
 */
class RejectedMoveCarryTest {
    private static final double AIR = 0.91F;
    private static final double GROUND = 0.6F * 0.91F;
    /** Below the 0.026 of Player#getFlyingSpeed's sprinting input. */
    private static final double STEP = 0.02;

    @Test
    void anAirborneClientGoesOnFromItsFlaggedMove() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            Fall fall = new Fall(f, 0.2);
            fall.exactTick();
            fall.x += STEP;
            fall.flaggedTick();
            for (int tick = 0; tick < 3; tick++) fall.exactTick();
        }
    }

    @Test
    void aWalkingClientGoesOnFromItsFlaggedMove() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            Vec3 at = new Vec3(0.5, FLOOR_Y, 0.5);
            f.place(at, new Vec3(0.1, 0, 0));
            double x = 0.1 + 0.05;
            at = at.add(x, 0, 0);
            PredictionResult flagged = f.tick(at, true);
            assertTrue(flagged.hasEffectiveFlags(), describe(flagged));
            for (int tick = 0; tick < 3; tick++) {
                x *= GROUND;
                at = at.add(x, 0, 0);
                PredictionResult next = f.tick(at, true);
                assertTrue(exact(next), tick + ": " + describe(next));
            }
        }
    }

    @Test
    void everyFurtherPushFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            Fall fall = new Fall(f, 0.2);
            for (int tick = 0; tick < 5; tick++) {
                fall.x += STEP;
                fall.flaggedTick();
            }
        }
    }

    @Test
    void speedKeptWithoutInputFlagsEveryTick() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            Fall fall = new Fall(f, 0.2);
            fall.exactTick();
            for (int tick = 0; tick < 5; tick++) {
                fall.x = 0.2;
                fall.flaggedTick();
            }
        }
    }

    @Test
    void walkingSpeedKeptWithoutInputFlagsEveryTick() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            Vec3 at = new Vec3(0.5, FLOOR_Y, 0.5);
            f.place(at, new Vec3(0.1, 0, 0));
            at = at.add(0.1, 0, 0);
            PredictionResult first = f.tick(at, true);
            assertTrue(exact(first), describe(first));
            for (int tick = 0; tick < 5; tick++) {
                at = at.add(0.1, 0, 0);
                PredictionResult kept = f.tick(at, true);
                assertTrue(kept.hasEffectiveFlags(), tick + ": " + describe(kept));
            }
        }
    }

    @Test
    void aMoveBeyondOneInputKeepsFlagging() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            Fall fall = new Fall(f, 0.2);
            fall.x += 0.09;
            for (int tick = 0; tick < 3; tick++) fall.flaggedTick();
        }
    }

    @Test
    void aFlaggedVerticalMoveIsNotCarried() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            Fall fall = new Fall(f, 0.0);
            fall.y += 0.05;
            for (int tick = 0; tick < 3; tick++) fall.flaggedTick();
        }
    }

    /** A client falling without input. */
    private static final class Fall {
        private final JavaTickFixture fixture;
        private Vec3 at = new Vec3(0.5, FLOOR_Y + 40, 0.5);
        private double x;
        private double y;

        private Fall(JavaTickFixture fixture, double x) {
            this.fixture = fixture;
            this.x = x;
            fixture.place(at, new Vec3(x, 0, 0));
        }

        private PredictionResult tick() {
            at = at.add(x, y, 0);
            PredictionResult result = fixture.tick(at, false);
            x *= AIR;
            y = (y - 0.08) * (double) 0.98F;
            return result;
        }

        private void exactTick() {
            PredictionResult result = tick();
            assertTrue(exact(result), describe(result));
        }

        private void flaggedTick() {
            PredictionResult result = tick();
            assertTrue(result.hasEffectiveFlags(), describe(result));
        }
    }
}
