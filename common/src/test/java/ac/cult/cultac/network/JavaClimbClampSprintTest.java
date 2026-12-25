package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.Angle;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.OmniSprint;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A sprinting client enters a climbable from the air, as after a teleport that keeps its velocity.
 * LivingEntity#handleOnClimbable clamps the velocity with the tick's input on it, so the clamped axis hides how much of
 * the input points that way.
 */
class JavaClimbClampSprintTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final ServerboundPlayerInput BACKWARD =
            new ServerboundPlayerInput(false, true, false, false, false, false, true);
    private static final float YAW = 35.0F;
    private static final double CLIMB_CLAMP = 0.15F;
    // Player#getFlyingSpeed while sprinting.
    private static final float SPRINT_FLYING_SPEED = 0.025999999F;
    private static final float SPRINT_SPEED = (float) ((double) 0.1F * (1.0D + (double) 0.3F));
    private static final double GROUND_Y = -0.0784000015258789;
    // Turned back from the clamped side.
    private static final float AWAY_YAW = -165.0F;
    private static final Vec3 FLOOR = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 VELOCITY = new Vec3(-0.09, 0.1, 0.2);
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y + 3, 0.5);

    @Test
    void aForwardSprintIntoTheClampIsNoSidewaysSprint() throws Exception {
        try (JavaTickFixture f = onAVine()) {
            PredictionResult result = climb(f, FORWARD, YAW);
            assertTrue(result.getFlags().isEmpty(), describe(result));
        }
    }

    @Test
    void aBackwardSprintIntoTheClampFlags() throws Exception {
        try (JavaTickFixture f = onAVine()) {
            PredictionResult result = climb(f, BACKWARD, YAW);
            assertTrue(result.hasFlag(OmniSprint.class), describe(result));
        }
    }

    /** The velocity is past the clamp by more than the input, which points back from it. */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void aForwardSprintAwayFromTheClampIsNoSidewaysSprint(ProtocolVersion protocol, ClientVersion version)
            throws Exception {
        try (JavaTickFixture f = onAVine(protocol, version, AWAY_YAW, START, VELOCITY)) {
            PredictionResult result = climb(f, FORWARD, AWAY_YAW);
            assertTrue(result.getFlags().isEmpty(), describe(result));
        }
    }

    @Test
    void aBackwardSprintAwayFromTheClampFlags() throws Exception {
        float yaw = AWAY_YAW + 180.0F;
        try (JavaTickFixture f =
                onAVine(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11, yaw + 60.0F, START, VELOCITY)) {
            PredictionResult result = climb(f, BACKWARD, yaw + 60.0F);
            assertTrue(result.hasFlag(OmniSprint.class), describe(result));
        }
    }

    /** At ground speed the clamp takes enough of the input to turn what the move shows off every key's direction. */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void aForwardSprintOnTheGroundIntoTheClampIsAKeyDirection(ProtocolVersion protocol, ClientVersion version)
            throws Exception {
        Vec3 velocity = new Vec3(-0.03, GROUND_Y, 0.1);
        try (JavaTickFixture f = onAVine(protocol, version, YAW, FLOOR, velocity)) {
            PredictionResult result = f.tick(groundMove(f, velocity, FORWARD, YAW), true);
            assertTrue(result.getFlags().isEmpty(), describe(result));
        }
    }

    @Test
    void aSprintOnTheGroundOffEveryKeyDirectionFlags() throws Exception {
        Vec3 velocity = new Vec3(-0.03, GROUND_Y, 0.0);
        try (JavaTickFixture f =
                onAVine(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11, YAW, FLOOR, velocity)) {
            PredictionResult result = f.tick(groundMove(f, velocity, FORWARD, YAW + 22.5F), true);
            assertTrue(result.hasFlag(Angle.class), describe(result));
        }
    }

    /** Moves no forward sprint makes, whatever its input toward the clamped side. */
    @Test
    void aSprintNoForwardInputExplainsFlags() throws Exception {
        for (float moved : new float[] {YAW - 100.0F, YAW - 140.0F, YAW + 180.0F}) {
            try (JavaTickFixture f = onAVine()) {
                PredictionResult result = climb(f, FORWARD, moved);
                assertTrue(result.hasFlag(OmniSprint.class), moved + ": " + describe(result));
            }
        }
    }

    private static JavaTickFixture onAVine() throws Exception {
        return onAVine(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11, YAW, START, VELOCITY);
    }

    private static JavaTickFixture onAVine(
            ProtocolVersion protocol, ClientVersion version, float yaw, Vec3 at, Vec3 velocity) throws Exception {
        JavaTickFixture f = new JavaTickFixture(protocol, version);
        for (int y = FLOOR_Y; y < FLOOR_Y + 6; y++) {
            f.player.compensatedWorld.updateBlock(new BlockPos(0, y, 0), BlockIds.VINE.defaultState());
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = yaw;
        f.player.yRot = 0.0F;
        f.place(at, velocity);
        f.command(PlayerCommandAction.START_SPRINTING);
        return f;
    }

    /** The first climbing tick, with the keys' input turned by {@code moved}. */
    private static PredictionResult climb(JavaTickFixture f, ServerboundPlayerInput keys, float moved) {
        f.input(keys);
        Vec3 input = ClientMoveInput.of(f, keys, 1.0F, SPRINT_FLYING_SPEED, moved);
        double x = clamp(VELOCITY.x + input.x);
        double z = clamp(VELOCITY.z + input.z);
        return f.tick(START.add(x, VELOCITY.y, z), false);
    }

    /** Where the keys' input at sprint speed on the ground, turned by {@code moved}, ends the first climbing tick. */
    private static Vec3 groundMove(JavaTickFixture f, Vec3 velocity, ServerboundPlayerInput keys, float moved) {
        f.input(keys);
        Vec3 input = ClientMoveInput.of(f, keys, 1.0F, SPRINT_SPEED, moved);
        return FLOOR.add(clamp(velocity.x + input.x), 0.0, clamp(velocity.z + input.z));
    }

    private static double clamp(double value) {
        return Math.max(-CLIMB_CLAMP, Math.min(CLIMB_CLAMP, value));
    }
}
