package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsR;
import ac.cult.cultac.events.packets.listeners.PacketPingListener;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPong;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.data.TrackerData;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * ClientPacketListener#handleMoveVehicle answers only for a root vehicle the client is authoritative over
 * (Entity#isLocalInstanceAuthoritative), which a passenger behind the driver is not. It reads the packet after every
 * set_passengers written before it.
 */
class PassengerVehicleCorrectionTest {
    private static final int BOAT = 100;

    private static final int NEXT_BOAT = 101;

    private static final int DRIVER = 102;

    private static final Vec3 BOAT_AT = new Vec3(.5, FLOOR_Y, .5);

    private static final Vec3 NEXT_BOAT_AT = new Vec3(3.5, FLOOR_Y, .5);

    private static final Vec3 STEP = new Vec3(0.2, 0, 0);

    @Test
    void aCorrectionOfAVehicleAnotherPassengerDrivesEndsUnanswered() throws Exception {
        try (var f = client()) {
            passengers(f, BOAT, DRIVER, f.player.entityID);
            readSilently(f);
            correct(f);
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback());

            readSilently(f);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
            driverLeaves(f, BOAT, BOAT_AT);
        }
    }

    /** The client still drives the first boat when the correction is written, behind the hop onto the second. */
    @Test
    void aCorrectionBehindAHopToASecondSeatEndsUnanswered() throws Exception {
        try (var f = client()) {
            passengers(f, BOAT, f.player.entityID);
            answerMoves(f);
            passengers(f, BOAT);
            passengers(f, NEXT_BOAT, DRIVER, f.player.entityID);
            correct(f);

            readSilently(f);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
            driverLeaves(f, NEXT_BOAT, NEXT_BOAT_AT);
        }
    }

    /** Behind a hop to the driver's seat the client answers the correction, for the boat it then drives. */
    @Test
    void aCorrectionBehindAHopToTheDriversSeatIsAnsweredFromThatBoat() throws Exception {
        try (var f = client()) {
            passengers(f, BOAT, f.player.entityID);
            answerMoves(f);
            passengers(f, BOAT);
            passengers(f, NEXT_BOAT, f.player.entityID);
            correct(f);
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback());
            answerMoves(f);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
            assertFalse(tickMove(f, NEXT_BOAT_AT).isCancelled());
        }
    }

    @Test
    void aDriverThatIgnoresItsCorrectionStaysWithheld() throws Exception {
        try (var f = client()) {
            passengers(f, BOAT, f.player.entityID);
            answerMoves(f);
            correct(f);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback());
            assertTrue(tickMove(f, BOAT_AT).isCancelled());
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /** The client reads the correction, then the hop behind it, and answers in that order. */
    @Test
    void aCorrectionBeforeAHopIsAnsweredFromTheOldBoat() throws Exception {
        try (var f = client()) {
            passengers(f, BOAT, f.player.entityID);
            answerMoves(f);
            correct(f);
            hop(f, f.player.entityID);
            answerMoves(f);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
            assertFalse(tickMove(f, NEXT_BOAT_AT).isCancelled());
        }
    }

    @Test
    void aCorrectionIgnoredAcrossAHopMovesNoOtherBoat() throws Exception {
        try (var f = client()) {
            ignoreCorrectionAcrossAHop(f, STEP, f.player.entityID);
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback());
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(tickMove(f, NEXT_BOAT_AT).isCancelled());
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    @Test
    void aCorrectionIgnoredAcrossAHopToASecondSeatStaysPending() throws Exception {
        try (var f = client()) {
            ignoreCorrectionAcrossAHop(f, STEP, DRIVER, f.player.entityID);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /**
     * A server's hop writes a player_position with its dismount, which is then the teleport the client has to accept in
     * place of the vehicle correction. The next boat gets no move for it, and its moves are judged.
     */
    @Test
    void aCorrectionIgnoredAcrossAHopWithItsTeleportLeavesTheNextBoatJudged() throws Exception {
        try (var f = clientWithTeleports()) {
            ignoreCorrectionAcrossAHop(f, Vec3.ZERO, f.player.entityID);
            acceptEveryTeleport(f);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());

            assertFalse(tickMove(f, NEXT_BOAT_AT).isCancelled());
            assertTrue(tickMove(f, NEXT_BOAT_AT.add(0, 3, 0)).isCancelled());
        }
    }

    @Test
    void aCorrectionIgnoredAcrossAHopWithItsTeleportToASecondSeatEnds() throws Exception {
        try (var f = clientWithTeleports()) {
            ignoreCorrectionAcrossAHop(f, Vec3.ZERO, DRIVER, f.player.entityID);
            acceptEveryTeleport(f);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
            assertTrue(tickMove(f, NEXT_BOAT_AT.add(0.2, 0, 0)).isCancelled());
            readSilently(f);
            driverLeaves(f, NEXT_BOAT, NEXT_BOAT_AT);
        }
    }

    /** The bare move is judged for the boat of the hop; off that boat the player gets the correction. */
    @Test
    void aCorrectionPassedOverByAMoveOfTheNextBoatMovesThePlayerOffIt() throws Exception {
        try (var f = client()) {
            passengers(f, BOAT, f.player.entityID);
            answerMoves(f);
            correct(f);
            int sent = correctionTransaction(f);
            f.pongThrough(f.player.lastTransactionSent.get());
            hop(f, f.player.entityID);
            f.moveVehicle(BOAT_AT.add(0.2, 0, 0), 0, 0, true);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback());
            assertEquals(sent, correctionTransaction(f));

            passengers(f, NEXT_BOAT);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.fixture.channel.flush();
            f.fixture.channel.runPendingTasks();
            assertTrue(correctionTransaction(f) > sent, "the correction was not sent to the player");
        }
    }

    /**
     * The client reads a correction it answers nothing to, as from a mount it does not steer in that moment, and is
     * seated on another boat. Its answer to that mount's move_vehicle stands where the server has it.
     */
    @Test
    void aMountsAnswerEndsTheCorrectionOfTheVehicleBefore() throws Exception {
        for (boolean leaves : new boolean[] {false, true}) {
            for (int boat : new int[] {NEXT_BOAT, BOAT}) {
                try (var f = client()) {
                    passengers(f, BOAT, f.player.entityID);
                    answerMoves(f);
                    correct(f);
                    readSilently(f);
                    if (leaves) passengers(f, BOAT);
                    if (boat == BOAT) passengers(f, BOAT, DRIVER, f.player.entityID);
                    passengers(f, boat, f.player.entityID);
                    answerMoves(f);
                    Vec3 at = boat == BOAT ? BOAT_AT : NEXT_BOAT_AT;
                    for (int tick = 0; tick < 5; tick++)
                        assertFalse(tickMove(f, at).isCancelled(), boat + ", leaves " + leaves + ", tick " + tick);
                    assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
                }
            }
        }
    }

    @Test
    void aPlayerMovedUpAfterACorrectionStarvesNoPosition() throws Exception {
        assertEquals(0, starvationAfterMovingUp(true));
    }

    @Test
    void aPlayerMovedUpAfterACorrectionThatSendsNoMoveIsFlagged() throws Exception {
        assertEquals(1, starvationAfterMovingUp(false));
    }

    private static double starvationAfterMovingUp(boolean moves) throws Exception {
        try (var f = client()) {
            passengers(f, BOAT, DRIVER, f.player.entityID);
            readSilently(f);
            correct(f);
            readSilently(f);
            passengers(f, BOAT, f.player.entityID);
            answerMoves(f);

            f.player.setExperimentalChecks(true);
            BadPacketsR check = f.player.checkManager.getCheck(BadPacketsR.class);
            check.setEnabled(true);
            check.reload();
            endWindow(f, check);
            check.violations = 0;
            for (int tick = 0; tick < 21; tick++) {
                if (moves) tickMove(f, BOAT_AT);
                else f.tickEnd();
            }
            endWindow(f, check);
            return check.violations;
        }
    }

    /** The first pong after BadPacketsR's window. */
    private static void endWindow(JavaTickFixture f, BadPacketsR check) throws Exception {
        JavaTickFixture.setField(BadPacketsR.class, check, "clock", System.nanoTime() - 5_000_000_000L);
        JavaTickFixture.setField(BadPacketsR.class, check, "lastTransTime", 0L);
        var packet = new ServerboundPong(17);
        var event = f.event(ServerboundPackets.PONG, packet);
        event.setAcceptedTransactionResponse(true);
        check.onPong(event, f.player, packet);
    }

    @Test
    void aPassengersCorrectionWithholdsItsMovesUntilThePingBehindIt() throws Exception {
        try (var f = client()) {
            passengers(f, BOAT, DRIVER, f.player.entityID);
            readSilently(f);
            correct(f);
            f.pongThrough(f.player.lastTransactionSent.get() - 1);
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /** The driver leaves, the player moves up, and from then on the boat moves with it. */
    private static void driverLeaves(JavaTickFixture f, int boat, Vec3 at) {
        passengers(f, boat, f.player.entityID);
        answerMoves(f);
        for (int tick = 0; tick < 3; tick++) assertFalse(tickMove(f, at).isCancelled(), "tick " + tick);
        assertEquals(0, f.player.getSetbackTeleportUtil().vehicleTeleports().queuedVehicleTeleportCount());
    }

    private static void hop(JavaTickFixture f, int... seats) {
        passengers(f, BOAT);
        passengers(f, NEXT_BOAT, seats);
    }

    /** The client answers the pings behind the correction and not its move, then moves the old boat on. */
    private static void ignoreCorrectionAcrossAHop(JavaTickFixture f, Vec3 step, int... seats) {
        passengers(f, BOAT, f.player.entityID);
        answerMoves(f);
        correct(f);
        f.player.sendTransaction();
        f.player.sendTransaction();
        int beforeHop = f.player.lastTransactionSent.get();
        hop(f, seats);
        f.fixture.channel.flush();
        f.fixture.channel.runPendingTasks();
        f.fixture.channel.releaseOutbound();
        int correction = correctionTransaction(f);

        f.pongThrough(beforeHop);
        tickMove(f, BOAT_AT.add(step));
        f.fixture.channel.flush();
        f.fixture.channel.runPendingTasks();
        var packets = f.fixture.data.packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND);
        ByteBuf frame;
        while ((frame = f.fixture.channel.readOutbound()) != null) {
            try {
                assertNotEquals("minecraft:move_vehicle", packets.name(Wire.readVarInt(frame)));
            } finally {
                frame.release();
            }
        }
        assertEquals(correction, correctionTransaction(f));
    }

    private static int correctionTransaction(JavaTickFixture f) {
        return f.player.getSetbackTeleportUtil().getRequiredSetBack().getTeleportData().getTransaction();
    }

    /** A correction and the ping of the packet behind it. */
    private static void correct(JavaTickFixture f) {
        assertTrue(f.player.getSetbackTeleportUtil().executeViolationSetback());
        f.player.sendTransaction();
        f.fixture.channel.flush();
        f.fixture.channel.runPendingTasks();
    }

    /** The client reads everything written from a seat that answers no vehicle move. */
    private static void readSilently(JavaTickFixture f) {
        f.fixture.channel.flush();
        f.fixture.channel.runPendingTasks();
        f.fixture.channel.releaseOutbound();
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** The client reads everything written: a pong for each ping, and an answer for each move of the vehicle it drives. */
    private static void answerMoves(JavaTickFixture f) {
        f.fixture.channel.flush();
        f.fixture.channel.runPendingTasks();
        var packets = f.fixture.data.packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND);
        ByteBuf frame;
        while ((frame = f.fixture.channel.readOutbound()) != null) {
            try {
                String name = packets.name(Wire.readVarInt(frame));
                if (name.equals("minecraft:ping")) {
                    f.pongThrough(f.player.lastTransactionReceived.get() + 1);
                } else if (name.equals("minecraft:move_vehicle")) {
                    Vec3 to = new Vec3(frame.readDouble(), frame.readDouble(), frame.readDouble());
                    f.moveVehicle(to, frame.readFloat(), frame.readFloat(), true);
                }
            } finally {
                frame.release();
            }
        }
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static PacketReceiveEvent<ServerboundMoveVehicle> tickMove(JavaTickFixture f, Vec3 at) {
        var rot = new ServerboundMovePlayer(0, 0, 0, 0, 0, true, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        var move = f.moveVehicle(at, 0, 0, true);
        f.tickEnd();
        return move;
    }

    private static JavaTickFixture client() throws Exception {
        var f = new JavaTickFixture();
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.player.nettyScheduler.removeScheduler();
        f.fixture.channel.runPendingTasks();
        f.fixture.registrar.register(routes -> {
            routes.send(
                    ClientboundPackets.PING,
                    PacketListenerPriority.LOW,
                    (event, player, packet) -> new PacketPingListener().onPing(event, player, packet));
            routes.send(
                    ClientboundPackets.MOVE_VEHICLE,
                    PacketListenerPriority.LOW,
                    (event, player, packet) -> new PacketServerTeleport().onMoveVehicle(event, player, packet));
            routes.send(
                    ClientboundPackets.SET_PASSENGERS,
                    PacketListenerPriority.LOW,
                    (event, player, packet) -> player.packetEntityReplication.onSetPassengers(event, player, packet));
        });
        f.place(BOAT_AT, Vec3.ZERO);
        boat(f, BOAT, BOAT_AT);
        boat(f, NEXT_BOAT, NEXT_BOAT_AT);
        f.addEntity(DRIVER, "minecraft:pig", new Vec3(5.5, FLOOR_Y, 5.5));
        f.pongThrough(f.player.lastTransactionSent.get());
        return f;
    }

    /** As {@link #client()}, with the listener for the player_position of a dismount. */
    private static JavaTickFixture clientWithTeleports() throws Exception {
        var f = client();
        f.fixture.registrar.register(routes -> routes.send(
                ClientboundPackets.PLAYER_POSITION,
                PacketListenerPriority.LOW,
                (event, player, packet) -> new PacketServerTeleport().onPlayerPosition(event, player, packet)));
        return f;
    }

    /** The client reads every packet in order: each teleport is accepted once the ping before it is answered. */
    private static void acceptEveryTeleport(JavaTickFixture f) {
        var pending = List.copyOf(f.player.getSetbackTeleportUtil().pendingTeleports);
        assertFalse(pending.isEmpty());
        for (TeleportData teleport : pending) {
            f.pongThrough(teleport.getTransaction());
            Vec3 at = teleport.getLocation();
            var packet =
                    new ServerboundAcceptTeleportation(teleport.getTeleportId(), new Vec3d(at.x, at.y, at.z), 0, 0);
            var event = f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet);
            new PacketServerTeleport().onAcceptTeleportation(event, f.player, packet);
            assertFalse(event.isCancelled());
        }
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void boat(JavaTickFixture f, int id, Vec3 at) {
        f.player.compensatedEntities.addEntity(id, EntityTypeIds.OAK_BOAT, at, 0, 0, 0);
        f.player.compensatedEntities.serverPositionsMap.put(
                id, new TrackerData(at.x, at.y, at.z, 0, 0, EntityTypeIds.OAK_BOAT, 0));
        f.player.getSetbackTeleportUtil().updateSafeVehiclePosition(id, f.player.lastTransactionSent.get(), at);
    }

    /** The backend's set_passengers, as the proxy relays it. */
    private static void passengers(JavaTickFixture f, int vehicle, int... passengers) {
        ByteBuf frame = f.fixture.id(ClientboundPackets.SET_PASSENGERS, "set_passengers");
        Wire.writeVarInt(frame, vehicle);
        Wire.writeVarInt(frame, passengers.length);
        for (int passenger : passengers) Wire.writeVarInt(frame, passenger);
        f.fixture.channel.writeOutbound(frame);
    }
}
