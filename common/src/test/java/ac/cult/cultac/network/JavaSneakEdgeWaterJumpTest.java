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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A sprint-swimmer on the floor of a deep pool, held by shift at the floor's x = 9 edge, who presses jump while
 * looking a little up. On the ground in water deeper than Entity#getFluidJumpThreshold, LivingEntity#aiStep runs
 * jumpInLiquid after goDownInWater, so the swim pull leaves the delta's y above 0 and Player#maybeBackOffFromEdge
 * moves the whole delta. The same look without jump leaves the y below 0 and keeps the back-off.
 */
class JavaSneakEdgeWaterJumpTest {
    private static final ServerboundPlayerInput SWIM =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final ServerboundPlayerInput SWIM_SHIFT =
            new ServerboundPlayerInput(true, false, false, false, false, true, true);
    private static final ServerboundPlayerInput SWIM_SHIFT_JUMP =
            new ServerboundPlayerInput(true, false, false, false, true, true, true);
    private static final float YAW = -90.0F;
    private static final float LOOK_UP = -34.677837F;
    private static final float LOOK_DOWN = 30.0F;
    private static final int JUMP_TICK = 14;

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3", "V_26_4"})
    void aJumpAtAnEdgeInDeepWaterRisesOffItWithTheWholeDelta(ClientVersion version) throws Exception {
        PredictionResult jump = holdThenJump(version, SWIM_SHIFT_JUMP, 0.0);
        assertTrue(exact(jump), describe(jump));
    }

    /** The same jump moving 0.01 further along x than the whole delta. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3", "V_26_4"})
    void aJumpBeyondTheWholeDeltaFlagsSpeed(ClientVersion version) throws Exception {
        PredictionResult jump = holdThenJump(version, SWIM_SHIFT_JUMP, 0.01);
        assertTrue(
                jump.getFlags().stream().anyMatch(flag -> flag.getCheck().getCheckName().equals("Speed")),
                describe(jump));
    }

    /** The jump's rise and whole delta without the jump key that leaves the delta whole. */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3", "V_26_4"})
    void theWholeDeltaWithoutJumpFlags(ClientVersion version) throws Exception {
        PredictionResult rise = holdThenJump(version, SWIM_SHIFT, 0.0);
        assertFalse(rise.getFlags().isEmpty(), describe(rise));
    }

    /**
     * A jump looking down: the swim pull leaves the delta's y below 0, so the edge keeps the back-off, and a rise with
     * the whole delta flags.
     */
    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3", "V_26_4"})
    void aJumpLookingDownKeepsTheBackOff(ClientVersion version) throws Exception {
        try (var f = fixture(version)) {
            double[] held = holdAtEdge(f);
            f.player.yRot = LOOK_DOWN;
            f.input(SWIM_SHIFT_JUMP);
            double lookY = ReachUtils.getLook(f.player, YAW, LOOK_DOWN).getY();
            double deltaY = (double) -0.04F + 0.04F;
            deltaY += (lookY - deltaY) * 0.085;
            assertTrue(deltaY < 0.0, "delta y " + deltaY);
            PredictionResult rise =
                    f.tick(new Vec3(held[0] + held[2] + held[4], FLOOR_Y + 0.01, held[1] + held[3] + held[5]), false);
            assertFalse(rise.getFlags().isEmpty(), describe(rise));
        }
    }

    private static JavaTickFixture fixture(ClientVersion version) throws Exception {
        return version == ClientVersion.V_26_3
                ? new JavaTickFixture()
                : new JavaTickFixture(ProtocolVersion.of(version.getProtocolVersion()), version);
    }

    private static PredictionResult holdThenJump(
            ClientVersion version, ServerboundPlayerInput last, double extraX) throws Exception {
        try (var f = fixture(version)) {
            double[] held = holdAtEdge(f);
            double x = held[0];
            double z = held[1];
            f.player.yRot = LOOK_UP;
            f.input(last);
            // The floor zeroed the delta's y; goDownInWater adds -0.04F, jumpInLiquid 0.04F, then the swim pull.
            double lookY = ReachUtils.getLook(f.player, YAW, LOOK_UP).getY();
            double withoutJump = (double) -0.04F;
            withoutJump += (lookY - withoutJump) * 0.06;
            assertTrue(withoutJump < 0.0, "delta y without jump " + withoutJump);
            double deltaY = (double) -0.04F + 0.04F;
            deltaY += (lookY - deltaY) * 0.06;
            assertTrue(deltaY > 0.0, "delta y " + deltaY);
            return f.tick(
                    new Vec3(x + held[2] + held[4] + extraX, FLOOR_Y + deltaY, z + held[3] + held[5]), false);
        }
    }

    /** Holds a sprint-swimmer at the edge; returns its x, z, carried velocity x, z and swim input x, z. */
    private static double[] holdAtEdge(JavaTickFixture f) throws Exception {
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
        for (int tick = 0; tick < JUMP_TICK; tick++) {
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
        return new double[] {x, z, velocityX, velocityZ, input.x, input.z};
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
