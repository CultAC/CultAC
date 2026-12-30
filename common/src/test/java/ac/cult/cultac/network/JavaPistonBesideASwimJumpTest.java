package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A client teleported into water holds jump and walks against a piston head that moves beside it: the head stops it
 * sideways and is no step, so the rise of each travel carries into the next one.
 */
class JavaPistonBesideASwimJumpTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final double HALF = 0.6F / 2.0F;
    // LivingEntity#getFluidFallingAdjustedMovement takes a sixteenth of the gravity.
    private static final double SINK = -0.08 / 16.0;
    private static final BlockPos PISTON = new BlockPos(-2, FLOOR_Y + 1, 0);
    private static final float YAW = 16.3F;
    private static final ServerboundPlayerInput FORWARD_AND_JUMP =
            new ServerboundPlayerInput(true, false, false, false, true, false, false);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void theRiseCarriesOn(ClientVersion version) throws Exception {
        PredictionResult result = thirdTravel(version, 0.0);
        assertTrue(exact(result) && result.getFlags().isEmpty(), version + " " + describe(result));
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void aHigherRiseFlags(ClientVersion version) throws Exception {
        PredictionResult result = thirdTravel(version, 0.02);
        assertTrue(!exact(result) || !result.getFlags().isEmpty(), version + " " + describe(result));
    }

    private static PredictionResult thirdTravel(ClientVersion version, double extra) throws Exception {
        int piston = REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", "east");
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.water(new BlockPos(-7, FLOOR_Y, -7), new BlockPos(7, FLOOR_Y + 3, 7));
            f.player.compensatedWorld.updateBlock(PISTON, piston);
            Vec3 floor = new Vec3(0.5, FLOOR_Y, 0.5);
            f.place(floor, new Vec3(0.0, SINK, 0.0));
            for (int tick = 0; tick < 3; tick++) assertExact(f.tick(floor, true), "still " + tick);
            JavaPistonSlimeLaunchTest.blockEvent(f, PISTON, 0, Direction.EAST.get3DDataValue(), piston);
            Vec3 at = new Vec3(-0.19, FLOOR_Y + 1.3, 0.5);
            f.input(FORWARD_AND_JUMP);
            JavaShulkerLidPushTest.serverTeleport(f, at, new RelativeFlag(0), at);
            f.player.xRot = YAW;
            f.player.yRot = 0.0F;
            Vec3 input = ClientMoveInput.of(f, FORWARD_AND_JUMP, 1.0F, 0.02F, YAW);
            Vec3 speed = new Vec3(input.x, 0.04F, input.z);
            at = at.add(speed);
            assertExact(f.tick(at, false), "first");
            speed = new Vec3(speed.x * 0.8F + input.x, speed.y * 0.8F + SINK + 0.04F, speed.z * 0.8F + input.z);
            at = new Vec3(-0.5 + HALF, at.y + speed.y, at.z + speed.z);
            assertExact(f.tick(at, false), "second");
            // Level#tickBlockEntities: the head moves its second half and shoves the client in front of it.
            speed = new Vec3(input.x, speed.y * 0.8F + SINK + 0.04F, speed.z * 0.8F + input.z);
            return f.tick(new Vec3(HALF + 0.01 + speed.x, at.y + speed.y + extra, at.z + speed.z), false);
        }
    }

    private static void assertExact(PredictionResult result, String tick) {
        assertTrue(exact(result), tick + " " + describe(result));
    }
}
