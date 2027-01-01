package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Entity#updateSwimming starts a swim only with water in the block at the player's feet (1.21.11, 26.2 and 26.3), so a
 * sprinter in the air below a single bubble column block keeps its standing box. That box reaches the block, and
 * BubbleColumnBlock#entityInside pushes the player after LivingEntity#travel: with air above the block, to
 * min(1.8, y + 0.1). The swimming box ends below the block and gets no push.
 */
class JavaSwimPoseBesideColumnTest {
    private static final ServerboundPlayerInput FORWARD_SPRINT =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final BlockPos COLUMN = new BlockPos(0, FLOOR_Y + 2, 0);
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y + 0.1, 0.4);
    private static final float AIR_SPRINT_SPEED = 0.025999999F;
    private static final float WATER_SPEED = 0.02F;
    private static final double STANDING = 1.8F;
    private static final double SWIMMING = 0.6F;

    static Stream<Arguments> versions() {
        return Stream.of(
                Arguments.of(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11),
                Arguments.of(ProtocolVersion.V26_2, ClientVersion.V_26_2),
                Arguments.of(ProtocolVersion.MODEL, ClientVersion.V_26_3));
    }

    @ParameterizedTest
    @MethodSource("versions")
    void theStandingBoxTakesThePush(ProtocolVersion protocol, ClientVersion client) throws Exception {
        try (var f = belowColumn(protocol, client)) {
            Vec3 move = rise(f);
            Vec3 position = START.add(move);
            Vec3 velocity = pushed(position, STANDING, airborne(move));

            // LocalPlayer#aiStep ends the sprint of a player in water that is not under water.
            f.command(PlayerCommandAction.STOP_SPRINTING);
            Vec3 input = ClientMoveInput.of(f, FORWARD_SPRINT, 1.0F, WATER_SPEED, 0.0F);
            for (int tick = 0; tick < 3; tick++) {
                move = velocity.add(input);
                position = position.add(move);
                var result = f.tick(position, false);
                assertTrue(exact(result), "tick " + tick + " " + describe(result));
                // LivingEntity#travelInWater, then Entity#applyEffectsFromBlocks.
                velocity = new Vec3(move.x * 0.8F, move.y * 0.8F - 0.005, move.z * 0.8F);
                velocity = pushed(position, STANDING, velocity);
            }
        }
    }

    @ParameterizedTest
    @MethodSource("versions")
    void aSwimmingPoseKeptInTheAirMissesThePushAndFlags(ProtocolVersion protocol, ClientVersion client)
            throws Exception {
        try (var f = belowColumn(protocol, client)) {
            Vec3 move = rise(f);
            Vec3 position = START.add(move);
            Vec3 velocity = pushed(position, SWIMMING, airborne(move));

            Vec3 input = ClientMoveInput.of(f, FORWARD_SPRINT, 1.0F, AIR_SPRINT_SPEED, 0.0F);
            var result = f.tick(position.add(velocity).add(input), false);
            assertRejected(result, "VerticalOffset");
        }
    }

    /** A sprinter in the air under one bubble column block that has air above and below it. */
    private static JavaTickFixture belowColumn(ProtocolVersion protocol, ClientVersion client) throws Exception {
        var f = new JavaTickFixture(protocol, client);
        int column = BlockProps.DRAG.with(BlockIds.BUBBLE_COLUMN.defaultState(), false);
        f.player.compensatedWorld.updateBlock(COLUMN, column);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.xRot = 0.0F;
        f.player.yRot = 0.0F;
        f.place(START, new Vec3(0, 0.4, 0));
        f.command(PlayerCommandAction.START_SPRINTING);
        f.input(FORWARD_SPRINT);
        return f;
    }

    /** The rise both boxes share, from below the block to where only the standing box reaches it. */
    private static Vec3 rise(JavaTickFixture f) {
        Vec3 move = ClientMoveInput.of(f, FORWARD_SPRINT, 1.0F, AIR_SPRINT_SPEED, 0.0F)
                .add(0, 0.4, 0);
        var result = f.tick(START.add(move), false);
        assertTrue(exact(result), "the rise: " + describe(result));
        return move;
    }

    /** LivingEntity#travelInAir's gravity and friction after {@code move}. */
    private static Vec3 airborne(Vec3 move) {
        return new Vec3(move.x * 0.91F, (move.y - 0.08) * 0.98F, move.z * 0.91F);
    }

    /** {@code velocity} after the block's push on a box of {@code height} at {@code position}. */
    private static Vec3 pushed(Vec3 position, double height, Vec3 velocity) {
        boolean reached = position.y + height - 1.0E-5F > COLUMN.y() && position.y + 1.0E-5F < COLUMN.y() + 1;
        return reached ? new Vec3(velocity.x, Math.min(1.8, velocity.y + 0.1), velocity.z) : velocity;
    }
}
