package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.VehicleTimer;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveVehicle;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.SetBackData;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A vehicle setback puts the boat where one AbstractBoat#tick from the last accepted state moves it, with the
 * deltaMovement that tick carries on. ClientPacketListener#handleMoveVehicle snaps the boat there and
 * handleSetEntityMotion gives it the velocity the packet decodes to, so the client's next AbstractBoat#floatBoat
 * continues the fall from there.
 */
class BoatSetbackTest {
    private static final int BOAT = 100;
    // Ticks fallen before the rejected one.
    private static final int FALL_TICKS = 8;
    private static final Vec3 GROUND_SEAT = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final ServerboundPlayerInput LEFT =
            new ServerboundPlayerInput(false, false, true, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD_LEFT =
            new ServerboundPlayerInput(true, false, true, false, false, false, false);
    private static final ServerboundPlayerInput RELEASED =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    // AbstractBoat#getGroundFriction averages, in float, the friction of the nine stone blocks under the boat.
    private static final float LAND_FRICTION = groundFriction(9);

    /**
     * The client keeps running AbstractBoat#tick on the ticks whose moves the setback withholds, and
     * ClientPacketListener#handleMoveVehicle's snap sets the boat's yaw but keeps the deltaRotation those ticks turned
     * it by, so the boat keeps turning by it after the echo.
     */
    @Test
    void theTurnOfTheTicksASetbackWithheldCarriesPastItsEcho() throws Exception {
        try (Ride ride = mount(GROUND_SEAT)) {
            TurningBoat boat = turnThroughASetback(ride);
            for (int tick = 0; tick < 6; tick++) {
                JavaTickFixture.assertVehicleExact(boat.tick(ride.f, 0, Vec3.ZERO), tick);
                assertEquals(boat.yaw, ride.f.player.compensatedEntities.getEntity(BOAT).clientPhysicalYaw);
            }
        }
    }

    /**
     * ClientPacketListener#handleMoveVehicle snaps a turning boat to the setback's yaw and echoes it before the client's
     * next tick, whose AbstractBoat#controlBoat turns the boat from the snapped yaw.
     */
    @Test
    void aSetbackEchoTurnsTheBoatFromTheSnappedYaw() throws Exception {
        try (Ride ride = mount(GROUND_SEAT)) {
            TurningBoat boat = turnThroughASetback(ride);
            assertEquals(boat.yaw, ride.f.player.boatYawBeforeTurn);
            assertEquals(boat.yaw, ride.f.player.compensatedEntities.getEntity(BOAT).clientPhysicalYaw);
            for (int tick = 0; tick < 3; tick++) {
                JavaTickFixture.assertVehicleExact(boat.tick(ride.f, 0, Vec3.ZERO), tick);
                assertEquals(boat.yaw, ride.f.player.compensatedEntities.getEntity(BOAT).clientPhysicalYaw);
            }
        }
    }

    @Test
    void aTurnTheWithheldTicksKeysCannotGiveIsNotFollowed() throws Exception {
        try (Ride ride = mount(GROUND_SEAT)) {
            TurningBoat boat = turnThroughASetback(ride);
            boat.deltaRotation -= 5.0F;
            boat.tick(ride.f, 0, Vec3.ZERO);
            assertNotEquals(boat.yaw, ride.f.player.compensatedEntities.getEntity(BOAT).clientPhysicalYaw);
        }
    }

    /** LocalPlayer#tick sends one vehicle move per client tick, so more moves in a withheld tick turn the boat once. */
    @Test
    void moreMovesInAWithheldTickTurnTheBoatOnce() throws Exception {
        try (Ride ride = mount(GROUND_SEAT)) {
            TurningBoat boat = turnThroughASetback(ride, 5);
            for (int tick = 0; tick < 6; tick++) {
                JavaTickFixture.assertVehicleExact(boat.tick(ride.f, 0, Vec3.ZERO), tick);
                assertEquals(boat.yaw, ride.f.player.compensatedEntities.getEntity(BOAT).clientPhysicalYaw);
            }
        }
    }

    /**
     * The client ran AbstractBoat#tick before it sent a move the timer rejects: the held key turned the boat, whatever
     * yaw that move and its Rot report, and once however many such moves the tick sends.
     */
    @Test
    void aMoveTheTimerRejectsTurnsTheBoatByItsKeysOnce() throws Exception {
        for (int moves = 1; moves <= 3; moves++) {
            for (float off : new float[] {0, 30}) {
                try (Ride ride = mount(GROUND_SEAT)) {
                    TurningBoat boat = turningBoat(ride);
                    boat.turn(ride.f, -1);
                    for (int sent = 0; sent < moves; sent++) rejectedMove(ride.f, boat, off);
                    ride.f.tickEnd();
                    assertEquals(boat.deltaRotation, ride.f.player.boatData.deltaRotation, moves + " moves");
                    assertEquals(
                            boat.yaw,
                            ride.f.player.compensatedEntities.getEntity(BOAT).clientPhysicalYaw,
                            moves + " moves, off " + off);
                }
            }
        }
    }

    /** The rejected move gives the boat no position: one beside the boat's next move is still off by that. */
    @Test
    void aMoveBesideTheBoatsAfterARejectedOneFlags() throws Exception {
        try (Ride ride = mount(GROUND_SEAT)) {
            TurningBoat boat = turningBoat(ride);
            boat.turn(ride.f, -1);
            rejectedMove(ride.f, boat, 0);
            ride.f.tickEnd();
            PredictionResult next = boat.tick(ride.f, -1, new Vec3(0.3, 0, 0));
            assertTrue(next.hasFlag(VehicleOffset.class), JavaTickFixture.describe(next));
            assertTrue(next.getOffset() > 0.25, JavaTickFixture.describe(next));
        }
    }

    private static TurningBoat turningBoat(Ride ride) {
        TurningBoat boat = new TurningBoat();
        for (int tick = 0; tick < 4; tick++) {
            JavaTickFixture.assertVehicleExact(boat.tick(ride.f, -1, Vec3.ZERO), tick);
        }
        assertNotEquals(0.0F, ride.f.player.boatData.deltaRotation);
        return boat;
    }

    /** The Rot and move of {@code boat}, reported {@code off} degrees from its yaw, over VehicleTimer's budget. */
    private static void rejectedMove(JavaTickFixture f, TurningBoat boat, float off) throws Exception {
        VehicleTimer timer = f.player.checkManager.getCheck(VehicleTimer.class);
        timer.onRejectedTickEnd();
        timer.setEnabled(true);
        JavaTickFixture.setField(
                AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() + 60_000_000_000L);
        var rot = new ServerboundMovePlayer(0, 0, 0, boat.yaw + 30 + off, 0, true, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        assertTrue(f.moveVehicle(boat.position, boat.yaw + off, 0, true).isCancelled());
        timer.setEnabled(false);
        timer.violations = 0;
        JavaTickFixture.setField(
                AbstractTimerCheck.class, timer, "timerBalanceRealTime", System.nanoTime() - 10_000_000_000L);
    }

    /**
     * The boat stands still until a move off its tick is set back as the left key is sent, turns on the ticks the
     * setback withholds, then takes the setback.
     */
    private static TurningBoat turnThroughASetback(Ride ride) {
        return turnThroughASetback(ride, 0);
    }

    /** As {@link #turnThroughASetback(Ride)}, each withheld tick sending {@code extraMoves} more Rot and moves. */
    private static TurningBoat turnThroughASetback(Ride ride, int extraMoves) {
        TurningBoat boat = new TurningBoat();
        for (int tick = 0; tick < FALL_TICKS; tick++) {
            JavaTickFixture.assertVehicleExact(boat.tick(ride.f, 0, Vec3.ZERO), tick);
        }
        JavaTickFixture.assertRejected(boat.tick(ride.f, -1, new Vec3(0.5, 0, 0)), "VehicleOffset");
        SetBackData setback = ride.f.player.getSetbackTeleportUtil().getRequiredSetBack();
        for (int tick = 0; tick < 2; tick++) boat.tick(ride.f, -1, Vec3.ZERO, extraMoves);
        assertTrue(ride.f.player.getSetbackTeleportUtil().isPendingSetback());
        assertEquals(boat.deltaRotation, ride.f.player.boatData.deltaRotation);
        boat.velocity = ride.acceptSetback(setback);
        boat.position = setback.getTeleportData().getLocation();
        boat.yaw = ride.moves.getLast().yaw();
        return boat;
    }

    /**
     * A boat on stone its rider drives with the left key, which turns it the ticks after the key is sent and thrusts it
     * 0.005 along its yaw; the rider looks 30 degrees to the boat's right.
     */
    private static final class TurningBoat {
        Vec3 position = GROUND_SEAT;
        Vec3 velocity = Vec3.ZERO;
        float deltaRotation;
        float yaw;
        int held;
        float friction = LAND_FRICTION;
        /** Whether the rider holds the forward key as well, from the next keys on, and whether the boat has it. */
        boolean rows;

        boolean rowing;

        /** One client tick sending {@code keys}; the boat reports its vanilla move plus {@code extra}. */
        PredictionResult tick(JavaTickFixture f, int keys, Vec3 extra) {
            return tick(f, keys, extra, 0);
        }

        /** AbstractBoat#tick, and then the {@code keys} LocalPlayer#rideTick hands the boat for the next one. */
        void turn(JavaTickFixture f, int keys) {
            deltaRotation = deltaRotation * friction + held;
            yaw += deltaRotation;
            float thrust = rowing ? 0.04F : held != 0 ? 0.005F : 0.0F;
            velocity = new Vec3(
                    velocity.x * friction + f.player.trigHandler.sin(-yaw * ((float) Math.PI / 180F)) * thrust,
                    0,
                    velocity.z * friction + f.player.trigHandler.cos(yaw * ((float) Math.PI / 180F)) * thrust);
            position = position.add(velocity);
            if (keys != held || rows != rowing) f.input(keys < 0 ? (rows ? FORWARD_LEFT : LEFT) : RELEASED);
            held = keys;
            rowing = rows;
        }

        /** As {@link #tick(JavaTickFixture, int, Vec3)}, sending its Rot and move {@code extraMoves} more times. */
        PredictionResult tick(JavaTickFixture f, int keys, Vec3 extra, int extraMoves) {
            turn(f, keys);
            var rot = new ServerboundMovePlayer(0, 0, 0, yaw + 30, 0, true, false, false, true);
            Vec3 to = position.add(extra);
            var move = new ServerboundMoveVehicle(new Vec3d(to.x, to.y, to.z), yaw, 0, true, true);
            for (int sent = 0; sent <= extraMoves; sent++) {
                f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
                f.listener.onMoveVehicle(f.event(ServerboundPackets.MOVE_VEHICLE, move), f.player, move);
            }
            f.tickEnd();
            return f.player.checkManager.getSimulationProcessor().getLastPrediction();
        }
    }

    private static float groundFriction(int blocks) {
        return groundFriction(blocks, 0.6F);
    }

    private static float groundFriction(int blocks, float friction) {
        float sum = 0.0F;
        for (int i = 0; i < blocks; i++) sum += friction;
        return sum / blocks;
    }

    /**
     * A ridden boat and what the server sends it: the setback's ClientboundMoveVehiclePacket queues the vehicle teleport
     * its echo accepts, and its ClientboundSetEntityMotionPacket decodes to the velocity handleSetEntityMotion gives the
     * boat.
     */
    private record Ride(JavaTickFixture f, List<ClientboundMoveVehicle> moves, List<Vec3> motions)
            implements AutoCloseable {
        /**
         * The client answers the setback's ping and ClientPacketListener#handleMoveVehicle echoes the boat's snapped
         * position and rotation; returns the velocity the boat then has.
         */
        Vec3 acceptSetback(SetBackData setback) {
            f.pongThrough(f.player.lastTransactionSent.get());
            echo(setback);
            assertTrue(setback.isComplete(), "the setback echo was not accepted");
            f.tickEnd();
            return motions.getLast();
        }

        /** The MoveVehicle ClientPacketListener#handleMoveVehicle sends alone for the setback's snapped boat. */
        void echo(SetBackData setback) {
            ClientboundMoveVehicle snap = moves.getLast();
            Vec3 at = setback.getTeleportData().getLocation();
            var echo = new ServerboundMoveVehicle(new Vec3d(at.x, at.y, at.z), snap.yaw(), snap.pitch(), false, true);
            f.listener.onMoveVehicle(f.event(ServerboundPackets.MOVE_VEHICLE, echo), f.player, echo);
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }

    private static Ride mount(Vec3 seat) throws Exception {
        JavaTickFixture f = new JavaTickFixture();
        Ride ride = new Ride(f, new ArrayList<>(), new ArrayList<>());
        f.fixture.registrar.register(routes -> {
            routes.send(ClientboundPackets.MOVE_VEHICLE, PacketListenerPriority.LOW, (event, player, packet) -> {
                ride.moves.add(packet);
                new PacketServerTeleport().onMoveVehicle(event, player, packet);
            });
            routes.send(ClientboundPackets.ENTITY_MOTION, PacketListenerPriority.LOW, (event, player, packet) -> {
                if (packet.entityId() == BOAT) {
                    ride.motions.add(new Vec3(
                            packet.velocity().x(),
                            packet.velocity().y(),
                            packet.velocity().z()));
                }
                player.packetEntityReplication.onSetEntityMotion(event, player, packet);
            });
        });
        f.place(seat, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, seat, 0, 0, 0);
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.xRot = 0;
        f.player.yRot = 0;
        return ride;
    }
}
