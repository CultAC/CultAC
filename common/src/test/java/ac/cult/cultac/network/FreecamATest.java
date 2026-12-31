package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.checks.impl.badpackets.FreecamA;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * LocalPlayer#sendPosition sends a position only when the player moved more than 2.0E-4 from xLast or the 20-tick
 * positionReminder is due, and a rotation only when it differs from yRotLast/xRotLast.
 */
class FreecamATest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final Vec3 STANDING = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final float YAW = 10.0F;
    private static final float PITCH = 5.0F;

    @Test
    void thePositionReminderDoesNotFlag() throws Exception {
        try (var f = standing(new JavaTickFixture())) {
            for (int reminder = 0; reminder < 10; reminder++) {
                for (int tick = 0; tick < 19; tick++) f.tickEnd();
                positionTick(f);
            }
            assertEquals(0, violations(f));
        }
    }

    @Test
    void aNewLocalPlayerStartsTheBurstOver() throws Exception {
        try (var f = standing(new JavaTickFixture())) {
            for (int tick = 0; tick < 3; tick++) positionTick(f);
            f.player.packetStateData.sentPositionCache.onNewLocalPlayer();
            for (int tick = 0; tick < 5; tick++) positionTick(f);
            assertEquals(0, violations(f));
            positionTick(f);
            assertEquals(1, violations(f));
        }
    }

    @Test
    void positionRotationsTurningInPlaceDoNotFlag() throws Exception {
        try (var f = standing(new JavaTickFixture())) {
            for (int tick = 0; tick < 40; tick++) posRotTick(f, YAW + tick + 1, PITCH);
            assertEquals(0, violations(f));
        }
    }

    @Test
    void aSlowerBurstDoesNotFlag() throws Exception {
        try (var f = standing(new JavaTickFixture())) {
            for (int tick = 0; tick < 4; tick++) positionTick(f);
            for (int tick = 0; tick < 16; tick++) f.tickEnd();
            positionTick(f);
            positionTick(f);
            assertEquals(0, violations(f));
        }
    }

    private static JavaTickFixture standing(JavaTickFixture f) {
        f.place(STANDING, Vec3.ZERO);
        f.input(NONE);
        f.tick(STANDING, true);
        posRotTick(f, YAW, PITCH);
        return f;
    }

    private static void positionTick(JavaTickFixture f) {
        move(f, new ServerboundMovePlayer(STANDING.x, STANDING.y, STANDING.z, 0, 0, true, false, true, false));
        f.tickEnd();
    }

    private static void posRotTick(JavaTickFixture f, float yaw, float pitch) {
        move(f, posRot(yaw, pitch));
        f.tickEnd();
    }

    private static ServerboundMovePlayer posRot(float yaw, float pitch) {
        return new ServerboundMovePlayer(STANDING.x, STANDING.y, STANDING.z, yaw, pitch, true, false, true, true);
    }

    private static PacketReceiveEvent<ServerboundMovePlayer> move(JavaTickFixture f, ServerboundMovePlayer packet) {
        var event = f.event(ServerboundPackets.MOVE_PLAYER, packet);
        f.listener.onMovePlayer(event, f.player, packet);
        return event;
    }

    private static long violations(JavaTickFixture f) {
        return (long) f.player.checkManager.getCheck(FreecamA.class).getViolations();
    }
}
