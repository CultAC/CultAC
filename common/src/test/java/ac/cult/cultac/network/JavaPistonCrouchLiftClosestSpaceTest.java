package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/** From 26.3: two pistons lift a client off its floor to a ceiling and leave their blocks in its cells. */
class JavaPistonCrouchLiftClosestSpaceTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final double FALL = -0.08 * (double) 0.98F;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput SHIFT =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);

    @Test
    void aClientThatCrouchedIntoTheLiftIsPushedToTheNearestSpaceBelowTheCeiling() throws Exception {
        // LocalPlayer#moveTowardsClosestSpace takes the last corner's side: south at x 0.108, east on the tie at 0.5.
        for (int ticksUntilBlocks = 0; ticksUntilBlocks < 3; ticksUntilBlocks++) {
            PredictionResult south = liftThenMove(0.108, ticksUntilBlocks, 0, 0.1);
            assertTrue(exact(south), "south after " + ticksUntilBlocks + ": " + describe(south));
            PredictionResult east = liftThenMove(0.5, ticksUntilBlocks, 0.1, 0);
            assertTrue(exact(east), "east after " + ticksUntilBlocks + ": " + describe(east));
        }
    }

    @Test
    void aFasterMoveOutOfTheBlocksStillFlags() throws Exception {
        for (double[] move : new double[][] {{0.2, 0}, {-0.2, 0}, {0, 0.2}, {0, -0.2}}) {
            PredictionResult moved = liftThenMove(0.108, 0, move[0], move[1]);
            assertFalse(exact(moved), move[0] + ", " + move[1] + ": " + describe(moved));
        }
    }

    private static PredictionResult liftThenMove(double x, int ticksUntilBlocks, double moveX, double moveZ)
            throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_3)) {
            int stone = REGISTRY.block("minecraft:stone").defaultState();
            for (int bx = -3; bx <= 0; bx++) {
                for (int z = -3; z <= 3; z++) block(f, new BlockPos(bx, FLOOR_Y + 2, z), stone);
            }
            for (int bx = -1; bx <= 0; bx++) {
                block(f, new BlockPos(bx, FLOOR_Y - 2, 0), pistonState("minecraft:piston"));
                block(f, new BlockPos(bx, FLOOR_Y - 1, 0), stone);
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);

            Vec3 at = new Vec3(x, FLOOR_Y, 0.5);
            f.place(at, new Vec3(0, FALL, 0));
            f.input(NONE);
            for (int tick = 0; tick < 3; tick++) assertTrue(exact(f.tick(at, true)));

            for (int bx = -1; bx <= 0; bx++) {
                JavaPistonSlimeLaunchTest.blockEvent(
                        f,
                        new BlockPos(bx, FLOOR_Y - 2, 0),
                        0,
                        Direction.UP.get3DDataValue(),
                        pistonState("minecraft:piston"));
            }
            f.input(SHIFT);
            Vec3 lifted = at.add(0, 0.5, 0);
            PredictionResult shoved = f.tick(lifted, false);
            assertTrue(exact(shoved), describe(shoved));
            assertEquals(Pose.CROUCHING, f.player.pose);

            for (int tick = 0; tick < ticksUntilBlocks; tick++) f.tickEnd();
            for (int bx = -1; bx <= 0; bx++) {
                block(f, new BlockPos(bx, FLOOR_Y - 1, 0), pistonState("minecraft:piston_head"));
                block(f, new BlockPos(bx, FLOOR_Y, 0), stone);
            }
            f.tickEnd();
            return f.tick(lifted.add(moveX, FALL, moveZ), false);
        }
    }

    private static int pistonState(String block) {
        return REGISTRY.with(REGISTRY.block(block).defaultState(), "facing", "up");
    }

    private static void block(JavaTickFixture f, BlockPos pos, int state) {
        f.player.compensatedWorld.updateBlock(pos, state);
    }
}
