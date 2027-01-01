package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsVehicle;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRemoveEntities;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundTeleportEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The local player drives a boat resting on the edge of a pillar, its seat over the floor, and the server removes the
 * boat. ClientPacketListener#handleRemoveEntities -> Entity#setRemoved stops the passenger riding, and client-side
 * LivingEntity#stopRiding moves nothing, so the player stays where the last Entity#positionRider seated it: 0.1875 up
 * the boat (AbstractBoat#getPassengerAttachmentPoint) less the player's 0.6 vehicle attachment. The MoveVehicle
 * packets carry the boat's position, not the rider's.
 */
class DismountRemovedControlledVehicleSeatTest {
    private static final int BOAT = 100;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    /** The boat's box overhangs the pillar by 0.0875; the rider's box is clear of it. */
    private static final Vec3 BOAT_AT = new Vec3(0.6, FLOOR_Y + 1, 0.5);
    /** Past the 64 blocks up to which ClientPacketListener#setValuesFromPositionPacket interpolates. */
    private static final Vec3 AWAY = new Vec3(100.6, FLOOR_Y + 1, 0.5);
    /** LivingEntity#travelInAir: one tick of gravity from the zero delta Entity#rideTick left, then 0.98 drag. */
    private static final double FALL = -0.08 * 0.98F;

    static Stream<Arguments> cases() {
        return cases(ClientVersion.V_1_21_2, ClientVersion.V_1_21_9, ClientVersion.V_26_2, ClientVersion.V_26_3);
    }

    static Stream<Arguments> seatingHandlerCases() {
        return cases(
                ClientVersion.V_1_21_2,
                ClientVersion.V_1_21_9,
                ClientVersion.V_1_21_11,
                ClientVersion.V_26_1,
                ClientVersion.V_26_2,
                ClientVersion.V_26_3);
    }

    private static Stream<Arguments> cases(ClientVersion... versions) {
        var cases = new ArrayList<Arguments>();
        for (ClientVersion version : versions) {
            cases.add(Arguments.of(version, false));
            cases.add(Arguments.of(version, true));
        }
        return cases.stream();
    }

    /**
     * Enforcing, the removal's zero entity motion leaves the first free move at the seat; observing only, that move
     * falls by the delta the last ride tick's own travel left.
     */
    @ParameterizedTest(name = "{0}, observe-only {1}")
    @MethodSource("cases")
    void theRiderOfARemovedBoatStartsFromItsSeat(ClientVersion version, boolean observing) throws Exception {
        try (var f = new JavaTickFixture();
                var ignored = observing ? observeOnly() : (AutoCloseable) () -> {}) {
            ride(f, version);

            remove(f);
            f.pongThrough(f.player.lastTransactionSent.get());

            Vec3 seat = seat(BOAT_AT);
            PredictionResult free = f.tick(observing ? seat.add(0, FALL, 0) : seat, false);
            assertTrue(exact(free), describe(free));
        }
    }

    /** ClientPacketListener#handleTeleportEntity seats the rider on the boat it moved, before the removal. */
    @ParameterizedTest(name = "{0}, observe-only {1}")
    @MethodSource("seatingHandlerCases")
    void theRiderOfABoatTeleportedAndRemovedStartsFromTheNewSeat(ClientVersion version, boolean observing)
            throws Exception {
        try (var f = new JavaTickFixture();
                var ignored = observing ? observeOnly() : (AutoCloseable) () -> {}) {
            ride(f, version);
            teleport(f, AWAY);
            remove(f);
            f.pongThrough(f.player.lastTransactionSent.get());

            Vec3 seat = seat(AWAY);
            assertEquals(seat, f.player.compensatedEntities.passengerReportPosition());
            PredictionResult free = f.tick(observing ? seat.add(0, FALL, 0) : seat, false);
            assertTrue(exact(free), describe(free));
        }
    }

    @ParameterizedTest(name = "{0}, observe-only {1}")
    @MethodSource("seatingHandlerCases")
    void aRiderStartingAtTheTeleportedBoatInsteadOfItsSeatFlags(ClientVersion version, boolean observing)
            throws Exception {
        try (var f = new JavaTickFixture();
                var ignored = observing ? observeOnly() : (AutoCloseable) () -> {}) {
            ride(f, version);
            teleport(f, AWAY);
            remove(f);
            f.pongThrough(f.player.lastTransactionSent.get());

            PredictionResult free = f.tick(observing ? AWAY.add(0, FALL, 0) : AWAY, false);
            assertFalse(exact(free), describe(free));
        }
    }

    /** The client moves the boat until it handles the removal, and has no boat to move from then on. */
    @ParameterizedTest(name = "{0}, observe-only {1}")
    @MethodSource("cases")
    void onlyAMoveOfTheRemovedBoatAfterItsRemovalFlags(ClientVersion version, boolean observing) throws Exception {
        try (var f = new JavaTickFixture();
                var ignored = observing ? observeOnly() : (AutoCloseable) () -> {}) {
            ride(f, version);
            var check = f.player.checkManager.getCheck(BadPacketsVehicle.class);
            remove(f);
            moveBoat(f, BOAT_AT);
            assertEquals(0, check.violations);

            f.pongThrough(f.player.lastTransactionSent.get());
            moveBoat(f, BOAT_AT);
            assertTrue(check.violations > 0);
        }
    }

    /** A boat paddled on while its removal is in flight leaves the rider at the seat of its last move. */
    @ParameterizedTest(name = "{0}, observe-only {1}")
    @MethodSource("cases")
    void theRiderOfAPaddledBoatStartsWhereItsLastMoveTookIt(ClientVersion version, boolean observing)
            throws Exception {
        try (var f = new JavaTickFixture();
                var ignored = observing ? observeOnly() : (AutoCloseable) () -> {}) {
            ride(f, version);
            remove(f);
            Vec3 at = paddle(f);
            f.pongThrough(f.player.lastTransactionSent.get());

            Vec3 start = new Vec3(f.player.x, f.player.y, f.player.z);
            assertTrue(start.distanceTo(seat(at)) < 1.0E-9, start + " from " + at);
            assertEquals(0, f.player.checkManager.getCheck(BadPacketsVehicle.class).violations);
        }
    }

    /** A round trip of 400 ms leaves the client eight ticks of paddling after the removal is sent. */
    @ParameterizedTest(name = "{0}, observe-only {1}")
    @MethodSource("cases")
    void theRiderOfABoatRemovedAtHighPingStartsWhereItsLastMoveTookIt(ClientVersion version, boolean observing)
            throws Exception {
        try (var f = new JavaTickFixture();
                var ignored = observing ? observeOnly() : (AutoCloseable) () -> {}) {
            ride(f, version);
            f.player.rawTransactionPing = 400_000_000L;
            remove(f);
            Vec3 at = paddle(f, 8);
            f.pongThrough(f.player.lastTransactionSent.get());

            Vec3 start = new Vec3(f.player.x, f.player.y, f.player.z);
            assertTrue(start.distanceTo(seat(at)) < 1.0E-9, start + " from " + at);
            f.input(NONE);
            if (!observing) assertTrue(exact(f.tick(seat(at), false)));
            assertEquals(0, f.player.checkManager.getCheck(BadPacketsVehicle.class).violations);
        }
    }

    /** A client that never answers the removal gets twenty more moves of the boat. */
    @ParameterizedTest(name = "{0}, observe-only {1}")
    @MethodSource("cases")
    void aWithheldAnswerDrivesTheRemovedBoatNoFurther(ClientVersion version, boolean observing) throws Exception {
        for (long ping : new long[] {100_000_000L, 5_000_000_000L}) {
            try (var f = new JavaTickFixture();
                    var ignored = observing ? observeOnly() : (AutoCloseable) () -> {}) {
                ride(f, version);
                for (int z = 2; z <= 12; z++)
                    f.player.compensatedWorld.updateBlock(new BlockPos(-1, FLOOR_Y, z), BlockIds.STONE.defaultState());
                f.player.rawTransactionPing = ping;
                remove(f);
                Vec3 at = paddle(f, 20);
                var simulation = f.player.checkManager.getSimulationProcessor();
                PredictionResult last = simulation.getLastPrediction();
                Vec3 far = at;
                for (int tick = 0; tick < 40; tick++) {
                    far = far.add(0, 0, 0.1);
                    assertTrue(moveBoat(f, far).isCancelled());
                }
                assertTrue(last == simulation.getLastPrediction(), "a move past the limit was judged");
                f.pongThrough(f.player.lastTransactionSent.get());

                Vec3 start = new Vec3(f.player.x, f.player.y, f.player.z);
                assertTrue(start.distanceTo(seat(at)) < 1.0E-9, start + " from " + at);
                assertFalse(exact(f.tick(seat(far), false)));
            }
        }
    }

    /** ClientPacketListener#handleSetEntityPassengersPacket ignores the vehicle the client removed before. */
    @ParameterizedTest(name = "{0}, observe-only {1}")
    @MethodSource("cases")
    void aSeatOnTheRemovedBoatIsIgnored(ClientVersion version, boolean observing) throws Exception {
        try (var f = new JavaTickFixture();
                var ignored = observing ? observeOnly() : (AutoCloseable) () -> {}) {
            ride(f, version);
            remove(f);
            f.setPassengers(BOAT, List.of(f.player.entityID));
            assertNull(f.player.compensatedEntities.vehicles.serverPlayerVehicle);
            f.pongThrough(f.player.lastTransactionSent.get());

            assertNull(f.player.compensatedEntities.vehicles.serverPlayerVehicle);
            Vec3 seat = seat(BOAT_AT);
            PredictionResult free = f.tick(observing ? seat.add(0, FALL, 0) : seat, false);
            assertTrue(exact(free), describe(free));
        }
    }

    /** The client handles the seat, the removal and the ignored second seat in one batch, and stays on foot. */
    @ParameterizedTest(name = "{0}, observe-only {1}")
    @MethodSource("cases")
    void aSeatOnABoatRemovedBeforeTheFirstSeatWasAnsweredIsIgnored(ClientVersion version, boolean observing)
            throws Exception {
        try (var f = new JavaTickFixture();
                var ignored = observing ? observeOnly() : (AutoCloseable) () -> {}) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
            f.place(BOAT_AT, Vec3.ZERO);
            f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, BOAT_AT, 0, 0, 0);
            f.setPassengers(BOAT, List.of(f.player.entityID));
            assertNotNull(f.player.compensatedEntities.vehicles.serverPlayerVehicle);
            remove(f);
            f.setPassengers(BOAT, List.of(f.player.entityID));
            assertNull(f.player.compensatedEntities.vehicles.serverPlayerVehicle);
            f.pongThrough(f.player.lastTransactionSent.get());

            assertNull(f.player.compensatedEntities.vehicles.serverPlayerVehicle);
            assertNull(f.player.compensatedEntities.playerEntity.getRiding());
        }
    }

    /** A move past the boat's thrust is no start for the rider. */
    @ParameterizedTest(name = "{0}, observe-only {1}")
    @MethodSource("cases")
    void aLeapOfTheRemovedBoatFlags(ClientVersion version, boolean observing) throws Exception {
        try (var f = new JavaTickFixture();
                var ignored = observing ? observeOnly() : (AutoCloseable) () -> {}) {
            ride(f, version);
            remove(f);
            moveBoat(f, BOAT_AT.add(0, 0, 0.5));
            assertFalse(exact(f.player.checkManager.getSimulationProcessor().getLastPrediction()));
        }
    }

    private static Vec3 paddle(JavaTickFixture f) {
        return paddle(f, 4);
    }

    /** Ticks forward: AbstractBoat#controlBoat reads the keys the tick before set. Returns the boat's place. */
    private static Vec3 paddle(JavaTickFixture f, int ticks) {
        f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
        double friction = 0.6F;
        double z = 0;
        Vec3 at = BOAT_AT;
        for (int tick = 0; tick < ticks; tick++) {
            z = z * friction + (tick > 0 ? 0.04F : 0);
            at = at.add(0, 0, z);
            PredictionResult before = f.player.checkManager.getSimulationProcessor().getLastPrediction();
            moveBoat(f, at);
            PredictionResult result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
            assertTrue(result != before, "the vehicle move was not predicted");
            assertVehicleExact(result, tick);
        }
        return at;
    }

    /**
     * The server hides the boat and shows it again before the client answers the removal. The client's moves until
     * then are the old boat's; from the new seat on every move is judged.
     */
    @ParameterizedTest(name = "{0}, observe-only {1}")
    @MethodSource("cases")
    void theRiderSeatedAgainBeforeItAnswersTheRemovalIsJudged(ClientVersion version, boolean observing)
            throws Exception {
        try (var f = new JavaTickFixture();
                var ignored = observing ? observeOnly() : (AutoCloseable) () -> {}) {
            ride(f, version);
            var simulation = f.player.checkManager.getSimulationProcessor();
            var vehicles = f.player.compensatedEntities.vehicles;
            var check = f.player.checkManager.getCheck(BadPacketsVehicle.class);
            remove(f);
            int removed = f.player.lastTransactionSent.get();
            assertVehicleExact(rideTick(f), -2);
            f.addEntity(BOAT, "minecraft:oak_boat", BOAT_AT);
            f.setPassengers(BOAT, List.of(f.player.entityID));
            assertVehicleExact(rideTick(f), -1);
            assertTrue(moveBoat(f, BOAT_AT).isCancelled());

            f.pongThrough(removed);
            assertTrue(vehicles.isServerPlayerPassengerOf(BOAT));
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < 3; tick++) assertVehicleExact(rideTick(f), tick);
            assertEquals(0, check.violations);

            moveBoat(f, BOAT_AT.add(0, 0, 0.5));
            assertFalse(exact(simulation.getLastPrediction()));
        }
    }

    /** The packets of one flush share a ping, so a single answer proves the removal and the new seat. */
    @ParameterizedTest(name = "{0}, observe-only {1}")
    @MethodSource("cases")
    void oneAnswerForTheRemovalAndTheNewSeatKeepsTheSeat(ClientVersion version, boolean observing) throws Exception {
        try (var f = new JavaTickFixture();
                var ignored = observing ? observeOnly() : (AutoCloseable) () -> {}) {
            ride(f, version);
            remove(f);
            f.addEntity(BOAT, "minecraft:oak_boat", BOAT_AT);
            f.setPassengers(BOAT, List.of(f.player.entityID));
            int last = f.player.lastTransactionSent.get();
            f.player.lastTransactionReceived.set(last);
            f.player.latencyUtils.handleNettySyncTransaction(last);

            assertTrue(f.player.compensatedEntities.vehicles.isServerPlayerPassengerOf(BOAT));
            for (int tick = 0; tick < 3; tick++) assertVehicleExact(rideTick(f), tick);
        }
    }

    private static void ride(JavaTickFixture f, ClientVersion version) throws Exception {
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
        for (int z = -1; z <= 1; z++)
            f.player.compensatedWorld.updateBlock(new BlockPos(-1, FLOOR_Y, z), BlockIds.STONE.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(BOAT_AT, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, BOAT_AT, 0, 0, 0);
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.input(NONE);
        for (int tick = 0; tick < 3; tick++) assertVehicleExact(rideTick(f), tick);
    }

    private static Vec3 seat(Vec3 boat) {
        return new Vec3(boat.x, boat.y + 0.1875 - 0.6, boat.z);
    }

    /** The boat's far teleport and the client's answer to it. */
    private static void teleport(JavaTickFixture f, Vec3 to) {
        f.player.compensatedWorld.ensureValidationChunkLoaded((int) to.x >> 4, 0);
        int before = f.player.lastTransactionSent.get();
        var packet = new ClientboundTeleportEntity(
                BOAT, JavaTickFixture.vec3d(to), Vec3d.ZERO, 0, 0, Set.of(), true);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.TELEPORT_ENTITY, packet, false);
        f.player.packetEntityReplication.onTeleportEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(before);
        f.moveVehicle(to, 0, 0, true);
    }

    private static void remove(JavaTickFixture f) {
        var packet = new ClientboundRemoveEntities(List.of(BOAT));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.REMOVE_ENTITIES, packet, false);
        f.player.packetEntityReplication.onRemoveEntities(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    private static PacketReceiveEvent<ServerboundMoveVehicle> moveBoat(JavaTickFixture f, Vec3 to) {
        var rot = new ServerboundMovePlayer(0, 0, 0, 0, 0, false, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        var event = f.moveVehicle(to, 0, 0, true);
        f.tickEnd();
        return event;
    }

    /** Player#tick clears the passenger's ground bit while the boat remains grounded. */
    private static PredictionResult rideTick(JavaTickFixture f) {
        PredictionResult before = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        moveBoat(f, BOAT_AT);
        PredictionResult result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
        assertTrue(result != null && result != before, "the vehicle move was not predicted");
        return result;
    }
}
