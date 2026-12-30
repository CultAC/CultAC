package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

class JavaWithheldSwimTest {
    private static final int ROOF = FLOOR_Y + 4;
    private static final double FORWARD = (double) 0.98F * 0.02F;
    private static final float FIRST = 10.0F;
    private static final float TURN = 10.06F;
    private static final float YAW = 0.2F;

    @Test
    void aStandingCeilingLeavesTheSwimAndItsCarryIntact() throws Exception {
        swim(1.8F, TURN);
    }

    @Test
    void aSwimmingCeilingStopsTheRiseAndItsCarry() throws Exception {
        swim(0.6F, TURN);
    }

    @Test
    void withholdingBeyondTheReportingRadiusFlags() throws Exception {
        swim(1.8F, 3.0F);
        swim(1.8F, 19.0F);
    }

    private static void swim(float height, float pitch) throws Exception {
        try (var f = JavaTickFixture.olderHost(ProtocolVersion.V26_2, ClientVersion.V_26_2)) {
            f.player.compensatedWorld.updateBlock(new BlockPos(0, ROOF, 0), BlockIds.STONE.defaultState());
            f.water(new BlockPos(-2, FLOOR_Y, -2), new BlockPos(2, ROOF - 1, 2));
            Vec3 start = new Vec3(0.5, ROOF - (double) height - 0.02, 0.5);
            f.player.pose = Pose.SWIMMING;
            f.place(start.add(0, 0, -0.5), Vec3.ZERO);
            f.player.swimState.onClientTick(true, false, false);
            f.player.isSprinting = true;
            f.player.sprintState.onClientTick(true);
            f.input(new ServerboundPlayerInput(true, false, false, false, true, false, true));

            double gap = ROOF - (start.y + 0.6F);
            reset(f, start, 1);
            f.player.yRot = FIRST;
            Vec3 sent = start.add(0, Math.min(gap, rise(0, FIRST)), FORWARD);
            assertExact(f.tick(sent, false));
            reset(f, start, 2);
            assertEquals(sent, f.player.packetStateData.lastSentTickPosition);
            double attempted = rise(0, pitch);
            float angle = YAW * (float) (Math.PI / 180.0);
            double x = -FORWARD * VanillaMath.sin(ClientVersion.V_26_2, angle);
            double z = FORWARD * VanillaMath.cos(ClientVersion.V_26_2, angle);
            Vec3 hidden = start.add(x, Math.min(gap, attempted), z);
            var rot = new ServerboundMovePlayer(0, 0, 0, YAW, pitch, false, false, false, true);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
            f.tickEnd();
            var processor = f.player.checkManager.getSimulationProcessor();
            PredictionResult result = processor.getLastPrediction();
            if (pitch != TURN) {
                assertTrue(hidden.distanceTo(sent) > 2.0E-4);
                assertRejected(result, "VerticalOffset");
                return;
            }
            assertTrue(hidden.distanceTo(sent) <= 2.0E-4);
            assertExact(result);
            assertEquals(0, hidden.distanceTo(new Vec3(f.player.x, f.player.y, f.player.z)), 1.0E-9);
            // Entity#restituteMovementAfterCollisions zeroes Y at the roof before travelInWater applies drag.
            Vec3 carry = new Vec3(x * 0.9F, attempted > gap ? 0.0 : attempted * 0.8F, z * 0.9F);
            assertTrue(
                    processor.getValidPlayerStartingVels().stream().anyMatch(v -> v.distanceTo(carry) < 1.0E-9),
                    processor.getValidPlayerStartingVels().toString());
            // Turn down away from a real ceiling so it cannot hide an incorrect carry on the following tick.
            f.player.yRot = attempted > gap ? 60.0F : pitch;
            assertExact(f.tick(hidden.add(carry.x + x, rise(carry.y, f.player.yRot), carry.z + z), false));
        }
    }

    /**
     * A falling column pushes the swim down by 0.014 before its jump and pull. The rise ends below the ceiling a standing
     * box would meet, but the client swims, so nothing stops it.
     */
    @Test
    void aSwimInAFallingColumnRisesPastAStandingCeiling() throws Exception {
        assertExact(swimUpAFallingColumn(-6.2F));
    }

    @Test
    void aRiseBeyondTheOneInAFallingColumnFlags() throws Exception {
        assertRejected(swimUpAFallingColumn(-30.0F), "VerticalOffset");
    }

    private static PredictionResult swimUpAFallingColumn(float pitch) throws Exception {
        try (var f = JavaTickFixture.olderHost(ProtocolVersion.V26_2, ClientVersion.V_26_2)) {
            for (int y = FLOOR_Y; y <= ROOF; y++) {
                for (int x = -1; x <= 1; x++) {
                    for (int z = -1; z <= 1; z++) {
                        f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), BlockIds.STONE.defaultState());
                    }
                }
            }
            f.water(new BlockPos(0, FLOOR_Y, 0), new BlockPos(0, ROOF - 1, 0));
            int falling = DataTables.defaults().registry().with(BlockIds.WATER.defaultState(), "level", "8");
            for (int y = FLOOR_Y; y < ROOF; y++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(0, y, 0), falling);
            }
            for (int i = 0; i < 3; i++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            Vec3 start = new Vec3(0.5, ROOF - (double) 1.8F - 0.021, 0.5);
            f.player.pose = Pose.SWIMMING;
            f.place(start, Vec3.ZERO);
            f.player.swimState.onClientTick(true, false, false);
            f.player.isSprinting = true;
            f.player.sprintState.onClientTick(true);
            f.input(new ServerboundPlayerInput(true, false, false, false, true, false, true));

            reset(f, start, 1);
            f.player.yRot = -6.2F;
            assertExact(f.tick(start.add(0, rise(-0.014, -6.2F), FORWARD), false));
            reset(f, start, 2);
            var rot = new ServerboundMovePlayer(0, 0, 0, 0, pitch, false, false, false, true);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
            f.tickEnd();
            return f.player.checkManager.getSimulationProcessor().getLastPrediction();
        }
    }

    // LivingEntity#jumpInLiquid, then Player#travel's pull toward the look.
    private static double rise(double carry, float pitch) {
        double look = -VanillaMath.sin(ClientVersion.V_26_2, pitch * (float) (Math.PI / 180.0));
        double y = carry + 0.04F;
        return y + (look - y) * (look < -0.2 ? 0.085 : 0.06);
    }

    // ClientPacketListener#handleMovePlayer echoes the target without changing LocalPlayer#sendPosition's xLast.
    private static void reset(JavaTickFixture f, Vec3 start, int id) {
        int leading = f.player.sendTrailingTransaction();
        f.player
                .getSetbackTeleportUtil()
                .javaTeleports()
                .addSentTeleport(start, Vec3.ZERO, leading, new RelativeFlag(0), true, id, 0, 0, 0, 0);
        int trailing = f.player.sendTrailingTransaction();
        f.pongThrough(leading);
        f.acceptTeleport(id);
        f.player.yRot = 0;
        assertTrue(f.move(start, false).answersTeleport());
        f.pongThrough(trailing);
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
