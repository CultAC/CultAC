package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A 1.21.11 client sprints off a floor into a vine and holds shift. LivingEntity#handleOnClimbable bounds the delta and
 * keeps the client from sliding down, Player#maybeBackOffFromEdge holds it at the floor's edge, and releasing shift
 * moves it by the velocity it kept. The moves are a capture's, translated onto the fixture floor, which starts at x = 0.
 */
class JavaSneakEdgeClimbTest {
    private static final double FRICTION = 0.6F * 0.91F;
    private static final double[][] HELD_FORWARD = {
        {1492.7994818157797, 1088.4811449715671},
        {1492.7494818098191, 1088.5284742675972},
        {1492.7102327596185, 1088.5564190147416},
        {1492.7102327596185, 1088.583951683886},
    };
    private static final double[][] HELD_FORWARD_RIGHT = {
        {1492.7102327596185, 1088.6037603246066}, {1492.7102327596185, 1088.616540099259},
    };
    private static final double[][] HELD_RIGHT = {
        {1492.7102327596185, 1088.622516588648},
        {1492.7102327596185, 1088.622302088269},
        {1492.7102327596185, 1088.6164537870384},
    };

    @Test
    void theVelocityHeldOnAVineIsReleasedWithShift() throws Exception {
        PredictionResult released = release(0.0);
        assertTrue(exact(released), describe(released));
    }

    @Test
    void aReleasePastTheHeldVelocityIsFlagged() throws Exception {
        PredictionResult released = release(0.005);
        assertFlagged(released);
    }

    /**
     * LivingEntity#handleOnClimbable bounds the velocity and the input together: a z above 0.15F that the input takes
     * back under it is not clamped.
     */
    @Test
    void aVelocityTheInputTakesUnderTheClampIsNotClamped() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            vines(f, 1);
            float yaw = 110.0F;
            f.player.xRot = yaw;
            f.player.yRot = 20.0F;
            var forward = new ServerboundPlayerInput(true, false, false, false, false, false, true);
            var held = new ServerboundPlayerInput(true, false, false, false, false, true, true);
            // LivingEntity#setSprinting's speed; neither tick crouches yet.
            Vec3 input = ClientMoveInput.of(f, forward, 1.0F, 0.13F, yaw);
            Vec3 entry = new Vec3(0.0, 0.0, 0.17 / FRICTION);
            Vec3 edge = new Vec3(-0.29, FLOOR_Y, 1.21);
            f.place(edge.subtract(entry), new Vec3(entry.x - input.x, -0.0784000015258789, entry.z - input.z));
            command(f, PlayerCommandAction.START_SPRINTING);
            f.input(forward);
            PredictionResult entered = f.tick(edge, true);
            assertTrue(exact(entered), describe(entered));

            f.input(held);
            // The edge takes the whole x; z stays under the clamp.
            Vec3 move = new Vec3(0.0, 0.0, 0.17 + input.z);
            PredictionResult result = f.tick(edge.add(move), false);
            assertTrue(exact(result), describe(result));
        }
    }

    /** LivingEntity#travelInWater runs no LivingEntity#handleOnClimbable, so a vine under water keeps no such carry. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void onlyAClimberOutOfWaterCarriesTheHeldVelocity(boolean water) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            vines(f, -8);
            if (water) {
                for (int z = -8; z <= 8; z++) {
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(-1, FLOOR_Y + 1, z), BlockIds.WATER.defaultState());
                }
                for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            }
            hold(f);
            assertEquals(!water, held(f, HELD_FORWARD[1]).isSneakEdgeCarried());
        }
    }

    private static PredictionResult release(double past) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            vines(f, -8);
            hold(f);
            for (int tick = 1; tick < HELD_FORWARD.length; tick++) assertHeld(f, HELD_FORWARD[tick]);
            f.input(new ServerboundPlayerInput(true, false, false, true, false, true, true));
            for (double[] move : HELD_FORWARD_RIGHT) assertHeld(f, move);
            command(f, PlayerCommandAction.STOP_SPRINTING);
            f.input(new ServerboundPlayerInput(false, false, false, true, false, true, true));
            for (double[] move : HELD_RIGHT) assertHeld(f, move);
            f.input(new ServerboundPlayerInput(false, false, false, true, false, false, true));
            return f.tick(recorded(1492.6419106753 - past, 1088.6054787268854), true);
        }
    }

    /** The floor's side below x = 0 with vines beside it from {@code fromZ} on. */
    private static void vines(JavaTickFixture f, int fromZ) {
        BlockRegistry registry = DataTables.defaults().registry();
        int vine = registry.with(registry.block("minecraft:vine").defaultState(), "north", "true");
        for (int x = -8; x < 0; x++) {
            for (int z = -8; z <= 8; z++) {
                for (int y = FLOOR_Y - 1; y <= FLOOR_Y + 1; y++) {
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(x, y, z),
                            x == -1 && z >= fromZ ? vine : BlockIds.AIR.defaultState());
                }
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    /** The capture up to its first held tick. */
    private static void hold(JavaTickFixture f) {
        f.player.xRot = -285.9733F;
        f.player.yRot = 22.30539F;
        f.place(
                recorded(1493.067970050902, 1088.4137190597603),
                new Vec3(-0.26740706058831165 * FRICTION, -0.0784000015258789, 0.0592981035356388 * FRICTION));
        command(f, PlayerCommandAction.START_SPRINTING);
        f.input(new ServerboundPlayerInput(true, false, false, false, false, true, true));
        f.tick(recorded(HELD_FORWARD[0][0], HELD_FORWARD[0][1]), true);
    }

    private static PredictionResult held(JavaTickFixture f, double[] move) {
        return f.tick(recorded(move[0], move[1]), false);
    }

    private static void assertHeld(JavaTickFixture f, double[] move) {
        PredictionResult result = held(f, move);
        assertTrue(exact(result), "x " + move[0] + " z " + move[1] + " " + describe(result));
    }

    private static void command(JavaTickFixture f, PlayerCommandAction action) {
        var packet = new ServerboundPlayerCommand(f.player.entityID, action, 0);
        new PacketEntityAction().onPlayerCommand(f.event(ServerboundPackets.PLAYER_COMMAND, packet), f.player, packet);
    }

    private static Vec3 recorded(double x, double z) {
        return new Vec3(x - 1493.0, FLOOR_Y, z - 1088.0);
    }

    private static void assertFlagged(PredictionResult result) {
        assertFalse(result.isExempt(), describe(result));
        assertFalse(result.getFlags().isEmpty(), describe(result));
    }
}
