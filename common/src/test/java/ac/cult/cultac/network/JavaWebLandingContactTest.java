package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.RESTING_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.MovementEffect;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class JavaWebLandingContactTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final Vec3 TARGET = new Vec3(0.58, FLOOR_Y, 0.346);
    private static final double WALL = 0.6F / 2;

    /** Starting from rest, forward input spends the web. The next travel lands against a wall and keeps its X. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void landingAfterWalkingOutOfAWebCarriesOnlyTheFreeAxis(boolean excess) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
                var ignored = observeOnly()) {
            var player = f.player;
            player.compensatedEntities.getSelf().addPotionEffect(MovementEffect.WEAVING, 0);
            player.compensatedWorld.updateBlock(new BlockPos(1, FLOOR_Y, 0), BlockIds.COBWEB.defaultState());
            Vec3 start = new Vec3(0.63, FLOOR_Y, 0.6);
            f.place(start, new Vec3(0, RESTING_Y, 0));
            f.input(FORWARD);
            f.command(PlayerCommandAction.START_SPRINTING);
            clean(travel(f, start.add(forward(f, -133, 0.13F)), -133, true, false));

            // ClientPacketListener#handleMovePlayer answers the ID, then echoes the position before travel.
            int ping = player.sendTrailingTransaction();
            player.getSetbackTeleportUtil()
                    .javaTeleports()
                    .addSentTeleport(TARGET, Vec3.ZERO, ping, new RelativeFlag(0), false, 1, -133, 0, -133, 0);
            f.pongThrough(ping);
            f.acceptTeleport(1);
            position(f, TARGET, -133, false, false);
            assertTrue(player.getSetbackTeleportUtil().pendingTeleports.isEmpty());
            f.pongThrough(player.sendTrailingTransaction());

            // WebBlock#entityInside with Weaving halves X/Z. Entity#move clears deltaMovement.
            Vec3 exit = TARGET.add(forward(f, -132, 0.13F).scale(0.5));
            clean(travel(f, exit, -132, false, false));
            player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, -1), BlockIds.STONE.defaultState());
            Vec3 air = forward(f, -158, 0.025999999F);
            assertTrue(exit.z > WALL && exit.z + air.z < WALL);
            Vec3 landing = exit.add(air.x, 0, WALL - exit.z);
            assertTrue(landing.x + WALL < 1);
            clean(travel(f, landing, -158, true, true));

            // LocalPlayer stops sprinting after the head-on collision. LivingEntity#travelInAir took
            // friction before landing, so the unclipped X contributes air drag times its full speed.
            f.command(PlayerCommandAction.STOP_SPRINTING);
            double carry = air.x * 0.91F;
            double x = carry + forward(f, -132, 0.1F).x;
            assertTrue(landing.x + x + WALL > 1);
            if (excess) x += 0.05;
            var result = travel(f, landing.add(x, 0, 0), -132, true, true);
            if (excess) assertRejected(result, "Speed");
            else clean(result);
        }
    }

    private static Vec3 forward(JavaTickFixture f, float yaw, float speed) {
        return ClientMoveInput.of(f, FORWARD, 1.0F, speed, yaw);
    }

    private static void position(JavaTickFixture f, Vec3 at, float yaw, boolean ground, boolean contact) {
        var packet = new ServerboundMovePlayer(at.x, at.y, at.z, yaw, 0, ground, contact, true, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
    }

    private static PredictionResult travel(JavaTickFixture f, Vec3 at, float yaw, boolean ground, boolean contact) {
        var sim = f.player.checkManager.getSimulationProcessor();
        var before = sim.getLastPrediction();
        position(f, at, yaw, ground, contact);
        f.tickEnd();
        assertNotSame(before, sim.getLastPrediction());
        return sim.getLastPrediction();
    }

    private static void clean(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
