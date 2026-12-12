package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The eye a swim starts on. Through 26.3 Entity#updateSwimming reads LocalPlayer#isUnderWater, the eye the previous
 * Entity#baseTick left; from 26.4 it reads isEyeInFluid, the eye of the baseTick it runs in.
 */
class JavaSwimStartVersionsTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD_SPRINT =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);

    /**
     * A sprinter already in water whose eye sinks under the surface: the swim starts a tick after the eye went under
     * through 26.3, and in the tick that starts with it under from 26.4, where Player#travel pulls the swimmer at once.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aSwimStartsOnTheEyeItsVersionReads(ClientVersion version) throws Exception {
        boolean swims = version == ClientVersion.V_26_4;
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            pool(f, FLOOR_Y + 2);
            f.player.xRot = 0.0F;
            f.player.yRot = 0.0F;

            // The standing eye starts under the surface block's 8/9 water and rises over it.
            Vec3 position = new Vec3(0.5, FLOOR_Y + 1.25, 0.5);
            f.place(position, new Vec3(0, 0.05, 0));
            f.input(FORWARD);
            Vec3 input = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, 0.0F);
            position = position.add(input.x, 0.05, input.z);
            var rose = f.tick(position, false);
            assertEquals(0.0D, rose.getOffset(), 1.0E-9D, describe(rose));

            // LocalPlayer#isUnderWater still holds, so the sprint starts; the server's velocity sinks the eye again.
            f.pongThrough(f.velocity(new Vec3(0, -0.08, 0)));
            f.command(PlayerCommandAction.START_SPRINTING);
            f.input(FORWARD_SPRINT);
            input = ClientMoveInput.of(f, FORWARD_SPRINT, 1.0F, 0.02F, 0.0F);
            Vec3 delta = new Vec3(input.x, -0.08, input.z);
            position = position.add(delta);
            var sank = f.tick(position, false);
            assertEquals(0.0D, sank.getOffset(), 1.0E-9D, describe(sank));

            // The sprinting 0.9F slowDown without fluid gravity, then Player#travel's level-look pull for a swimmer.
            Vec3 velocity = new Vec3(delta.x * 0.9F, delta.y * 0.8F, delta.z * 0.9F);
            double y = swims ? velocity.y + (0.0 - velocity.y) * 0.06 : velocity.y;
            // Out of the swim LocalPlayer#aiStep ends the sprint of a player in shallow water before the travel.
            if (!swims) f.command(PlayerCommandAction.STOP_SPRINTING);
            position = position.add(velocity.x + input.x, y, velocity.z + input.z);
            var under = f.tick(position, false);
            assertEquals(0.0D, under.getOffset(), 1.0E-9D, describe(under));
            assertEquals(swims, under.getSimulationContext().getWorldData().isSwimming());
            // LocalPlayer#aiStep's flight toggle reads the swim this tick's Entity#updateSwimming left.
            assertEquals(swims, f.player.packetStateData.swimmingPossible);
        }
    }

    /** Water filling x and z in -8..8 from the floor to {@code topY} inclusive. */
    private static void pool(JavaTickFixture f, int topY) {
        for (int y = FLOOR_Y; y <= topY; y++) layer(f, y, BlockIds.WATER.defaultState());
    }

    private static void layer(JavaTickFixture f, int y, int state) {
        for (int x = -8; x <= 8; x++)
            for (int z = -8; z <= 8; z++) f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), state);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
    }
}
