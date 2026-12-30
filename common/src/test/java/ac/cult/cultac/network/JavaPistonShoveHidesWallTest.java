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
import org.junit.jupiter.params.provider.CsvSource;

/**
 * From 26.3 Minecraft#tick sends the position after Level#tickBlockEntities. A client jumps and walks west, past the
 * corner of a wall north of it that stops its travel along Z. PistonMovingBlockEntity#moveCollidedEntities then shoves
 * it back east to where it stood, beside the wall's end, so the position it sends touches no wall.
 */
class JavaPistonShoveHidesWallTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final double HALF_WIDTH = 0.6F / 2.0F;
    private static final double JUMP = 0.42F;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD_JUMP =
            new ServerboundPlayerInput(true, false, false, false, true, false, false);
    /** 0.01 past the face the head's second pass reaches, with the box's north side at the wall's. */
    private static final Vec3 AT = new Vec3(0.01 + HALF_WIDTH, FLOOR_Y, HALF_WIDTH);

    @ParameterizedTest
    @CsvSource({"V_26_3, 126.210724", "V_26_4, 126.210724", "V_26_3, 110.0", "V_26_3, 160.0"})
    void theWallTheTravelEndedAtStopsTheKeysAlongIt(ClientVersion version, float yaw) throws Exception {
        PredictionResult result = shovedBack(version, yaw);
        assertTrue(exact(result), describe(result));
    }

    private static PredictionResult shovedBack(ClientVersion version, float yaw) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            BlockPos base = new BlockPos(-2, FLOOR_Y + 1, 0);
            int piston = REGISTRY.with(REGISTRY.block("minecraft:piston").defaultState(), "facing", "east");
            f.player.compensatedWorld.updateBlock(base, piston);
            f.player.compensatedWorld.updateBlock(new BlockPos(-1, FLOOR_Y, -1), BlockIds.STONE.defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.place(AT, new Vec3(0, -0.08 * (double) 0.98F, 0));
            f.player.onGround = f.player.lastOnGround = true;
            f.player.xRot = yaw;
            f.player.yRot = 0.0F;
            f.input(NONE);
            still(f);
            JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.EAST.get3DDataValue(), piston);
            // The first pass ends short of the client.
            still(f);
            f.input(FORWARD_JUMP);
            double travelled = AT.x + ClientMoveInput.of(f, FORWARD_JUMP, 1.0F, 0.1F, yaw).x;
            double shove = 0.0 - (travelled - HALF_WIDTH) + 0.01;
            return f.tick(new Vec3(travelled + shove, FLOOR_Y + JUMP, AT.z), false);
        }
    }

    private static void still(JavaTickFixture f) {
        PredictionResult result = f.tick(AT, true);
        assertTrue(exact(result), "still " + describe(result));
    }
}
