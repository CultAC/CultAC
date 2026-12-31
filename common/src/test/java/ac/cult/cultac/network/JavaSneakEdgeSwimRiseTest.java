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
import ac.cult.cultac.utils.nmsutil.ReachUtils;
import org.junit.jupiter.api.Test;

/**
 * A 1.21.11 sprint-swimmer on the floor of a deep pool, held by shift at the floor's x = 9 edge, who looks up while
 * still holding shift. LocalPlayer#aiStep's goDownInWater and Player#travel's swim pull leave the delta's y above 0, so
 * Player#maybeBackOffFromEdge moves the whole delta, and the swimmer rises off the edge with everything it held.
 */
class JavaSneakEdgeSwimRiseTest {
    private static final ServerboundPlayerInput SWIM =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final ServerboundPlayerInput SWIM_SHIFT =
            new ServerboundPlayerInput(true, false, false, false, false, true, true);
    private static final float YAW = -90.0F;
    private static final float LOOK_UP = -43.326965F;
    private static final int RISE_TICK = 14;

    @Test
    void aSwimmerLookingUpAtAnEdgeRisesOffItWithTheWholeDelta() throws Exception {
        PredictionResult rise = holdThenRise(0.0, true);
        assertTrue(exact(rise), describe(rise));
    }

    /** The same rise moving 0.01 further along x than the whole delta. */
    @Test
    void aRiseBeyondTheWholeDeltaFlagsSpeed() throws Exception {
        PredictionResult rise = holdThenRise(0.01, true);
        assertTrue(
                rise.getFlags().stream().anyMatch(flag -> flag.getCheck().getCheckName().equals("Speed")),
                describe(rise));
    }

    /** The whole delta's x without the rise that leaves it whole. */
    @Test
    void theWholeDeltaWithoutTheRiseFlags() throws Exception {
        PredictionResult rise = holdThenRise(0.0, false);
        assertFalse(rise.getFlags().isEmpty(), describe(rise));
    }

    private static PredictionResult holdThenRise(double extraX, boolean rise) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            deepPool(f);
            f.player.xRot = YAW;
            f.player.yRot = 20.0F;
            double x = 8.8;
            double z = 0.5;
            f.place(new Vec3(x, FLOOR_Y, z), Vec3.ZERO);
            f.input(SWIM);
            var sprint = new ServerboundPlayerCommand(f.player.entityID, PlayerCommandAction.START_SPRINTING, 0);
            new PacketEntityAction()
                    .onPlayerCommand(f.event(ServerboundPackets.PLAYER_COMMAND, sprint), f.player, sprint);

            Vec3 input = ClientMoveInput.of(f, SWIM, 1.0F, 0.02F, YAW);
            double velocityX = 0.0;
            double velocityZ = 0.0;
            int hidden = 0;
            for (int tick = 0; tick < RISE_TICK; tick++) {
                boolean shift = tick >= 3;
                f.input(shift ? SWIM_SHIFT : SWIM);
                double deltaX = velocityX + input.x;
                double movedX = deltaX;
                // Player#maybeBackOffFromEdge steps the move back by 0.05 while the deflated box could fall.
                while (shift && movedX != 0.0 && x - 0.3 + 1.0E-7 + movedX >= 9.0) {
                    movedX = Math.abs(movedX) <= 0.05 ? 0.0 : movedX - 0.05;
                }
                if (shift && movedX == 0.0) hidden++;
                x += movedX;
                z += velocityZ + input.z;
                PredictionResult result = f.tick(new Vec3(x, FLOOR_Y, z), true);
                assertTrue(exact(result), "tick " + tick + " " + describe(result));
                // LivingEntity#travelInWater slows a sprinting player by 0.9F.
                velocityX = deltaX * 0.9F;
                velocityZ = (velocityZ + input.z) * 0.9F;
            }
            assertTrue(hidden >= 3, "hidden ticks " + hidden);

            f.player.yRot = LOOK_UP;
            f.input(SWIM_SHIFT);
            // The floor zeroed the delta's y; goDownInWater adds -0.04F, then Player#travel pulls it toward the look.
            double lookY = ReachUtils.getLook(f.player, YAW, LOOK_UP).getY();
            double deltaY = (double) -0.04F;
            deltaY += (lookY - deltaY) * 0.06;
            assertTrue(deltaY > 0.0, "delta y " + deltaY);
            double deltaX = velocityX + input.x;
            return f.tick(
                    new Vec3(x + deltaX + extraX, rise ? FLOOR_Y + deltaY : FLOOR_Y, z + velocityZ + input.z),
                    !rise);
        }
    }

    /** Water four blocks deep over the floor, which ends at x = 9 above a water-filled drop. */
    private static void deepPool(JavaTickFixture f) {
        for (int x = -8; x <= 12; x++) {
            for (int z = -8; z <= 8; z++) {
                for (int y = FLOOR_Y; y <= FLOOR_Y + 3; y++) water(f, x, y, z);
                if (x >= 9) {
                    water(f, x, FLOOR_Y - 1, z);
                    water(f, x, FLOOR_Y - 2, z);
                }
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static void water(JavaTickFixture f, int x, int y, int z) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), BlockIds.WATER.defaultState());
    }
}
