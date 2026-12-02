package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.RESTING_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * Entity#collide clips gravity against the floor under the feet: a player standing on a floor ends each tick on its
 * top, never inside it.
 */
class JavaFloorCollisionTest {
    private static final int STONE_SLAB =
            DataTables.defaults().registry().block("minecraft:stone_slab").defaultState();
    private static final int STONE = DataTables.defaults().registry().block("minecraft:stone").defaultState();
    private static final float GROUND_FRICTION = 0.6F * 0.91F;
    private static final float AIR_FRICTION = 0.91F;
    private static final int DIRT_PATH =
            DataTables.defaults().registry().block("minecraft:dirt_path").defaultState();

    @Test
    void standingOnAFullBlockStaysOnItsTop() throws Exception {
        try (var f = new JavaTickFixture()) {
            standOn(f, FLOOR_Y);
            assertExact(f.tick(at(FLOOR_Y), true));
        }
    }

    @Test
    void aFallIntoAFullBlockFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            standOn(f, FLOOR_Y);
            assertRejected(f.tick(at(FLOOR_Y + RESTING_Y), false), "VerticalOffset");
        }
    }

    @Test
    void aFallIntoAFullBlockClaimingGroundFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            standOn(f, FLOOR_Y);
            assertRejected(f.tick(at(FLOOR_Y + RESTING_Y), true), "VerticalOffset");
        }
    }

    @Test
    void aFallIntoAFullBlockFlags1_21_11() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            standOn(f, FLOOR_Y);
            assertRejected(f.tick(at(FLOOR_Y + RESTING_Y), false), "VerticalOffset");
        }
    }

    @Test
    void standingOnASlabStaysOnItsTop() throws Exception {
        try (var f = new JavaTickFixture()) {
            double top = onBlock(f, STONE_SLAB, 0.5);
            assertExact(f.tick(at(top), true));
        }
    }

    @Test
    void aFallIntoASlabFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            double top = onBlock(f, STONE_SLAB, 0.5);
            assertRejected(f.tick(at(top + RESTING_Y), false), "VerticalOffset");
        }
    }

    @Test
    void aFallIntoASlabFlags1_21_11() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            double top = onBlock(f, STONE_SLAB, 0.5);
            assertRejected(f.tick(at(top + RESTING_Y), false), "VerticalOffset");
        }
    }

    @Test
    void standingOnAPathStaysOnItsTop() throws Exception {
        try (var f = new JavaTickFixture()) {
            double top = onBlock(f, DIRT_PATH, 0.9375);
            assertExact(f.tick(at(top), true));
        }
    }

    @Test
    void aFallIntoAPathFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            double top = onBlock(f, DIRT_PATH, 0.9375);
            assertRejected(f.tick(at(top + RESTING_Y), false), "VerticalOffset");
        }
    }

    @Test
    void aFallOntoAFullBlockLandsOnItsTop() throws Exception {
        try (var f = new JavaTickFixture()) {
            double y = FLOOR_Y + 1.0;
            double motion = RESTING_Y;
            f.place(at(y), new Vec3(0.0, motion, 0.0));
            while (y + motion > FLOOR_Y) {
                y += motion;
                assertExact(f.tick(at(y), false));
                motion = (motion - 0.08) * (double) 0.98F;
            }
            assertExact(f.tick(at(FLOOR_Y), true));
            assertExact(f.tick(at(FLOOR_Y), true));
        }
    }

    @Test
    void walkingOffASlabEdgeFallsOntoTheFloor() throws Exception {
        try (var f = new JavaTickFixture()) {
            double top = onBlock(f, STONE_SLAB, 0.5);
            f.pongThrough(f.velocity(new Vec3(0.5, 0.0, 0.0)));
            double x = 0.5;
            double y = top;
            double dx = 0.5;
            double dy = 0.0;
            boolean onGround = true;
            for (int tick = 0; tick < 12; tick++) {
                // LivingEntity#aiStep zeroes a horizontal motion under 0.003.
                if (Math.abs(dx) < 0.003) dx = 0.0;
                // Entity#collide moves along Y first, against the shapes under the box where the tick starts.
                double floor = x - 0.3 < 1.0 ? top : FLOOR_Y;
                boolean landed = dy < 0.0 && y + dy <= floor;
                double moved = landed ? floor - y : dy;
                float friction = onGround ? GROUND_FRICTION : AIR_FRICTION;
                x += dx;
                y = landed ? floor : y + dy;
                assertExact(f.tick(new Vec3(x, y, 0.5), landed));
                dx *= friction;
                dy = ((landed ? 0.0 : moved) - 0.08) * (double) 0.98F;
                onGround = landed;
            }
            assertTrue(y == FLOOR_Y, "the walk ends on the floor at " + y);
        }
    }

    @Test
    void aRiseUnderACeilingStopsAtIt() throws Exception {
        try (var f = new JavaTickFixture()) {
            standOn(f, FLOOR_Y);
            ceiling(f);
            f.pongThrough(f.velocity(new Vec3(0.0, 0.42, 0.0)));
            assertExact(f.tick(at(FLOOR_Y + 0.2), false));
        }
    }

    /** A stone block whose bottom is 0.2 above the head of a player standing on the floor. */
    private static void ceiling(JavaTickFixture f) {
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 2, 0), STONE);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static Vec3 at(double y) {
        return new Vec3(0.5, y, 0.5);
    }

    private static void standOn(JavaTickFixture f, double y) {
        f.place(at(y), new Vec3(0.0, RESTING_Y, 0.0));
        assertExact(f.tick(at(y), true));
    }

    /** Stands on {@code state} at the origin, a block of {@code height} on the floor; returns its top. */
    private static double onBlock(JavaTickFixture f, int state, double height) {
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), state);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        double top = FLOOR_Y + height;
        f.place(at(top), new Vec3(0.0, RESTING_Y, 0.0));
        assertExact(f.tick(at(top), true));
        return top;
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
