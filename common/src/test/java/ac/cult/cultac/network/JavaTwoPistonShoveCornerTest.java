package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Two pistons push a block each at the head of a sneaking client and shove it out of their corner. The client walks on
 * and is stopped along Z by one of the blocks, while its input along X stays whole.
 */
class JavaTwoPistonShoveCornerTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final double HALF_WIDTH = 0.6F / 2.0F;
    private static final double OVERLAP = 0.07;
    private static final ServerboundPlayerInput SHIFT =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final ServerboundPlayerInput FORWARD_LEFT_SHIFT =
            new ServerboundPlayerInput(true, false, true, false, false, true, false);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void theBlockStopsTheTravelAlongOneAxisAlone(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            float yaw = 281.3F;
            f.player.xRot = yaw;
            f.player.yRot = 0.0F;
            BlockPos north = new BlockPos(1, FLOOR_Y + 1, -2), west = new BlockPos(-2, FLOOR_Y + 1, 1);
            f.player.compensatedWorld.updateBlock(north, piston("south"));
            f.player.compensatedWorld.updateBlock(new BlockPos(1, FLOOR_Y + 1, -1), BlockIds.STONE.defaultState());
            f.player.compensatedWorld.updateBlock(west, piston("east"));
            f.player.compensatedWorld.updateBlock(new BlockPos(-1, FLOOR_Y + 1, 1), BlockIds.STONE.defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);

            Vec3 at = new Vec3(1.0 + HALF_WIDTH - OVERLAP, FLOOR_Y, 1.0 + HALF_WIDTH - OVERLAP);
            f.place(at, new Vec3(0, -0.08 * (double) 0.98F, 0));
            f.player.onGround = f.player.lastOnGround = true;
            f.input(SHIFT);
            for (int tick = 0; tick < 3; tick++) assertExact("still", f.tick(at, true));
            JavaPistonSlimeLaunchTest.blockEvent(f, north, 0, Direction.SOUTH.get3DDataValue(), piston("south"));
            JavaPistonSlimeLaunchTest.blockEvent(f, west, 0, Direction.EAST.get3DDataValue(), piston("east"));
            f.tickEnd();
            f.tickEnd();

            f.input(FORWARD_LEFT_SHIFT);
            Vec3 air = ClientMoveInput.of(f, FORWARD_LEFT_SHIFT, 0.3F, 0.02F, yaw);
            at = at.add(OVERLAP + 0.01 + air.x, 0, OVERLAP + 0.01 + air.z);
            assertExact("shoved", f.tick(at, true));

            Vec3 ground = ClientMoveInput.of(f, FORWARD_LEFT_SHIFT, 0.3F, 0.1F, yaw);
            at = new Vec3(at.x + air.x * 0.91F + ground.x, FLOOR_Y, 1.0 + HALF_WIDTH);
            assertExact("stopped along Z", f.tick(at, true));
        }
    }

    private static int piston(String facing) {
        return REGISTRY.with(REGISTRY.block("minecraft:piston").defaultState(), "facing", facing);
    }

    private static void assertExact(String tick, PredictionResult result) {
        assertTrue(exact(result), tick + " " + describe(result));
    }
}
