package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A piston shoves a standing player sideways into a wall. Each pass is an Entity#move with MoverType.PISTON, which
 * clears Entity#onGround without a downward move, also where the wall leaves none of it. From 26.3 the client reports
 * after the pass.
 */
class JavaPistonShoveIntoWallTest {
    private static final double GROUNDED_Y = -0.08 * (double) 0.98F;
    private static final Vec3 AT_WALL = new Vec3(1.0 - (double) 0.6F / 2.0, FLOOR_Y, 0.5);

    /** The second pass moves nothing, so its tick sends no packet: the client keeps the ground it sent, none. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void theSecondPassKeepsThePlayerOffTheGround(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            wall(f, FLOOR_Y);
            wall(f, FLOOR_Y + 1);
            f.place(new Vec3(0.6, FLOOR_Y, 0.5), new Vec3(0, GROUNDED_Y, 0));
            extend(f, FLOOR_Y);
            assertExact("shoved", f.tick(AT_WALL, false));
            assertExact("second pass", idle(f));
        }
    }

    /**
     * The player crawls out from under a block. Player#tick stands it up where its travel ends, and the piston at head
     * height shoves the standing player back to the block.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aCrawlingPlayerIsShovedAsItStandsUp(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            wall(f, FLOOR_Y + 1);
            f.place(new Vec3(0.72, FLOOR_Y, 0.5), new Vec3(-0.03, GROUNDED_Y, 0));
            f.player.refreshPlayerPose(Pose.SWIMMING);
            extend(f, FLOOR_Y + 1);
            assertExact("shoved", f.tick(AT_WALL, false));
        }
    }

    /** The same crawl without a piston ends on the ground. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aCrawlingPlayerNoPistonShovesStaysOnTheGround(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            wall(f, FLOOR_Y + 1);
            f.place(new Vec3(0.72, FLOOR_Y, 0.5), new Vec3(-0.03, GROUNDED_Y, 0));
            f.player.refreshPlayerPose(Pose.SWIMMING);
            assertRejected(f.tick(new Vec3(0.69, FLOOR_Y, 0.5), false), "GroundSpoof");
        }
    }

    /**
     * The player walks along a wall away from the piston, and the shove leaves it where the same velocity without the
     * key ends too: both explain the position, and only the shove the ground.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aShoveThatEndsWhereATravelCouldTakesTheGround(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            for (int x = 0; x < 2; x++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y, 1), BlockIds.STONE.defaultState());
            }
            double atWall = 1.0 - (double) 0.6F / 2.0;
            double shoved = 0.5 + 0.01 + (double) 0.6F / 2.0;
            f.player.xRot = 2.0F;
            f.place(new Vec3(0.8, FLOOR_Y, atWall), new Vec3(shoved - 0.8, GROUNDED_Y, 0));
            extend(f, FLOOR_Y);
            assertExact("shoved", f.tick(new Vec3(shoved, FLOOR_Y, atWall), false));
        }
    }

    private static void wall(JavaTickFixture f, int y) {
        f.player.compensatedWorld.updateBlock(new BlockPos(1, y, 0), BlockIds.STONE.defaultState());
    }

    /** The piston one block west of the player's extends towards it. */
    private static void extend(JavaTickFixture f, int y) {
        var registry = DataTables.defaults().registry();
        int piston = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "east");
        BlockPos base = new BlockPos(-1, y, 0);
        f.player.compensatedWorld.updateBlock(base, piston);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.EAST.get3DDataValue(), piston);
    }

    private static PredictionResult idle(JavaTickFixture f) {
        PredictionResult before = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        f.tickEnd();
        PredictionResult result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        assertTrue(result != before, "judged no tick");
        return result;
    }

    private static void assertExact(String name, PredictionResult result) {
        assertTrue(exact(result), name + " " + describe(result));
    }
}
