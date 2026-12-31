package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.movement.timer.DumbTimer;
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
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundOpenScreen;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerLookAt;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRotateHead;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.HeadRotation;
import ac.cult.cultac.utils.data.TeleportAcceptData;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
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
    private static final int HORSE = 102;
    private static final int RIDER = 103;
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

    @Test
    void aTeleportLookTheClientDoesNotSendIsNoTurn() throws Exception {
        try (var f = chestOpen()) {
            teleport(f);
            assertEquals(0, violations(f), "the answer");
            move(f);
            assertEquals(0, violations(f), "the move without a look");
            look(f, GIVEN, PITCH);
            assertEquals(0, violations(f), "the teleport's look");
        }
    }

    /** A teleport relative in its look gives the look the client holds: an answer turned from it is the player's turn. */
    @Test
    void aTurnInTheAnswerToARelativeTeleportFlagsOnTheMoveWithoutALook() throws Exception {
        for (boolean latest : new boolean[] {false, true}) {
            for (float turn : new float[] {10.0F, 2520.0F}) {
                try (var f = latest ? chestOpen(ProtocolVersion.MODEL, ClientVersion.V_26_3) : chestOpen()) {
                    teleportKeepingTheLook(f, SENT + turn);
                    assertEquals(0, violations(f), "the answer");
                    move(f);
                    assertEquals(1, violations(f), "latest " + latest + ", turn " + turn);
                }
            }
        }
    }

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

    /** The answer names the look the teleport gave, not the one the client held before it. */
    @Test
    void anAnswerWithAnotherYawTheTeleportGaveWithoutItsWholeTurnsIsNoTurn() throws Exception {
        RelativeFlag none = new RelativeFlag(0);
        for (boolean latest : new boolean[] {false, true}) {
            for (float[] look : new float[][] {
                {270.0F, 270.0F, -90.0F},
                {540.0F, 540.0F, 180.0F},
                {540.0F, 540.0F, -180.0F},
                {0, 745.3F, 25.299988F},
                {90.0F, 835.0F, 115.0F},
                {-720.0F, 25.299988F, 25.3F}
            }) {
                boolean relative = look[0] != look[1];
                try (var f = latest ? chestOpen(ProtocolVersion.MODEL, ClientVersion.V_26_3) : chestOpen()) {
                    float held = relative ? look[1] - look[0] : SENT;
                    if (held != SENT) look(f, held, PITCH);
                    double before = violations(f);
                    teleport(f, relative ? LOOK_RELATIVE : none, look[1], PITCH, AT, look[2], PITCH);
                    move(f);
                    assertEquals(before, violations(f), "latest " + latest + ", given " + look[1]);
                }
            }
        }
    }

    @Test
    void anAnswerWithinHalfATurnInAnotherDirectionIsATurn() throws Exception {
        for (boolean latest : new boolean[] {false, true}) {
            for (float answer : new float[] {GIVEN + 0.5F, GIVEN + 10.0F, GIVEN - 180.0F}) {
                try (var f = latest ? chestOpen(ProtocolVersion.MODEL, ClientVersion.V_26_3) : chestOpen()) {
                    teleport(f, LOOK_RELATIVE, SENT, PITCH, AT, answer, PITCH);
                    move(f);
                    assertEquals(1, violations(f), "latest " + latest + ", answer " + answer);
                }
            }
            // The teleport turns the client to another direction, and the answer names the one it held before.
            try (var f = latest ? chestOpen(ProtocolVersion.MODEL, ClientVersion.V_26_3) : chestOpen()) {
                teleport(f, new RelativeFlag(0), 90.0F, PITCH, AT, GIVEN, PITCH);
                move(f);
                assertEquals(1, violations(f), "latest " + latest + ", the direction held before");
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
    void aRelativeTeleportAnsweredWithTheLookItGivesIsNoTurn() throws Exception {
        for (boolean latest : new boolean[] {false, true}) {
            for (float given : new float[] {SENT, GIVEN}) {
                try (var f = latest ? chestOpen(ProtocolVersion.MODEL, ClientVersion.V_26_3) : chestOpen()) {
                    teleport(f, LOOK_RELATIVE, given, PITCH, AT, given, PITCH);
                    move(f);
                    assertEquals(0, violations(f), "latest " + latest + ", given " + given);
                }
            }
        }
    }

    @Test
    void theTeleportLookSentOnTheNextTickIsNoTurn() throws Exception {
        try (var f = chestOpen()) {
            teleport(f);
            look(f, GIVEN, PITCH);
            assertEquals(0, violations(f));
        }
    }

    /** Yaws whole turns apart are one direction. */
    @Test
    void theTeleportLookIsComparedByItsDirection() throws Exception {
        for (boolean latest : new boolean[] {false, true}) {
            for (float[] look : new float[][] {
                {GIVEN, SENT}, {179.25F, -180.75F}, {-130.0F, 230.0F}, {720.0F, 0.0F}
            }) {
                try (var f = latest ? chestOpen(ProtocolVersion.MODEL, ClientVersion.V_26_3) : chestOpen()) {
                    teleport(f, new RelativeFlag(0), look[0], PITCH, AT, look[0], PITCH);
                    look(f, look[1], PITCH);
                    assertEquals(0, violations(f), "latest " + latest + ", given " + look[0]);
                    look(f, look[1] + 0.5F, PITCH);
                    assertEquals(1, violations(f), "a turn after it, latest " + latest + ", given " + look[0]);
                }
            }
        }
    }

    @Test
    void anotherDirectionThanTheTeleportLookFlags() throws Exception {
        for (boolean latest : new boolean[] {false, true}) {
            for (HeadRotation sent : List.of(
                    new HeadRotation(SENT + 0.5F, PITCH),
                    new HeadRotation(SENT + 180.0F, PITCH),
                    new HeadRotation(SENT, PITCH + 0.5F))) {
                try (var f = latest ? chestOpen(ProtocolVersion.MODEL, ClientVersion.V_26_3) : chestOpen()) {
                    teleport(f);
                    look(f, sent.yaw(), sent.pitch());
                    assertEquals(1, violations(f), "latest " + latest + ", sent " + sent);
                }
            }
        }
    }

    @Test
    void aLaterLookUnderOtherWholeTurnsFlags() throws Exception {
        try (var f = chestOpen()) {
            teleport(f);
            look(f, GIVEN, PITCH);
            look(f, SENT, PITCH);
            assertEquals(1, violations(f));
        }
    }

    /** Yaws whole turns apart are one direction. */
    @Test
    void theTeleportLookSentWithItsWholeTurnsIsNoTurn() throws Exception {
        for (boolean latest : new boolean[] {false, true}) {
            for (float sent : new float[] {SENT, GIVEN + 360.0F, GIVEN - 1080.0F}) {
                try (var f = latest ? chestOpen(ProtocolVersion.MODEL, ClientVersion.V_26_3) : chestOpen()) {
                    teleport(f);
                    look(f, sent, PITCH);
                    assertEquals(0, violations(f), "latest " + latest + ", sent " + sent);
                }
            }
        }
    }

    @Test
    void aTurnFromTheTeleportLookFlags() throws Exception {
        try (var f = chestOpen()) {
            teleport(f);
            move(f);
            look(f, GIVEN + 0.5F, PITCH);
            assertEquals(1, violations(f));
        }
    }

    @Test
    void aTurnBackToTheTeleportLookFlags() throws Exception {
        try (var f = chestOpen()) {
            teleport(f);
            move(f);
            look(f, GIVEN + 5.0F, PITCH);
            look(f, GIVEN, PITCH);
            assertEquals(2, violations(f));
        }
    }

    @Test
    void aTurnFromTheLastSentLookFlags() throws Exception {
        try (var f = chestOpen()) {
            teleport(f);
            move(f);
            look(f, SENT + 0.5F, PITCH);
            assertEquals(1, violations(f));
        }
    }

    @Test
    void theLastSentLookSentAgainFlags() throws Exception {
        try (var f = chestOpen()) {
            teleport(f);
            move(f);
            look(f, SENT, PITCH);
            assertEquals(1, violations(f));
            look(f, SENT, PITCH);
            assertEquals(1, violations(f), "a look that did not change");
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

    /** From 26.3 the acceptance carries the look, and no PosRot follows it. */
    @Test
    void a26_3AcceptanceGivesTheSameLook() throws Exception {
        try (var f = chestOpen(ProtocolVersion.MODEL, ClientVersion.V_26_3)) {
            teleport(f);
            move(f);
            look(f, GIVEN, PITCH);
            assertEquals(0, violations(f), "the teleport's look");
        }
        try (var f = chestOpen(ProtocolVersion.MODEL, ClientVersion.V_26_3)) {
            teleport(f);
            move(f);
            look(f, SENT, PITCH);
            assertEquals(1, violations(f), "the last sent look");
        }
    }

    /** A movement the timer rejects still ended a client tick, and its missing look is judged like an accepted one's. */
    @Test
    void aRejectedMoveWithoutALookIsNoTurn() throws Exception {
        try (var f = chestOpen()) {
            teleport(f);
            rejectedMove(f);
            assertEquals(0, violations(f), "the move without a look");
            look(f, GIVEN, PITCH);
            assertEquals(0, violations(f), "the teleport's look");
        }
        try (var f = chestOpen()) {
            teleport(f);
            rejectedMove(f);
            look(f, SENT, PITCH);
            assertEquals(1, violations(f), "the last sent look");
        }
    }

    /** ClientPacketListener#handleLookAt turns the client after the teleport, so the teleport's look is a turn. */
    @Test
    void theTeleportLookAfterAServerLookAtFlags() throws Exception {
        for (boolean moved : new boolean[] {false, true}) {
            try (var f = chestOpen(ProtocolVersion.MODEL, ClientVersion.V_26_3)) {
                teleport(f);
                if (moved) move(f);
                lookAt(f);
                look(f, GIVEN, PITCH);
                assertEquals(1, violations(f), "moved " + moved);
            }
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

    /** The server's look_at gives the look the client last sent, so the teleport's look is a turn from it. */
    @Test
    void theTeleportLookAfterAServerLookAtBackToTheSentLookFlags() throws Exception {
        try (var f = chestOpen(ProtocolVersion.MODEL, ClientVersion.V_26_3)) {
            lookAt(f);
            float yaw = f.player.xRot;
            float pitch = f.player.yRot;
            look(f, yaw, pitch);
            assertEquals(0, violations(f), "the look_at");
            teleport(f);
            move(f);
            lookAt(f);
            assertEquals(yaw, f.player.xRot, "the second look_at gave another look");
            look(f, GIVEN, PITCH);
            assertEquals(1, violations(f));
        }
    }

    /**
     * ClientPacketListener#handleSetEntityPassengersPacket turns a player newly aboard a boat to the boat's yaw, which
     * replaces the teleport's look and the one the client put back.
     */
    @Test
    void aBoatMountAfterTheTeleportGivesTheLook() throws Exception {
        for (boolean latest : new boolean[] {false, true}) {
            for (float sent : new float[] {BOAT_YAW, GIVEN, SENT}) {
                try (var f = latest ? chestOpen(ProtocolVersion.MODEL, ClientVersion.V_26_3) : chestOpen()) {
                    teleport(f);
                    move(f);
                    mountBoat(f);
                    look(f, sent, PITCH);
                    f.tickEnd();
                    assertEquals(sent == BOAT_YAW ? 0 : 1, violations(f), "latest " + latest + ", sent " + sent);
                }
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
     * AbstractHorse#addPassenger turns the player to the horse's look. After another player has ridden the horse and a
     * rotate_head has turned its head, the engine knows the yaw of that look, up to whole turns, but not its pitch.
     */
    @Test
    void aHorseMountAfterTheTeleportGivesTheLook() throws Exception {
        for (boolean ridden : new boolean[] {false, true}) {
            HeadRotation horse = ridden ? new HeadRotation(270.0F, 10.0F) : new HeadRotation(90.0F, 0.0F);
            for (HeadRotation sent :
                    List.of(horse, new HeadRotation(GIVEN, PITCH), new HeadRotation(SENT, PITCH))) {
                try (var f = chestOpen(ProtocolVersion.MODEL, ClientVersion.V_26_3)) {
                    addHorse(f, ridden);
                    teleport(f);
                    move(f);
                    f.setPassengers(HORSE, List.of(f.player.entityID));
                    f.pongThrough(f.player.lastTransactionSent.get());
                    look(f, sent.yaw(), sent.pitch());
                    f.tickEnd();
                    assertEquals(sent == horse ? 0 : 1, violations(f), "ridden " + ridden + ", sent " + sent);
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

    /** The server receives the look of a second movement in a tick that no check judged. */
    @Test
    void aRestoredLookNoCheckJudgedFlags() throws Exception {
        try (var f = chestOpen()) {
            f.player.packetStateData.lastSendPositionYaw = SENT + 5.0F;
            teleport(f);
            move(f);
            assertEquals(1, violations(f));
        }
    }

    @Test
    void aLookLeftBeforeTheChestOpensIsNoTurn() throws Exception {
        try (var f = chestOpen()) {
            f.player.openWindow.onClientOpenOrCloseWindow(false);
            teleport(f);
            move(f);
            f.player.openWindow.onClientOpenOrCloseWindow(true);
            f.tickEnd();
            f.tickEnd();
            look(f, SENT, PITCH);
            assertEquals(0, violations(f), "the look the engine held before the chest opened");
            look(f, SENT + 0.5F, PITCH);
            assertEquals(1, violations(f), "a turn");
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

    /** A teleport in place whose look is relative by zero, answered with {@code yaw}. */
    private static void teleportKeepingTheLook(JavaTickFixture f, float yaw) {
        teleport(f, LOOK_RELATIVE, SENT, PITCH, AT, yaw, PITCH);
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

    /** A horse summoned facing 90; {@code ridden}, another player rode it and a rotate_head then gave its head -90. */
    private static void addHorse(JavaTickFixture f, boolean ridden) {
        var spawn = new ClientboundAddEntity(HORSE, "minecraft:horse", new Vec3d(AT.x, AT.y, AT.z), 90.0F, 0.0F, 0);
        var event =
                new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY, spawn, false);
        f.player.packetEntityReplication.onAddEntity(event, f.player, spawn);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.tickEnd();
        if (!ridden) return;
        f.addRemotePlayer(RIDER, AT, GameMode.SURVIVAL);
        ((PacketEntityHorse) f.player.compensatedEntities.getEntity(HORSE)).hasSaddle = true;
        for (List<Integer> passengers : List.of(List.of(RIDER), List.<Integer>of())) {
            f.setPassengers(HORSE, passengers);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.tickEnd();
            f.tickEnd();
        }
        var turn = new ClientboundRotateHead(HORSE, -90.0F);
        var turned = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ROTATE_HEAD, turn, false);
        f.player.packetEntityReplication.onRotateHead(turned, f.player, turn);
        turned.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        for (int tick = 0; tick < 4; tick++) f.tickEnd();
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

    /** DumbTimer over its balance rejects the tick's movement. */
    private static void rejectedMove(JavaTickFixture f) throws Exception {
        DumbTimer timer = f.player.checkManager.getListener(DumbTimer.class);
        JavaTickFixture.setField(DumbTimer.class, timer, "balance", System.nanoTime() + 60e9);
        var packet = new ServerboundMovePlayer(AT.x, AT.y, AT.z, 0, 0, true, false, true, false);
        var event = f.event(ServerboundPackets.MOVE_PLAYER, packet);
        f.listener.onMovePlayer(event, f.player, packet);
        JavaTickFixture.setField(DumbTimer.class, timer, "balance", Double.NEGATIVE_INFINITY);
        assertTrue(event.isTimerRejected(), "the timer let the move pass");
        f.tickEnd();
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
