package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ReachUtils;
import org.junit.jupiter.api.Test;

/**
 * A sprint-swimmer on the edge of a block beside a magma column presses shift. Player#maybeBackOffFromEdge takes the
 * whole horizontal move, while Entity#deltaMovement keeps it, and Entity#applyEffectsFromBlocks drags the kept velocity
 * by 0.03 for every column block its box touches. Once it no longer sprints, the player leaves the edge with the kept
 * horizontal velocity and the dragged vertical one.
 */
class JavaBubbleColumnSneakEdgeTest {
    private static final float YAW = -45.2507F;
    private static final float PITCH = 37.544075F;
    private static final double DRAG = 0.03;
    // Player#updatePlayerPose runs after the travel, so in the tick its swim starts the player keeps its standing box,
    // which touches three column blocks once it has sunk.
    private static final int DRAGGING_BLOCKS = 3;
    /** The move onto the edge, whose end pushes the standing box of the player by two column blocks. */
    private static final Vec3 ONTO_EDGE = new Vec3(0.15081624144579564, 0, 0.06349178657035282);
    private static final Vec3 CARRIED = new Vec3(ONTO_EDGE.x * 0.9F, -2 * DRAG, ONTO_EDGE.z * 0.9F);
    private static final Vec3 START = new Vec3(0.9567138364852, FLOOR_Y + 4, 0.3593382415937);

    @Test
    void theSwimmerLeavesTheEdgeWithTheKeptDeltaTheColumnDragged() throws Exception {
        try (var f = column()) {
            PredictionResult released = holdThenRelease(f, DRAG);
            assertTrue(exact(released), describe(released));
        }
    }

    @Test
    void leavingTheEdgeUndraggedFlags() throws Exception {
        try (var f = column()) {
            assertRejected(holdThenRelease(f, 0.0), "VerticalOffset");
        }
        try (var f = column()) {
            assertRejected(holdThenRelease(f, DRAG * 2 / 3), "VerticalOffset");
        }
    }

    private static PredictionResult holdThenRelease(JavaTickFixture f, double drag) throws Exception {
        PredictionResult onto = f.tick(START, true);
        assertTrue(exact(onto), "onto " + describe(onto));
        var input = new ServerboundPlayerInput(true, false, false, false, false, true, true);
        f.input(input);
        Vec3 swum = ClientMoveInput.of(f, input, 1.0F, 0.02F, YAW);
        double lookY = ReachUtils.getLook(f.player, YAW, PITCH).getY();
        double sunk = CARRIED.y + (double) -0.04F;
        sunk += (lookY - sunk) * 0.085;
        Vec3 held = START.add(0, sunk, 0);
        PredictionResult hold = f.tick(held, false);
        assertTrue(exact(hold), "hold " + describe(hold));

        f.command(PlayerCommandAction.STOP_SPRINTING);
        // LocalPlayer#aiStep ends the sprint after the tick's Entity#updateSwimming, so its travel still swims.
        double released = sunk * 0.8F - DRAGGING_BLOCKS * drag + (double) -0.04F;
        released += (lookY - released) * 0.085;
        return f.tick(
                held.add(
                        (CARRIED.x + swum.x) * 0.9F + swum.x,
                        released,
                        (CARRIED.z + swum.z) * 0.9F + swum.z),
                false);
    }

    /** Deep water with a magma column beside the block that the player is about to leave. */
    private static JavaTickFixture column() throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
        f.water(new BlockPos(-4, FLOOR_Y, -4), new BlockPos(5, FLOOR_Y + 9, 5));
        int down = BlockProps.DRAG.with(BlockIds.BUBBLE_COLUMN.defaultState(), true);
        for (int y = FLOOR_Y; y < FLOOR_Y + 9; y++) f.player.compensatedWorld.updateBlock(new BlockPos(0, y, 0), down);
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 3, -1), BlockIds.STONE.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        f.player.xRot = YAW;
        f.player.yRot = PITCH;
        var swim = new ServerboundPlayerInput(true, false, false, false, false, false, true);
        f.input(swim);
        f.command(PlayerCommandAction.START_SPRINTING);
        // LivingEntity#getFluidFallingAdjustedMovement sinks a player that does not sprint by 0.08 / 16.
        Vec3 before = ONTO_EDGE.subtract(ClientMoveInput.of(f, swim, 1.0F, 0.02F, YAW));
        f.place(START.subtract(ONTO_EDGE), before.add(0, -0.005, 0));
        f.player.onGround = f.player.lastOnGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        return f;
    }
}
