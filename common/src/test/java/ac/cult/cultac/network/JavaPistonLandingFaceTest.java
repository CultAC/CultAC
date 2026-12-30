package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A crouching 26.3 client stands with its box 0.01 past the face a west piston head reaches on its second pass, then
 * walks into the head. PistonMovingBlockEntity#moveCollidedEntities shoves the box the travel left back to 0.01 past
 * that face, so the packet reports the position the tick started from while Entity#deltaMovement keeps the travel.
 */
class JavaPistonLandingFaceTest {
    private static final ServerboundPlayerInput SHIFT =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final ServerboundPlayerInput LEFT_SHIFT =
            new ServerboundPlayerInput(false, false, true, false, false, true, false);
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final double HALF_WIDTH = 0.6F / 2.0F;
    // LocalPlayer#modifyInput: the left key's strafe, scaled by 0.98F and the 0.3 sneaking speed; +X at yaw 0.
    private static final double SNEAK_LEFT = 1.0F * 0.98F * 0.3F;
    private static final double GROUND_FRICTION = 0.6F * 0.91F;
    /** The head's face after its second pass, and 0.01 past it the box's maxX a shove leaves. */
    private static final double FACE = 0.0D;

    private static final double LANDED = FACE - 0.01 - HALF_WIDTH;

    @Test
    void aTravelShovedBackToItsStartCarriesItsInput() throws Exception {
        try (var f = new JavaTickFixture()) {
            fire(f);
            f.input(LEFT_SHIFT);
            assertExact(f.tick(new Vec3(LANDED, FLOOR_Y, 0.5), false));

            // The shove cleared Entity#onGround: the air input adds to the kept ground travel, and the head stops it.
            assertExact(f.tick(new Vec3(FACE - HALF_WIDTH, FLOOR_Y, 0.5), true));
        }
    }

    @Test
    void unslowedInputAfterTheShoveStillFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            fire(f);
            f.input(LEFT_SHIFT);
            assertExact(f.tick(new Vec3(LANDED, FLOOR_Y, 0.5), false));
            double carried = SNEAK_LEFT * 0.1F * GROUND_FRICTION;
            double unslowed = 0.98F * 0.02F;
            // Away from the head along Z, where nothing clips the unslowed air input.
            assertRejected(
                    f.tick(new Vec3(LANDED + Math.min(carried, 0.01), FLOOR_Y, 0.5 + unslowed), true), "NoSneakSlow");
        }
    }

    @Test
    void standingOnTheFaceWithoutInputCarriesNothing() throws Exception {
        try (var f = new JavaTickFixture()) {
            fire(f);
            assertExact(f.tick(new Vec3(LANDED, FLOOR_Y, 0.5), true));
            // No travel reached the head, so no velocity carries the box to it.
            PredictionResult carried = f.tick(new Vec3(FACE - HALF_WIDTH, FLOOR_Y, 0.5), true);
            assertTrue(!exact(carried), describe(carried));
        }
    }

    @Test
    void aSnapOntoTheFaceFromOutsideTheSweepStillFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            fire(f, LANDED - 0.005);
            // The box never reached the head's sweep, so no shove moved it; a still client stays where it started.
            PredictionResult snapped = f.tick(new Vec3(LANDED, FLOOR_Y, 0.5), true);
            assertTrue(!exact(snapped), describe(snapped));
        }
    }

    @Test
    void aSnapOntoTheFaceAgainstTheShoveStillFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            fire(f, LANDED + 0.005);
            // The box starts inside the sweep's gap to the face and is not shoved: no move places it on the face.
            PredictionResult snapped = f.tick(new Vec3(LANDED, FLOOR_Y, 0.5), true);
            assertTrue(!exact(snapped), describe(snapped));
        }
    }

    /** Fires a west piston beside a crouching player at rest on the second pass's landing face; plays the first pass. */
    private static void fire(JavaTickFixture f) throws Exception {
        fire(f, LANDED);
    }

    private static void fire(JavaTickFixture f, double x) throws Exception {
        BlockPos base = new BlockPos(1, FLOOR_Y, 0);
        int piston = REGISTRY.with(REGISTRY.block("minecraft:piston").defaultState(), "facing", "west");
        f.player.compensatedWorld.updateBlock(base, piston);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);

        Vec3 rest = new Vec3(x, FLOOR_Y, 0.5);
        f.place(rest, new Vec3(0, -0.0784000015258789, 0));
        f.player.onGround = true;
        f.player.lastOnGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        f.player.xRot = 0.0F;
        f.player.yRot = 0.0F;
        f.input(SHIFT);
        assertExact(f.tick(rest, true));
        assertExact(f.tick(rest, true));

        JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.WEST.get3DDataValue(), piston);
        // The first pass sweeps X 0.5 to 1.0 and leaves the player alone.
        assertExact(f.tick(rest, true));
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
