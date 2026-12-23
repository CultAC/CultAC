package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.data.SetbackPosWithVector;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A server teleports a sprinting client to one spot every tick. Each tick then ends one input away from that spot, so
 * two ticks with nearly the same look end within LocalPlayer#sendPosition's 2.0E-4 of each other and the second sends
 * its rotation without its position. The client stands where that tick's keys and look moved it, and the next tick
 * starts from there.
 */
class JavaWithheldEndAfterTeleportTest {
    private static final Vec3 SPOT = new Vec3(0, FLOOR_Y, 0);
    private static final ServerboundPlayerInput FORWARD_LEFT =
            new ServerboundPlayerInput(true, false, true, false, false, false, false);
    /** Recorded from a 26.1 client. The travel of the tick without a position ends 1.57E-4 from {@link #SENT}. */
    private static final Vec3 SENT = SPOT.add(-0.021692700357228492, 0, -0.01433270960275443);

    private static final Vec3 NEXT = SPOT.add(-0.06508214918322887, 0, -0.03828169490030207);

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void theTickAfterAWithheldPositionStartsWhereTheKeysMovedTheClient(ClientVersion version) throws Exception {
        try (var f = withheld(version)) {
            PredictionResult next = tick(f, NEXT, 160.4156951904297F, -4.9982147216796875F, true);
            assertTrue(exact(next), describe(next));
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void aMoveLongerByTheThresholdAfterAWithheldPositionIsNotExact(ClientVersion version) throws Exception {
        try (var f = withheld(version)) {
            Vec3 longer = NEXT.add(-2.0E-4, 0, -2.0E-4);
            PredictionResult next = tick(f, longer, 160.4156951904297F, -4.9982147216796875F, true);
            assertFalse(exact(next), describe(next));
            assertTrue(next.hasEffectiveFlags(), describe(next));
        }
    }

    private static JavaTickFixture withheld(ClientVersion version) throws Exception {
        var f = new JavaTickFixture();
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        f.player.nettyScheduler.removeScheduler();
        f.player.packetStateData.playerLoadedIntoLevel = true;
        f.place(SPOT, Vec3.ZERO);
        SetbackFixtures.seedSafePosition(f.player, new SetbackPosWithVector(SPOT, Vec3.ZERO));
        PredictionResult stood = f.tick(SPOT, true);
        assertTrue(exact(stood), describe(stood));

        f.input(FORWARD_LEFT);
        f.command(PlayerCommandAction.START_SPRINTING);
        for (int tick = 0; tick < 2; tick++) {
            f.teleport(SPOT, new RelativeFlag(0));
            PredictionResult sent = tick(f, SENT, 168.45664978027344F, -3.0454063415527344F, false);
            assertTrue(exact(sent) || tick == 0, describe(sent));
        }
        f.teleport(SPOT, new RelativeFlag(0));
        rotation(f, 168.11204528808594F, -10.856637001037598F, false);
        f.tickEnd();
        return f;
    }

    private static PredictionResult tick(JavaTickFixture f, Vec3 to, float yaw, float pitch, boolean onGround) {
        f.player.xRot = yaw;
        f.player.yRot = pitch;
        return f.tick(to, onGround);
    }

    private static void rotation(JavaTickFixture f, float yaw, float pitch, boolean onGround) {
        var rot = new ServerboundMovePlayer(0, 0, 0, yaw, pitch, onGround, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
    }
}
