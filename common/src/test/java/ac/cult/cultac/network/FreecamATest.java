package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.badpackets.FreecamA;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.data.SentPositionCache;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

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
    void repeatedPositionsEveryTickFlag() throws Exception {
        try (var f = standing(new JavaTickFixture())) {
            for (int tick = 0; tick < 4; tick++) positionTick(f);
            assertEquals(0, violations(f));
            positionTick(f);
            assertEquals(1, violations(f));

            for (int tick = 0; tick < 15; tick++) positionTick(f);
            assertEquals(4, violations(f));
        }
    }

    @Test
    void positionsAndUnchangedPositionRotationsFlagTogether() throws Exception {
        try (var f = standing(new JavaTickFixture())) {
            positionTick(f);
            posRotTick(f, YAW, PITCH);
            positionTick(f);
            posRotTick(f, YAW, PITCH);
            assertEquals(0, violations(f));
            positionTick(f);
            assertEquals(1, violations(f));
        }
    }

    @Test
    void repeatedPositionsSpreadOverIdleTicksFlag() throws Exception {
        try (var f = standing(new JavaTickFixture())) {
            for (int hit = 0; hit < 5; hit++) {
                for (int tick = 0; tick < 3; tick++) f.tickEnd();
                positionTick(f);
            }
            assertEquals(1, violations(f));
        }
    }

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
    void teleportAnswersEveryTickDoNotFlag() throws Exception {
        try (var f = standing(new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11))) {
            for (int tick = 0; tick < 20; tick++) {
                int id = 100 + tick;
                int transaction = f.player.sendTrailingTransaction();
                f.player
                        .getSetbackTeleportUtil()
                        .javaTeleports()
                        .addSentTeleport(
                                STANDING,
                                Vec3.ZERO,
                                transaction,
                                new RelativeFlag(0),
                                false,
                                id,
                                YAW,
                                PITCH,
                                YAW,
                                PITCH);
                f.pongThrough(transaction);
                f.acceptTeleport(id);
                var echo = move(f, posRot(YAW, PITCH));
                assertTrue(echo.answersTeleport(), "echo " + tick);
                f.tickEnd();
            }
            assertEquals(0, violations(f));
        }
    }

    @Test
    void teleportAnswersFollowedByThatTicksPositionDoNotFlag() throws Exception {
        Vec3 aside = STANDING.add(0.25, 0, 0);
        try (var f = standing(new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11))) {
            for (int tick = 0; tick < 20; tick++) {
                Vec3 to = tick % 2 == 0 ? aside : STANDING;
                int id = 100 + tick;
                int transaction = f.player.sendTrailingTransaction();
                f.player
                        .getSetbackTeleportUtil()
                        .javaTeleports()
                        .addSentTeleport(
                                to, Vec3.ZERO, transaction, new RelativeFlag(0), false, id, YAW, PITCH, YAW, PITCH);
                f.pongThrough(transaction);
                f.acceptTeleport(id);
                var echo = move(f, new ServerboundMovePlayer(to.x, to.y, to.z, YAW, PITCH, true, false, true, true));
                assertTrue(echo.answersTeleport(), "echo " + tick);
                move(f, new ServerboundMovePlayer(to.x, to.y, to.z, 0, 0, true, false, true, false));
                f.tickEnd();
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

    @Test
    void aRiderDoesNotFlag() throws Exception {
        int boat = 22;
        Vec3 rest = new Vec3(0.5, FLOOR_Y + 2, 0.5);
        Vec3 seat = rest.add(0, -0.4125, 0);
        try (var f = new JavaTickFixture();
                var ignored = JavaTickFixture.observeOnly()) {
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            f.place(seat, Vec3.ZERO);
            f.player.compensatedEntities.addEntity(boat, EntityTypeIds.OAK_BOAT, rest, 0, YAW, 0);
            int trailing = f.startRiding(boat, 1, seat, rest, YAW, 0.0F);
            f.pongThrough(trailing - 1);
            f.acceptTeleport(1);
            move(f, new ServerboundMovePlayer(seat.x, seat.y, seat.z, YAW, PITCH, false, false, true, true));
            f.pongThrough(trailing);
            f.moveVehicle(rest, YAW, 0, true);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(f.player.compensatedEntities.getSelf().inVehicle());

            FreecamA check = f.player.checkManager.getCheck(FreecamA.class);
            SentPositionCache sent = f.player.packetStateData.sentPositionCache;
            var packet = new ServerboundMovePlayer(seat.x, seat.y, seat.z, YAW, PITCH, false, false, true, false);
            for (int tick = 0; tick < 20; tick++) {
                sent.onTickMovement(true, seat);
                check.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
                sent.onClientTickEnd();
            }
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
