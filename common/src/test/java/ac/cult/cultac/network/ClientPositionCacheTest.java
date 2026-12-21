package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import ac.cult.cultac.checks.impl.badpackets.BadPacketsV;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.utils.math.Vec3;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class ClientPositionCacheTest {
    // Past ServerGamePacketListenerImpl#clampVertical; a server teleport places the client there unclamped.
    private static final Vec3 ABOVE_CLAMP = new Vec3(0.5, 5.0E7, 0.5);

    @Test
    void aFallPastTheServerCoordinateClampMovesTheSendPositionCache() throws Exception {
        try (var ignored = JavaTickFixture.observeOnly();
                var f = teleportedAboveClamp()) {
            double y = ABOVE_CLAMP.y;
            double velocity = 0.0;
            for (int tick = 0; tick < 10; tick++) {
                y += velocity;
                positionTick(f, y);
                velocity = (velocity - 0.08) * (double) 0.98F;
            }
            assertEquals(0, f.player.checkManager.getCheck(BadPacketsV.class).getViolations());
        }
    }

    @Test
    void repeatedPositionsPastTheServerCoordinateClampFlag() throws Exception {
        try (var ignored = JavaTickFixture.observeOnly();
                var f = teleportedAboveClamp()) {
            for (int tick = 0; tick < 10; tick++) positionTick(f, ABOVE_CLAMP.y);
            assertEquals(9, f.player.checkManager.getCheck(BadPacketsV.class).getViolations());
        }
    }

    private static JavaTickFixture teleportedAboveClamp() throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.V26_2, ClientVersion.V_26_2);
        f.player.setExperimentalChecks(true);
        f.place(new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5), Vec3.ZERO);
        int transaction = f.player.sendTrailingTransaction();
        f.player
                .getSetbackTeleportUtil()
                .javaTeleports()
                .addSentTeleport(ABOVE_CLAMP, Vec3.ZERO, transaction, new RelativeFlag(0), true, 7, 0, 0, 0, 0);
        f.pongThrough(transaction);
        f.acceptTeleport(7);
        var echo =
                new ServerboundMovePlayer(ABOVE_CLAMP.x, ABOVE_CLAMP.y, ABOVE_CLAMP.z, 0, 0, false, false, true, true);
        var event = f.event(ServerboundPackets.MOVE_PLAYER, echo);
        f.listener.onMovePlayer(event, f.player, echo);
        assertTrue(event.answersTeleport());
        return f;
    }

    private static void positionTick(JavaTickFixture f, double y) {
        var packet = new ServerboundMovePlayer(ABOVE_CLAMP.x, y, ABOVE_CLAMP.z, 0, 0, false, false, true, false);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
    }

    @Test
    void teleportResponseDoesNotReplaceTheSendPositionCache() throws Exception {
        try (var services = new RecordConsumerServices();
                var f = new RecordReceiveFixture(ProtocolVersion.V26_2)) {
            var check = spy(new BadPacketsV(f.player));
            doReturn(true).when(check).alert(any(Supplier.class));
            f.player.setExperimentalChecks(true);
            f.player.lastX = 0.5;
            f.player.lastY = 64.0;
            f.player.lastZ = 0.5;
            var packet = new ServerboundMovePlayer(0.5, 64.0, 0.5, 0, 0, true, false, true, false);
            var event = new PacketReceiveEvent<>(f.user, ConnectionPhase.PLAY, ServerboundPackets.MOVE_PLAYER, packet);
            var sent = f.player.packetStateData.sentPositionCache;
            event.setAnswersTeleport(true);
            check.onMovePlayer(event, f.player, packet);
            event.setAnswersTeleport(false);
            sent.onTickMovement(true, new Vec3(0.5, 64.0, 0.5));
            check.onMovePlayer(event, f.player, packet);
            assertEquals(0, check.getViolations());
            sent.onTickMovement(true, new Vec3(0.5, 64.0, 0.5));
            check.onMovePlayer(event, f.player, packet);
            assertEquals(1, check.getViolations());
            sent.onNewLocalPlayer();
            sent.onTickMovement(true, new Vec3(0.5, 64.0, 0.5));
            check.onMovePlayer(event, f.player, packet);
            assertEquals(1, check.getViolations());
        }
    }
}
