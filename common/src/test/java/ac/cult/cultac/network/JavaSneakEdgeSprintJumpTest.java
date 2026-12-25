package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketEntityAction;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateAttributes;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeModifier;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A 26.2 client sprinting diagonally off a floor presses shift one tick before it jumps. Player#maybeBackOffFromEdge
 * holds the z of the first tick, whose input LocalPlayer#modifyInput does not slow yet, and the jump moves with the whole
 * deltaMovement. The moves are a capture's, translated onto the fixture floor, which starts at z = 0.
 */
class JavaSneakEdgeSprintJumpTest {
    private static final float YAW = 13161.242F;
    private static final float PITCH = 24.643099F;
    private static final float AIR_FRICTION = 0.91F;
    private static final float GROUND_FRICTION = 0.6F * 0.91F;
    // Player#getFlyingSpeed while sprinting.
    private static final float SPRINT_FLYING_SPEED = 0.025999999F;
    /** The movement speed of a sprint under Speed II. */
    private static final float SPEED_II_SPRINT = (float) ((double) 0.1F * 1.4 * (1.0 + (double) 0.3F));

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

    /**
     * A client with Speed II and a fast fall lands sprinting, presses shift on the next tick and jumps on the one after.
     * The edge takes 1.05 off that tick's 1.35 along x and 1.0 off its 1.15 along z.
     */
    @Test
    void theJumpMovesWithTheVelocityTheEdgeHidFromAFastLanding() throws Exception {
        PredictionResult jump = jumpAfterFastLanding(0.0);
        assertTrue(exact(jump), describe(jump));
    }

    @Test
    void aJumpPastTheVelocityHiddenFromAFastLandingIsFlagged() throws Exception {
        assertFlagged(jumpAfterFastLanding(0.005));
        assertFlagged(jumpAfterFastLanding(0.05));
    }

    private static PredictionResult jumpAfterFastLanding(double past) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_2, ClientVersion.V_26_2)) {
            for (int x = -8; x <= 8; x++) {
                for (int z = -8; z <= 8; z++) {
                    if (x < 0 && z >= 0) continue;
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(x, FLOOR_Y - 1, z), BlockIds.AIR.defaultState());
                }
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            speedEffect(f);
            Vec3 falling = new Vec3(-1.4, FLOOR_Y + 1.0, 1.0);
            Vec3 velocity = new Vec3(1.35, -1.1, -1.1);
            f.place(falling, velocity);
            var sprint = new ServerboundPlayerCommand(f.player.entityID, PlayerCommandAction.START_SPRINTING, 0);
            new PacketEntityAction()
                    .onPlayerCommand(f.event(ServerboundPackets.PLAYER_COMMAND, sprint), f.player, sprint);

            var forward = new ServerboundPlayerInput(true, false, false, false, false, false, true);
            f.input(forward);
            f.player.xRot = -140.0F;
            f.player.yRot = 20.0F;
            velocity = velocity.add(ClientMoveInput.of(f, forward, 1.0F, SPRINT_FLYING_SPEED, -140.0F));
            Vec3 landed = new Vec3(falling.x + velocity.x, FLOOR_Y, falling.z + velocity.z);
            assertExact(f.tick(landed, true));

            f.input(new ServerboundPlayerInput(true, false, false, false, false, true, true));
            f.player.yRot = 60.0F;
            velocity = new Vec3(velocity.x * AIR_FRICTION, 0.0, velocity.z * AIR_FRICTION)
                    .add(ClientMoveInput.of(f, forward, 1.0F, SPEED_II_SPRINT, -140.0F));
            Vec3 held = landed.add(ClientEdgeBackOff.of(
                    (minX, minZ, maxX, maxZ) -> minX < 0.0 && maxZ > 0.0, landed, velocity));
            assertExact(f.tick(held, true));

            f.input(new ServerboundPlayerInput(true, false, false, false, true, true, true));
            f.player.xRot = -150.0F;
            f.player.yRot = 90.0F;
            // LivingEntity#jumpFromGround adds 0.2F along the look of a sprinting player.
            float yaw = -150.0F * ((float) Math.PI / 180F);
            velocity = velocity.scale(GROUND_FRICTION)
                    .add(-f.player.trigHandler.sin(yaw) * 0.2F, 0.42F, f.player.trigHandler.cos(yaw) * 0.2F)
                    .add(ClientMoveInput.of(f, forward, 0.3F, SPEED_II_SPRINT, -150.0F));
            return f.tick(held.add(velocity).add(past, 0.0, -past), false);
        }
    }

    private static void speedEffect(JavaTickFixture f) {
        var modifier =
                new AttributeModifier("minecraft:effect.speed", 0.4, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);
        var packet = new ClientboundUpdateAttributes(
                f.player.entityID,
                List.of(new AttributeSnapshot("minecraft:movement_speed", (double) 0.1F, List.of(modifier))));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.UPDATE_ATTRIBUTES, packet, false);
        f.player.packetEntityReplication.onUpdateAttributes(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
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
