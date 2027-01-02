package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.checks.impl.badpackets.BadPacketsJ;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundContainerClose;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPong;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.math.Vec3;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

/**
 * A use_item sent on a frame between two client ticks carries that frame's camera rotation, which lies on the mouse
 * path from the rotation the client held to the next tick's rotation. A rotation off that path still flags.
 */
class BadPacketsJFrameUseTest {
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);

    // A pitch held at -90 while the yaw turns back
    private static final float HELD_YAW = 228.63352966308594f;
    private static final float UP = -90.0f;

    // A frame use whose pitch left a held -90 and came back before the tick
    private static final float STILL_YAW = 715.0f;
    private static final float STILL_USE_PITCH = -89.9000015258789f;

    @Test
    void aUseOffThePathOfATickWithoutMovementFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            var t = new Ticks(f, HELD_YAW, UP);

            t.useItem(HELD_YAW + 10.0f, UP);
            t.pong();
            f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_4", "V_26_4_1"})
    void aFrameUseOffAStillRotationAndBackIsOnThePath(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            var t = new Ticks(f, STILL_YAW, UP);

            t.useItem(STILL_YAW, STILL_USE_PITCH);
            f.tickEnd();
            assertEquals(0, t.check.getViolations());
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_4", "V_26_4_1"})
    void aFrameUseFarOffAStillRotationFlags(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            var t = new Ticks(f, STILL_YAW, UP);

            t.useItem(STILL_YAW, UP + 10.0f);
            f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    /** The client answers a teleport that states a look and sends no rotation until its mouse moves. */
    @Test
    void aUseWithTheLookAnAnsweredTeleportStatedDoesNotFlag() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            var t = new Ticks(f, HELD_YAW, -20.0f);
            teleport(f);

            t.useItem(90.0f, 0.0f);
            t.pos();
            f.tickEnd();
            t.useItem(90.0f, 0.0f);
            f.tickEnd();
            assertEquals(0, t.check.getViolations());

            t.useItem(95.0f, 0.0f);
            t.pos();
            f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void aUseWithTheTeleportsLookAfterTheClientTurnedFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            var t = new Ticks(f, HELD_YAW, -20.0f);
            teleport(f);
            t.posRot(180.0f, 30.0f);
            f.tickEnd();

            t.useItem(90.0f, 0.0f);
            t.pos();
            f.tickEnd();
            assertEquals(1, t.check.getViolations());
        }
    }

    private static void teleport(JavaTickFixture f) {
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.playerPosition(START, Vec3.ZERO, 90.0f, 0.0f, Set.of());
    }

    private static final class Ticks {
        final JavaTickFixture f;
        final BadPacketsJ check;
        int sequence;

        /** The client stands at START and last sent the given rotation. */
        Ticks(JavaTickFixture f, float yaw, float pitch) {
            this.f = f;
            check = f.player.checkManager.getListener(BadPacketsJ.class);
            f.place(START, Vec3.ZERO);
            posRot(yaw, pitch);
            f.tickEnd();
        }

        void useItem(float yaw, float pitch) {
            useItem(Hand.MAIN_HAND, yaw, pitch);
        }

        void useItem(Hand hand, float yaw, float pitch) {
            var packet = new ServerboundUseItem(hand, ++sequence, yaw, pitch);
            f.listener.onUseItem(f.event(ServerboundPackets.USE_ITEM, packet), f.player, packet);
        }

        /** The client closes a screen on a frame before the tick. */
        void closeScreen() {
            f.event(ServerboundPackets.CONTAINER_CLOSE, new ServerboundContainerClose(0));
        }

        /** A pong answering one of the server's pings. */
        void pong() {
            f.event(ServerboundPackets.PONG, new ServerboundPong(++sequence))
                    .setAcceptedTransactionResponse(true);
        }

        void posRot(float yaw, float pitch) {
            move(new ServerboundMovePlayer(START.x, START.y, START.z, yaw, pitch, true, false, true, true));
        }

        void pos() {
            move(new ServerboundMovePlayer(START.x, START.y, START.z, 0, 0, true, false, true, false));
        }

        private void move(ServerboundMovePlayer packet) {
            PacketReceiveEvent<ServerboundMovePlayer> event = f.event(ServerboundPackets.MOVE_PLAYER, packet);
            f.listener.onMovePlayer(event, f.player, packet);
        }
    }
}
