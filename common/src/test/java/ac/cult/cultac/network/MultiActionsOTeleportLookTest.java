package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsO;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.events.packets.listeners.PacketPlayerWindow;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundOpenScreen;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerLookAt;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.TeleportAcceptData;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A server teleport turns a player whose chest is open. LocalPlayer#sendPosition sends the new look on the next tick; a
 * move after the answer can also carry no look at all.
 */
class MultiActionsOTeleportLookTest {
    private static final int CHEST = 2;
    private static final int TELEPORT = 9000;
    private static final int BOAT = 100;
    private static final int DRIVER = 101;
    private static final Vec3 AT = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);
    // The same direction as GIVEN, two revolutions on.
    private static final float SENT = 745.0F;
    private static final float GIVEN = 25.0F;
    private static final float PITCH = -26.5F;
    private static final float GIVEN_PITCH = 10.0F;
    private static final float BOAT_YAW = 0;
    private static final float LOOK_AT_YAW = -123.69F;
    private static final RelativeFlag LOOK_RELATIVE =
            new RelativeFlag(RelativeFlag.Y_ROT.getMask() | RelativeFlag.X_ROT.getMask());

    /** The answer names the yaw within half a turn of 0, the looks around it count the turns: the direction is the same. */
    @Test
    void anAnswerWithTheGivenYawWithoutItsWholeTurnsIsNoTurn() throws Exception {
        for (boolean latest : new boolean[] {false, true}) {
            for (float[] look : new float[][] {{SENT, GIVEN}, {-477.44992F, -117.449905F}, {-337.9499F, 22.050097F}}) {
                try (var f = latest ? chestOpen(ProtocolVersion.MODEL, ClientVersion.V_26_3) : chestOpen()) {
                    if (look[0] != SENT) look(f, look[0], PITCH);
                    double before = violations(f);
                    teleport(f, LOOK_RELATIVE, look[0], PITCH, AT, look[1], PITCH);
                    move(f);
                    assertEquals(before, violations(f), "latest " + latest + ", sent " + look[0]);
                    look(f, look[0] + 1.0F, PITCH);
                    assertEquals(before + 1, violations(f), "a turn after it, latest " + latest + ", sent " + look[0]);
                }
            }
        }
    }

    @Test
    void anAnswerWithTheGivenYawAndAnotherPitchIsATurn() throws Exception {
        try (var f = chestOpen()) {
            teleport(f, LOOK_RELATIVE, SENT, PITCH, AT, GIVEN, GIVEN_PITCH);
            move(f);
            assertEquals(1, violations(f));
        }
    }

    @Test
    void theLastSentLookSentAgainAfterSeveralMovesFlags() throws Exception {
        try (var f = chestOpen()) {
            teleport(f);
            for (int i = 0; i < 5; i++) move(f);
            look(f, SENT, PITCH);
            assertEquals(1, violations(f));
        }
    }

    @Test
    void theLookOfAServerLookAtAfterTheTeleportIsNoTurn() throws Exception {
        for (boolean moved : new boolean[] {false, true}) {
            try (var f = chestOpen(ProtocolVersion.MODEL, ClientVersion.V_26_3)) {
                teleport(f);
                if (moved) move(f);
                lookAt(f);
                look(f, f.player.xRot, f.player.yRot);
                assertEquals(0, violations(f), "moved " + moved);
            }
        }
    }

    /** The boat turns only the yaw: the pitch stays the teleport's. */
    @Test
    void aBoatMountKeepsTheTeleportsPitch() throws Exception {
        for (boolean latest : new boolean[] {false, true}) {
            for (float sent : new float[] {GIVEN_PITCH, PITCH}) {
                try (var f = latest ? chestOpen(ProtocolVersion.MODEL, ClientVersion.V_26_3) : chestOpen()) {
                    teleport(f, AT, GIVEN, GIVEN_PITCH);
                    move(f);
                    mountBoat(f);
                    look(f, BOAT_YAW, sent);
                    f.tickEnd();
                    assertEquals(sent == GIVEN_PITCH ? 0 : 1, violations(f), "latest " + latest + ", sent " + sent);
                }
            }
        }
    }

    /**
     * ClientPacketListener#handleLookAt turns the player to an entity from the client's own copy of it, which the
     * engine does not place here: it holds the last sent look, and no look the client held before is the look_at's.
     */
    @Test
    void aLookHeldBeforeAServerLookAtAtAnEntityFlags() throws Exception {
        for (boolean latest : new boolean[] {false, true}) {
            for (float sent : new float[] {GIVEN, SENT}) {
                try (var f = latest ? chestOpen(ProtocolVersion.MODEL, ClientVersion.V_26_3) : chestOpen()) {
                    f.player.compensatedEntities.addEntity(
                            DRIVER, EntityTypeIds.ZOMBIE, new Vec3(AT.x + 3.0, AT.y, AT.z - 2.0), 0, 0, 0);
                    teleport(f);
                    move(f);
                    sendLookAt(f, new ClientboundPlayerLookAt(false, AT.x, AT.y, AT.z, true, DRIVER, true));
                    assertEquals(SENT, f.player.xRot, "the engine placed the look_at");
                    look(f, sent, PITCH);
                    assertEquals(1, violations(f), "latest " + latest + ", sent " + sent);
                }
            }
        }
    }

    /**
     * LocalPlayer#tick sends a passenger's Rot on every tick, so no unmodified passenger makes a move without a look.
     * One the timer rejects still puts the last sent look back.
     */
    @Test
    void aPassengersMoveWithoutALookFlags() throws Exception {
        for (boolean latest : new boolean[] {false, true}) {
            try (var f = latest ? chestOpen(ProtocolVersion.MODEL, ClientVersion.V_26_3) : chestOpen()) {
                mountBoat(f);
                f.tickEnd();
                look(f, GIVEN, PITCH);
                double before = violations(f);
                teleportPassenger(f);
                assertEquals(GIVEN, f.player.xRot, "the teleport turned the passenger");
                rejectedPassengerMove(f);
                assertEquals(SENT, f.player.xRot, "the rejected move did not put the last sent look back");
                look(f, SENT, PITCH);
                assertEquals(before + 1, violations(f), "latest " + latest);
            }
        }
    }

    private static JavaTickFixture chestOpen() throws Exception {
        return chestOpen(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
    }

    private static JavaTickFixture chestOpen(ProtocolVersion protocol, ClientVersion client) throws Exception {
        var f = new JavaTickFixture(protocol, client);
        MultiActionsO check = f.player.checkManager.getCheck(MultiActionsO.class);
        f.player.setExperimentalChecks(true);
        check.setEnabled(true);
        check.reload();
        check.violations = 0;
        f.place(AT, Vec3.ZERO);
        f.tickEnd();
        look(f, SENT, PITCH);
        var packet = new ClientboundOpenScreen(CHEST, "minecraft:generic_9x3");
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.OPEN_SCREEN, packet, false);
        new PacketPlayerWindow().onOpenScreen(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.tickEnd();
        f.tickEnd();
        assertEquals(0, violations(f), "the open");
        return f;
    }

    /**
     * A teleport in place to {@link #GIVEN}, answered with the PosRot ClientPacketListener#handleMovePlayer sends, or
     * from 26.3 with the acceptance alone.
     */
    private static void teleport(JavaTickFixture f) {
        teleport(f, AT, GIVEN);
        assertEquals(GIVEN, f.player.xRot, "the teleport did not turn the player");
    }

    /** ClientPacketListener#handleMovePlayer leaves a passenger as it is and answers with its own seat and look. */
    private static void teleportPassenger(JavaTickFixture f) {
        teleport(f, f.player.compensatedEntities.passengerReportPosition(), f.player.xRot);
    }

    private static void teleport(JavaTickFixture f, Vec3 at, float yaw) {
        teleport(f, at, yaw, PITCH);
    }

    private static void teleport(JavaTickFixture f, Vec3 at, float yaw, float pitch) {
        teleport(f, new RelativeFlag(0), GIVEN, pitch, at, yaw, pitch);
    }

    /** A teleport that gives {@code givenYaw} and {@code givenPitch}, answered from {@code at} with {@code yaw} and {@code pitch}. */
    private static void teleport(
            JavaTickFixture f, RelativeFlag relative, float givenYaw, float givenPitch, Vec3 at, float yaw,
            float pitch) {
        f.player
                .getSetbackTeleportUtil()
                .javaTeleports()
                .addSentTeleport(AT, Vec3.ZERO, f.player.sendTrailingTransaction(), relative, false,
                        TELEPORT, SENT, PITCH, givenYaw, givenPitch);
        f.pongThrough(f.player.lastTransactionSent.get());
        boolean answersInAcceptance = f.player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3);
        var ack = new ServerboundAcceptTeleportation(
                TELEPORT, answersInAcceptance ? new Vec3d(at.x, at.y, at.z) : null, yaw, pitch);
        new PacketServerTeleport()
                .onAcceptTeleportation(f.event(ServerboundPackets.ACCEPT_TELEPORTATION, ack), f.player, ack);
        if (answersInAcceptance) return;
        var answer = new ServerboundMovePlayer(at.x, at.y, at.z, yaw, pitch, false, false, true, true);
        var event = f.event(ServerboundPackets.MOVE_PLAYER, answer);
        f.listener.onMovePlayer(event, f.player, answer);
        assertTrue(event.answersTeleport(), "the PosRot did not answer the teleport");
    }

    private static void lookAt(JavaTickFixture f) {
        sendLookAt(f, new ClientboundPlayerLookAt(false, AT.x + 3.0, AT.y + 1.0, AT.z - 2.0, false, 0, false));
        assertEquals(LOOK_AT_YAW, f.player.xRot, 1e-4F, "the look_at did not turn the player");
    }

    private static void sendLookAt(JavaTickFixture f, ClientboundPlayerLookAt packet) {
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.PLAYER_LOOK_AT, packet, false);
        new PacketServerTeleport().onPlayerLookAt(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void mountBoat(JavaTickFixture f) {
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, AT, BOAT_YAW, 0, 0);
        f.player.compensatedEntities.addEntity(DRIVER, EntityTypeIds.ZOMBIE, AT, 0, 0, 0);
        f.setPassengers(BOAT, List.of(DRIVER, f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
    }

    private static void move(JavaTickFixture f) {
        send(f, new ServerboundMovePlayer(AT.x, AT.y, AT.z, 0, 0, true, false, true, false));
    }

    /** The part of a timer's rejection that takes the look; a rider's move without a look reaches no other. */
    private static void rejectedPassengerMove(JavaTickFixture f) throws Exception {
        var claim = CheckManagerListener.class.getDeclaredMethod("claimRejectedTickMovement",
                CultPlayer.class, ServerboundMovePlayer.class, Vec3.class, TeleportAcceptData.class);
        claim.setAccessible(true);
        var packet = new ServerboundMovePlayer(AT.x, AT.y, AT.z, 0, 0, true, false, true, false);
        claim.invoke(null, f.player, packet, AT, new TeleportAcceptData());
        f.tickEnd();
    }

    private static void look(JavaTickFixture f, float yaw, float pitch) {
        send(f, new ServerboundMovePlayer(0, 0, 0, yaw, pitch, true, false, false, true));
    }

    private static void send(JavaTickFixture f, ServerboundMovePlayer packet) {
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
    }

    private static double violations(JavaTickFixture f) {
        return f.player.checkManager.getCheck(MultiActionsO.class).getViolations();
    }
}
