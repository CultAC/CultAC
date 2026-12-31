package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRespawn;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.utils.math.Vec3;
import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * A change of dimension keeps the player's velocity, and the player_position behind it turns that velocity from the
 * look the client holds when it handles the packet, which the mouse has moved since the last report, to the packet's
 * absolute look.
 */
class JavaKeptVelocityTurnTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final Set<Relative> KEPT =
            EnumSet.of(Relative.DELTA_X, Relative.DELTA_Y, Relative.DELTA_Z, Relative.ROTATE_DELTA);
    private static final int KEEP_ALL =
            ClientboundRespawn.KEEP_ATTRIBUTE_MODIFIERS | ClientboundRespawn.KEEP_ENTITY_DATA;

    private static final Vec3 LANDING = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final float YAW = 90.0F;
    private static final float PITCH = 28.787327F;
    /** The recorded fall before the change of dimension, and the look the client reported with it. */
    private static final Vec3 FALL = afterAirTick(new Vec3(-0.0400856642509666, -0.3043168274575443, -0.08814104170431847));

    private static final float REPORTED_YAW = -2094.7507F;
    private static final float REPORTED_PITCH = 33.313103F;
    /** The recorded first move after player_loaded. */
    private static final Vec3 FIRST_MOVE = new Vec3(-0.027016123466196973, 0.0, -0.02826919369472297);

    @Test
    void theKeysOfTheFirstTickAddToTheTurnedVelocity() throws Exception {
        try (var f = arrival(ClientVersion.V_26_3, FORWARD, LANDING, KEPT)) {
            Vec3 input = new Vec3(-0.02F * 0.98F, 0.0, 0.0);
            PredictionResult first = f.tick(LANDING.add(FIRST_MOVE).add(input), true);
            assertTrue(exact(first), describe(first));
        }
    }

    /** The falling client's change of dimension, with the ticks LocalPlayer#tick skips until the level has loaded. */
    private static JavaTickFixture arrival(
            ClientVersion client, ServerboundPlayerInput keys, Vec3 target, Set<Relative> relatives) throws Exception {
        return arrival(client, keys, target, relatives, FALL, REPORTED_YAW, REPORTED_PITCH, PITCH);
    }

    private static JavaTickFixture arrival(
            ClientVersion client,
            ServerboundPlayerInput keys,
            Vec3 target,
            Set<Relative> relatives,
            Vec3 fall,
            float yaw,
            float pitch,
            float targetPitch)
            throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, client);
        f.player.entityID = 7;
        f.player.nettyScheduler.removeScheduler();
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.place(new Vec3(0.5, FLOOR_Y + 9, 0.5), fall);
        f.player.xRot = yaw;
        f.player.yRot = pitch;
        f.input(keys);
        f.player.sendTransaction();
        f.pongThrough(f.player.lastTransactionSent.get());
        DeadPlayerSetbackTest.respawn(
                f, KEEP_ALL, f.player.compensatedWorld.getLastClientboundDimension().dimension());
        f.pongThrough(f.player.lastTransactionSent.get());
        f.playerPosition(target, Vec3.ZERO, YAW, targetPitch, relatives);
        for (int tick = 0; tick < 3; tick++) f.tickEnd();
        f.player.packetStateData.playerLoadedIntoLevel = true;
        return f;
    }

    private static Vec3 afterAirTick(Vec3 move) {
        return new Vec3(move.x * 0.91F, (move.y - 0.08) * 0.98F, move.z * 0.91F);
    }
}
