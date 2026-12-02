package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.RESTING_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketEntityAction;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A jump from the ground inside a ladder towards a block hanging two blocks above the floor. Entity#collide raises the
 * box by the jump, the raised box stops at the hanging block, and since the player was on the ground the step search
 * offers every collider height up to maxUpStep but the one the move reached: the floor, where the move passes under
 * the block, so the client ends the tick on the floor having moved the whole way. The climbable's carry from the tick
 * before is among the engine's heights for the jump, and its box stays under the hanging block; only the sprint
 * jump's boost explains the stride.
 */
class JavaJumpStepUnderHangingBlockTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput SPRINT_JUMP =
            new ServerboundPlayerInput(true, false, false, false, true, false, true);
    private static final float YAW = 180.0F;
    private static final float SPRINT_SPEED = (float) ((double) 0.1F * (1.0D + (double) 0.3F));
    private static final double JUMP = 0.41999998688697815;
    // Clear of the ladder's plate at the block's south side, facing north; the stride reaches z = 0 only from NEAR.
    private static final Vec3 NEAR = new Vec3(0.5, FLOOR_Y, 0.35);
    private static final Vec3 FAR = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final int[] ACROSS = {-1, 0, 1};
    private static final int[] NONE_HANGING = {};
    private static final int[] BESIDE = {-1};
    // The box's west face on the hanging block's east face.
    private static final Vec3 BESIDE_FROM = new Vec3(0.3, FLOOR_Y, 0.35);

    @Test
    void theJumpStepsDownToTheFloorUnderTheHangingBlock() throws Exception {
        try (var f = inALadder(true, NEAR)) {
            PredictionResult result = jump(f, NEAR, 0.0, stride(f));
            assertTrue(exact(result), describe(result));
        }
    }

    @Test
    void outOfReachOfTheHangingBlockTheJumpRises() throws Exception {
        try (var f = inALadder(true, FAR)) {
            PredictionResult result = jump(f, FAR, JUMP, stride(f));
            assertTrue(exact(result), describe(result));
        }
        try (var f = inALadder(true, FAR)) {
            PredictionResult result = jump(f, FAR, 0.0, stride(f));
            assertFalse(exact(result), describe(result));
        }
    }

    @Test
    void withoutTheHangingBlockTheJumpRises() throws Exception {
        try (var f = inALadder(false, NEAR)) {
            PredictionResult result = jump(f, NEAR, JUMP, stride(f));
            assertTrue(exact(result), describe(result));
        }
        try (var f = inALadder(false, NEAR)) {
            PredictionResult result = jump(f, NEAR, 0.0, stride(f));
            assertFalse(exact(result), describe(result));
        }
    }

    /**
     * The hanging block's face touches the box's side, off the jump's path: Entity#collide reports the contact, but
     * no step height lengthens the move, so the client rises.
     */
    @Test
    void besideTheJumpsPathTheHangingBlockLeavesTheJumpRising() throws Exception {
        try (var f = inALadder(BESIDE, BESIDE_FROM)) {
            PredictionResult result = jump(f, BESIDE_FROM, JUMP, stride(f));
            assertTrue(exact(result), describe(result));
        }
        try (var f = inALadder(BESIDE, BESIDE_FROM)) {
            PredictionResult result = jump(f, BESIDE_FROM, 0.0, stride(f));
            assertFalse(exact(result), describe(result));
        }
    }

    private static JavaTickFixture inALadder(boolean hanging, Vec3 from) throws Exception {
        return inALadder(hanging ? ACROSS : NONE_HANGING, from);
    }

    /** A north-facing ladder at {@code from}; stone two blocks up to the north in the columns {@code hangingX}. */
    private static JavaTickFixture inALadder(int[] hangingX, Vec3 from) throws Exception {
        var f = new JavaTickFixture();
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), BlockIds.LADDER.defaultState());
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 1, 0), BlockIds.LADDER.defaultState());
        for (int x : hangingX) {
            f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y + 2, -1), BlockIds.STONE.defaultState());
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = f.player.lastTickXRot = YAW;
        f.player.yRot = f.player.lastTickYRot = 0.0F;
        f.place(from, new Vec3(0, RESTING_Y, 0));
        f.input(NONE);
        PredictionResult standing = move(f, from, true);
        assertTrue(exact(standing), "standing: " + describe(standing));
        var sprint = new ServerboundPlayerCommand(f.player.entityID, PlayerCommandAction.START_SPRINTING, 0);
        new PacketEntityAction().onPlayerCommand(f.event(ServerboundPackets.PLAYER_COMMAND, sprint), f.player, sprint);
        f.input(SPRINT_JUMP);
        return f;
    }

    /** The sprint jump's Z: LivingEntity#jumpFromGround's boost and the input, held at 0.15F by the climbable. */
    private static double stride(JavaTickFixture f) {
        float yawRadians = YAW * ((float) Math.PI / 180F);
        double z = f.player.trigHandler.cos(yawRadians) * 0.2F
                + ClientMoveInput.of(f, SPRINT_JUMP, 1.0F, SPRINT_SPEED, YAW).z;
        return Math.max(z, -0.15F);
    }

    private static PredictionResult jump(JavaTickFixture f, Vec3 from, double y, double z) {
        return move(f, from.add(0, y, z), false);
    }

    private static PredictionResult move(JavaTickFixture f, Vec3 to, boolean onGround) {
        PredictionResult before = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        var packet =
                new ServerboundMovePlayer(to.x, to.y, to.z, f.player.xRot, f.player.yRot, onGround, false, true, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
        PredictionResult result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        assertTrue(result != before, "the tick committed no prediction");
        return result;
    }
}
