package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsVehicle;
import ac.cult.cultac.checks.impl.movement.timer.TickTimer;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveVehicle;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRemoveEntities;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetPassengers;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.utils.data.TrackerData;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * A second passenger boards the player's boat, whose resync the client answers from
 * ClientPacketListener#handleMoveVehicle, and the server seats the player on another boat, or removes the first, before
 * those answers arrive. The client reads the resync while it still drives the first boat.
 */
class VehicleHopResyncAnswerTest {
    private static final int BOAT = 100;
    private static final int NEXT_BOAT = 101;
    private static final int OTHER_PLAYER = 102;
    private static final int LAST_BOAT = 103;
    private static final Vec3 BOAT_AT = new Vec3(0.5, FLOOR_Y, 1.5);
    private static final Vec3 NEXT_BOAT_AT = new Vec3(3.5, FLOOR_Y, 1.5);
    private static final Vec3 LAST_BOAT_AT = new Vec3(6.5, FLOOR_Y, 1.5);

    @Test
    void theAnswersToAResyncBeforeAHopAreNoMovesOfTheTick() throws Exception {
        try (var f = riding()) {
            Resync resync = mount(f, BOAT, List.of(f.player.entityID, OTHER_PLAYER));
            assertEquals(2, resync.moves().size());
            tickMove(f, BOAT_AT);

            dismount(f, List.of(OTHER_PLAYER));
            Resync next = mount(f, NEXT_BOAT, List.of(f.player.entityID));

            answer(f, resync);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
            answer(f, next);
            f.pongThrough(f.player.lastTransactionSent.get());
            tickMove(f, NEXT_BOAT_AT);
            tickMove(f, NEXT_BOAT_AT);

            assertViolations(f, 0, 0);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /** Seated behind another passenger on the next boat, the player later moves up to its driver's seat. */
    @Test
    void theAnswersToAResyncBeforeAHopToASecondSeatLeaveNoCorrection() throws Exception {
        try (var f = riding()) {
            Resync resync = mount(f, BOAT, List.of(f.player.entityID, OTHER_PLAYER));
            dismount(f, List.of());
            mount(f, NEXT_BOAT, List.of(OTHER_PLAYER, f.player.entityID));

            answer(f, resync);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
            f.pongThrough(f.player.lastTransactionSent.get());
            Resync front = mount(f, NEXT_BOAT, List.of(f.player.entityID));
            answer(f, front);
            f.pongThrough(f.player.lastTransactionSent.get());
            var move = tickMove(f, NEXT_BOAT_AT);

            assertFalse(move.isCancelled());
            assertViolations(f, 0, 0);
        }
    }

    @Test
    void theAnswersToAResyncBeforeTheVehiclesRemovalAreNoMovesOfTheTick() throws Exception {
        try (var f = riding()) {
            Resync resync = mount(f, BOAT, List.of(f.player.entityID, OTHER_PLAYER));
            remove(f, BOAT);

            answer(f, resync);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
            f.pongThrough(f.player.lastTransactionSent.get());

            assertFalse(f.player.inVehicle());
            assertViolations(f, 0, 0);
            assertEquals(0, queued(f));
        }
    }

    /** Both hops are written before the client handles the first; no answer reaches the server for another boat. */
    @Test
    void theAnswersFromTheBoatBetweenTwoHopsAreNoMovesOfTheTick() throws Exception {
        try (var f = riding()) {
            tickMove(f, BOAT_AT);
            f.setPassengers(BOAT, List.of());
            answersFromTheBoatBetween(f, NEXT_BOAT, LAST_BOAT, LAST_BOAT_AT);
        }
    }

    @Test
    void theAnswersFromABoatLeftBeforeTheClientMountedItAreNoMovesOfTheTick() throws Exception {
        try (var f = onFoot()) {
            answersFromTheBoatBetween(f, BOAT, NEXT_BOAT, NEXT_BOAT_AT);
        }
    }

    private static void answersFromTheBoatBetween(JavaTickFixture f, int between, int last, Vec3 lastAt) {
        Resync first = mount(f, between, List.of(f.player.entityID));
        f.setPassengers(between, List.of());
        Resync second = mount(f, last, List.of(f.player.entityID));

        f.pongThrough(first.pingBefore());
        for (Vec3 at : first.moves()) {
            var move = f.moveVehicle(at, 0, 0, false);
            assertTrue(move.answersTeleport());
            assertTrue(move.isCancelled(), "the server has the player on another boat");
        }
        answer(f, second);
        f.pongThrough(f.player.lastTransactionSent.get());
        assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        assertFalse(tickMove(f, lastAt).isCancelled());
        assertViolations(f, 0, 0);
    }

    /** AbstractBoat#tick interpolates onto a teleport_entity's target, which the client never answers. */
    @Test
    void anUnansweredTeleportOfTheOldBoatHidesNoAnswerBehindIt() throws Exception {
        try (var f = riding()) {
            f.player.getSetbackTeleportUtil()
                    .vehicleTeleports()
                    .addVehicleTeleport(BOAT, f.player.lastTransactionSent.get(), BOAT_AT.add(0, 0, 0.4));
            f.player.sendTransaction();
            f.player.sendTransaction();
            Resync resync = mount(f, BOAT, List.of(f.player.entityID, OTHER_PLAYER));
            dismount(f, List.of(OTHER_PLAYER));
            Resync next = mount(f, NEXT_BOAT, List.of(f.player.entityID));

            answer(f, resync);
            answer(f, next);
            f.pongThrough(f.player.lastTransactionSent.get());
            tickMove(f, NEXT_BOAT_AT);
            assertViolations(f, 0, 0);
        }
    }

    /** The server has the player on another boat, so a correction written now would place that one. */
    @Test
    void aNudgeAnsweredAloneAcrossAHopWritesNoCorrection() throws Exception {
        try (var f = riding()) {
            Resync resync = mount(f, BOAT, List.of(f.player.entityID, OTHER_PLAYER));
            dismount(f, List.of(OTHER_PLAYER));
            mount(f, NEXT_BOAT, List.of(f.player.entityID));

            f.pongThrough(resync.pingBefore());
            assertTrue(f.moveVehicle(resync.moves().getFirst(), 0, 0, false).answersTeleport());
            tickMove(f, BOAT_AT);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /** The ping before a move is answered before the move: until then the client is on no boat. */
    @Test
    void aBoatTheClientHasNotReachedTakesNoAnswer() throws Exception {
        try (var f = onFoot()) {
            Resync first = mount(f, BOAT, List.of(f.player.entityID));
            f.setPassengers(BOAT, List.of());
            mount(f, NEXT_BOAT, List.of(f.player.entityID));
            assertEquals(first.pingBefore(), f.player.lastTransactionReceived.get());
            f.player.lastTransactionReceived.set(first.pingBefore() - 1);
            Vec3 stood = new Vec3(f.player.x, f.player.y, f.player.z);

            for (Vec3 at : first.moves()) {
                var move = f.moveVehicle(at, 0, 0, false);
                assertFalse(move.answersTeleport());
                assertEquals(stood, new Vec3(f.player.x, f.player.y, f.player.z));
            }
        }
    }

    @Test
    void aSecondAnswerFromTheBoatBetweenTwoHopsIsFlagged() throws Exception {
        try (var f = onFoot()) {
            Resync first = mount(f, BOAT, List.of(f.player.entityID));
            f.setPassengers(BOAT, List.of());
            mount(f, NEXT_BOAT, List.of(f.player.entityID));
            answer(f, first);
            assertFalse(f.moveVehicle(first.moves().getLast(), 0, 0, false).answersTeleport());
            tickMove(f, BOAT_AT);
            assertTrue(flagged(f));
        }
    }

    @Test
    void aMoveAwayFromTheBoatBetweenTwoHopsIsFlagged() throws Exception {
        try (var f = onFoot()) {
            Resync first = mount(f, BOAT, List.of(f.player.entityID));
            f.setPassengers(BOAT, List.of());
            mount(f, NEXT_BOAT, List.of(f.player.entityID));
            f.pongThrough(first.pingBefore());
            assertFalse(f.moveVehicle(BOAT_AT.add(0.3, 0, 0), 0, 0, false).answersTeleport());
            tickMove(f, BOAT_AT);
            assertTrue(flagged(f));
        }
    }

    /** The server's second mount of the same boat brings a resync of its own. */
    @Test
    void aNudgeAnsweredAloneAcrossAHopAndBackWritesNoCorrection() throws Exception {
        try (var f = riding()) {
            Resync resync = mount(f, BOAT, List.of(f.player.entityID, OTHER_PLAYER));
            hopAndBack(f);

            f.pongThrough(resync.pingBefore());
            assertTrue(f.moveVehicle(resync.moves().getFirst(), 0, 0, false).answersTeleport());
            tickMove(f, BOAT_AT);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    @Test
    void theAnswersAcrossAHopAndBackAreNoMovesOfTheTick() throws Exception {
        try (var f = riding()) {
            Resync resync = mount(f, BOAT, List.of(f.player.entityID, OTHER_PLAYER));
            List<Resync> hops = hopAndBack(f);

            answer(f, resync);
            for (Resync hop : hops) answer(f, hop);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertFalse(tickMove(f, BOAT_AT).isCancelled());
            assertViolations(f, 0, 0);
            assertEquals(0, queued(f));
        }
    }

    private static List<Resync> hopAndBack(JavaTickFixture f) {
        dismount(f, List.of(OTHER_PLAYER));
        Resync next = mount(f, NEXT_BOAT, List.of(f.player.entityID));
        f.setPassengers(NEXT_BOAT, List.of());
        return List.of(next, mount(f, BOAT, List.of(f.player.entityID)));
    }

    /** Geyser moves a Bedrock rider's vehicle outside the client's ping order. */
    @Test
    void aBedrockRidersAnswersEndWhenTheHopIsSent() throws Exception {
        try (var f = riding()) {
            mount(f, BOAT, List.of(f.player.entityID, OTHER_PLAYER));
            assertEquals(2, queued(f));
            f.player.movementPlatform = MovementPlatform.BEDROCK;
            f.player.compensatedEntities.vehicles.setServerVehicle(
                    NEXT_BOAT, new int[] {f.player.entityID}, f.player.lastTransactionSent.get() + 1);
            assertEquals(0, queued(f));
        }
    }

    @Test
    void aSecondAnswerToTheSameResyncIsFlagged() throws Exception {
        try (var f = riding()) {
            Resync resync = mount(f, BOAT, List.of(f.player.entityID, OTHER_PLAYER));
            tickMove(f, BOAT_AT);
            dismount(f, List.of(OTHER_PLAYER));
            mount(f, NEXT_BOAT, List.of(f.player.entityID));

            answer(f, resync);
            f.moveVehicle(resync.moves().getLast(), 0, 0, false);
            tickMove(f, BOAT_AT);
            assertTrue(flagged(f));
        }
    }

    @Test
    void anAnswerAwayFromTheResyncIsFlagged() throws Exception {
        try (var f = riding()) {
            Resync resync = mount(f, BOAT, List.of(f.player.entityID, OTHER_PLAYER));
            tickMove(f, BOAT_AT);
            dismount(f, List.of(OTHER_PLAYER));
            mount(f, NEXT_BOAT, List.of(f.player.entityID));

            f.pongThrough(resync.pingBefore());
            f.moveVehicle(BOAT_AT.add(0.3, 0, 0), 0, 0, false);
            tickMove(f, BOAT_AT.add(0.3, 0, 0));
            assertTrue(flagged(f));
        }
    }

    /** Off the first boat, no move of the client answers its resync. */
    @Test
    void anUnansweredResyncIsGoneOnceTheClientHopped() throws Exception {
        try (var f = riding()) {
            Resync resync = mount(f, BOAT, List.of(f.player.entityID, OTHER_PLAYER));
            dismount(f, List.of(OTHER_PLAYER));
            Resync next = mount(f, NEXT_BOAT, List.of(f.player.entityID));
            assertEquals(resync.moves().size() + next.moves().size(), queued(f));
            f.pongThrough(next.pingBefore());
            assertEquals(next.moves().size(), queued(f));
            answer(f, next);
            assertEquals(0, queued(f));

            var late = f.moveVehicle(resync.moves().getLast(), 0, 0, false);
            assertFalse(late.answersTeleport());
        }
    }

    /** The moves a set_passengers wrote behind itself, and the last ping before them. */
    private record Resync(List<Vec3> moves, int pingBefore) {}

    /** The player alone in the first boat, its mount's resync answered. */
    private static JavaTickFixture riding() throws Exception {
        JavaTickFixture f = onFoot();
        answer(f, mount(f, BOAT, List.of(f.player.entityID)));
        f.pongThrough(f.player.lastTransactionSent.get());
        for (int i = 0; i < 6; i++) tickMove(f, BOAT_AT);
        assertViolations(f, 0, 0);
        return f;
    }

    private static JavaTickFixture onFoot() throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        f.player.setExperimentalChecks(true);
        f.place(new Vec3(BOAT_AT.x, FLOOR_Y, BOAT_AT.z), Vec3.ZERO);
        boat(f, BOAT, BOAT_AT);
        boat(f, NEXT_BOAT, NEXT_BOAT_AT);
        boat(f, LAST_BOAT, LAST_BOAT_AT);
        f.addEntity(OTHER_PLAYER, "minecraft:pig", new Vec3(4.5, FLOOR_Y, 4.5));
        f.pongThrough(f.player.lastTransactionSent.get());
        return f;
    }

    private static void boat(JavaTickFixture f, int id, Vec3 at) {
        f.player.compensatedEntities.addEntity(id, EntityTypeIds.OAK_BOAT, at, 0, 0, 0);
        f.player.compensatedEntities.serverPositionsMap.put(
                id, new TrackerData(at.x, at.y, at.z, 0, 0, EntityTypeIds.OAK_BOAT, 0));
    }

    private static Resync mount(JavaTickFixture f, int vehicle, List<Integer> passengers) {
        int pingBefore = f.player.lastTransactionSent.get();
        var packet = new ClientboundSetPassengers(vehicle, passengers);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_PASSENGERS, packet, false);
        f.player.packetEntityReplication.onSetPassengers(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        List<Vec3> moves = event.writesAfter().stream()
                .map(CultWrite::packet)
                .filter(ClientboundMoveVehicle.class::isInstance)
                .map(ClientboundMoveVehicle.class::cast)
                .map(move -> new Vec3(
                        move.position().x(), move.position().y(), move.position().z()))
                .toList();
        return new Resync(moves, pingBefore);
    }

    private static void dismount(JavaTickFixture f, List<Integer> stay) {
        f.setPassengers(BOAT, stay);
    }

    private static void remove(JavaTickFixture f, int id) {
        var packet = new ClientboundRemoveEntities(List.of(id));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.REMOVE_ENTITIES, packet, false);
        f.player.packetEntityReplication.onRemoveEntities(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    /** ClientPacketListener answers the pings before the resync, then each of its moves. */
    private static void answer(JavaTickFixture f, Resync resync) {
        f.pongThrough(resync.pingBefore());
        for (Vec3 at : resync.moves()) {
            assertTrue(f.moveVehicle(at, 0, 0, false).answersTeleport(), "an answer of the packet handler");
        }
    }

    /** LocalPlayer#tick's Rot and move of the boat the client drives. */
    private static PacketReceiveEvent<ServerboundMoveVehicle> tickMove(JavaTickFixture f, Vec3 to) {
        var rot = new ServerboundMovePlayer(0, 0, 0, 0, 0, true, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        var move = f.moveVehicle(to, 0, 0, true);
        f.tickEnd();
        return move;
    }

    private static int queued(JavaTickFixture f) {
        return f.player.getSetbackTeleportUtil().vehicleTeleports().queuedVehicleTeleportCount();
    }

    private static boolean flagged(JavaTickFixture f) {
        return f.player.checkManager.getCheck(BadPacketsVehicle.class).violations
                        + f.player.checkManager.getCheck(TickTimer.class).violations
                > 0;
    }

    private static void assertViolations(JavaTickFixture f, double vehicle, double tick) {
        assertEquals(vehicle, f.player.checkManager.getCheck(BadPacketsVehicle.class).violations, "BadPacketsVehicle");
        assertEquals(tick, f.player.checkManager.getCheck(TickTimer.class).violations, "TickTimer");
    }
}
