package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A 26.3 client stands on a sticky piston that extends and retracts within one client tick. In each of the
 * retraction's two passes PistonMovingBlockEntity#moveCollidedEntities shoves the player down onto the extended base,
 * whose block cuts the shove, and #fixEntityWithinPistonBase lifts it 0.02 over the piston's block. Entity#move zeroes
 * the fall of a cut shove and the lift clears onGround, so the travel after the second pass moves nothing and lands
 * nowhere; the next one falls 0.02 onto the retracted head.
 */
class JavaPistonFlickUnderFeetTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final BlockPos BASE = new BlockPos(0, FLOOR_Y + 1, 0);
    private static final Vec3 ON_THE_PISTON = new Vec3(0.5, FLOOR_Y + 2.0, 0.5);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, true, false);
    private static final Vec3 LIFTED = ON_THE_PISTON.add(0.0, 0.02, 0.0);

    @Test
    void theTravelAfterTheLastLiftIsAirborne() throws Exception {
        try (var f = new JavaTickFixture()) {
            lifted(f);
            assertExact(f.tick(LIFTED, false));
            assertExact(f.tick(ON_THE_PISTON, true));
            assertExact(f.tick(ON_THE_PISTON, true));
        }
    }

    @Test
    void aWalkAfterTheLastLiftIsAirborne() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.input(new ServerboundPlayerInput(false, false, false, false, false, true, false));
            flick(f);
            assertExact(f.tick(LIFTED, false));
            f.input(FORWARD);
            Vec3 at = LIFTED;
            double speed = 0.0;
            for (int tick = 0; tick < 2; tick++) {
                speed = speed * 0.91F + 0.02F * 0.3F * 0.98F;
                at = at.add(0.0, 0.0, speed);
                assertExact(f.tick(at, false));
            }
            speed = speed * 0.91F + 0.02F * 0.3F * 0.98F;
            assertExact(f.tick(at.add(0.0, -0.02, speed), true));
        }
    }

    @Test
    void hoveringAtTheLiftFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            lifted(f);
            assertExact(f.tick(LIFTED, false));
            PredictionResult hover = f.tick(LIFTED, false);
            assertTrue(!exact(hover) || !hover.getFlags().isEmpty(), describe(hover));
        }
    }

    /** The two ticks whose passes lift the player. */
    private static void lifted(JavaTickFixture f) {
        flick(f);
        assertExact(f.tick(LIFTED, false));
        assertExact(f.tick(LIFTED, false));
    }

    /** Both events before one tick. */
    private static void flick(JavaTickFixture f) {
        f.player.compensatedWorld.updateBlock(BASE, piston("up", false));
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(ON_THE_PISTON, new Vec3(0, -0.0784000015258789, 0));
        for (int tick = 0; tick < 3; tick++) assertExact(f.tick(ON_THE_PISTON, true));
        for (int action = 0; action < 2; action++) {
            JavaPistonSlimeLaunchTest.blockEvent(f, BASE, action, Direction.UP.get3DDataValue(), piston("up", false));
        }
    }

    private static int piston(String facing, boolean extended) {
        int state = REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", facing);
        return REGISTRY.with(state, "extended", Boolean.toString(extended));
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
