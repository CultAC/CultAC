package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

class JavaGroundedColumnJumpTest {
    private static final double HOP = 0.3F - 0.03;

    @Test
    void jumpInDeepWaterAddsToTheHopBeforeLookingDownPullsTheSwimmer() throws Exception {
        double rise = pull(HOP + 0.04F);
        PredictionResult result = exit(true, rise);
        assertTrue(exact(result), describe(result));
        assertRejected(exit(true, rise + 0.01), "VerticalOffset");
    }

    @Test
    void remainingOnTheFloorDoesNotSupplyAJumpWithoutTheKey() throws Exception {
        PredictionResult result = exit(false, pull(HOP));
        assertTrue(exact(result), describe(result));
        assertRejected(exit(false, pull(HOP + 0.04F)), "VerticalOffset");
    }

    private static double pull(double y) {
        return y + (-1.0 - y) * 0.085;
    }

    private static PredictionResult exit(boolean jump, double rise) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            var world = f.player.compensatedWorld;
            int bubble = BlockProps.DRAG.with(BlockIds.BUBBLE_COLUMN.defaultState(), true);
            for (int y = FLOOR_Y; y < FLOOR_Y + 3; y++) {
                world.updateBlock(new BlockPos(0, y, 0), bubble);
                world.updateBlock(new BlockPos(1, y, 1), BlockIds.STONE.defaultState());
            }
            for (int i = 0; i < 3; i++) world.removeInvalidPistonLikeStuff(0);
            Vec3 start = new Vec3(1.16, FLOOR_Y, 1 - (double) 0.3F);
            f.player.pose = Pose.SWIMMING;
            f.place(start, new Vec3(0.09, -0.03, 0));
            f.player.swimState.onClientTick(true, false, false);
            f.player.isSprinting = true;
            f.player.sprintState.onClientTick(true);
            f.input(new ServerboundPlayerInput(true, false, false, false, jump, false, true));
            Vec3 at = start.add(0.09, 0, 0);
            PredictionResult prior = move(f, at, true);
            assertTrue(exact(prior), describe(prior));
            assertTrue(prior.getJavaBubbleHops() != null && !prior.getJavaBubbleHops().isEmpty(), describe(prior));
            return move(f, at.add(0.09 * 0.9F, rise, 0), false);
        }
    }

    private static PredictionResult move(JavaTickFixture f, Vec3 to, boolean ground) {
        var packet = new ServerboundMovePlayer(to.x, to.y, to.z, 0, 90, ground, true, true, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }
}
