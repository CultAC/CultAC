package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketEntityAction;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A 26.2 client sprinting diagonally off a floor presses shift one tick before it jumps. Player#maybeBackOffFromEdge
 * holds the z of the first tick, whose input LocalPlayer#modifyInput does not slow yet, and the jump moves with the whole
 * deltaMovement. The moves are a capture's, translated onto the fixture floor, which starts at z = 0.
 */
class JavaSneakEdgeSprintJumpTest {
    private static final float YAW = 13161.242F;
    private static final float PITCH = 24.643099F;

    @Test
    void theJumpMovesWithTheVelocityTheEdgeHid() throws Exception {
        PredictionResult jump = jump(0.0);
        assertTrue(exact(jump), describe(jump));
    }

    @Test
    void aJumpPastTheHiddenVelocityIsFlagged() throws Exception {
        PredictionResult jump = jump(0.005);
        assertFlagged(jump);
    }

    private static PredictionResult jump(double past) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_2, ClientVersion.V_26_2)) {
            for (int x = -8; x <= 8; x++) {
                for (int z = -8; z < 0; z++) {
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(x, FLOOR_Y - 1, z), BlockIds.AIR.defaultState());
                }
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.player.xRot = YAW;
            f.player.yRot = PITCH;
            double friction = 0.91F;
            f.place(
                    recorded(16.144929041265716, 0.0, 35.01784550265954),
                    new Vec3(0.15728135383121256 * friction, -0.0784000015258789, -0.26824503981075054 * friction));
            var sprint = new ServerboundPlayerCommand(f.player.entityID, PlayerCommandAction.START_SPRINTING, 0);
            new PacketEntityAction()
                    .onPlayerCommand(f.event(ServerboundPackets.PLAYER_COMMAND, sprint), f.player, sprint);
            f.input(new ServerboundPlayerInput(true, false, false, true, true, false, true));
            assertExact(f.tick(recorded(16.40703329320693, 0.0, 34.72135755556207), true));
            f.input(new ServerboundPlayerInput(true, false, false, true, true, true, true));
            assertExact(f.tick(recorded(16.669120447219253, 0.0, 34.70709016380911), true));
            return f.tick(recorded(16.93413259859362, 0.41999998688698, 34.381901040177205 - past), false);
        }
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }

    private static Vec3 recorded(double x, double y, double z) {
        return new Vec3(x - 16.0, y + FLOOR_Y, z - 35.0);
    }

    private static void assertFlagged(PredictionResult result) {
        assertFalse(result.isExempt(), describe(result));
        assertFalse(result.getFlags().isEmpty(), describe(result));
    }
}
