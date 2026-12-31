package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveVehicle;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPing;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetPassengers;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPaddleBoat;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.data.TrackerData;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A 26.1 client mounts a boat resting with its box flush against a stone wall on +x, facing the wall and holding
 * forward. The mount resync's nudge is clear of the wall, so a client that answers in vanilla order paddles into the
 * wall exactly, and one that applies only the nudge still collides with the wall.
 */
class VehicleMountWallTest {
    private static final int BOAT = 1041;
    private static final double BOAT_HALF_WIDTH = 1.375F / 2.0;
    private static final int WALL_X = 2;
    // Facing +x: AbstractBoat#controlBoat pushes along (sin(-yaw), cos(yaw)).
    private static final float BOAT_YAW = -90.0F;
    private static final Vec3 FLUSH = new Vec3(WALL_X - BOAT_HALF_WIDTH, FLOOR_Y, 1.5);
    private static final float LAND_FRICTION = 0.6F;
    private static final float FORWARD_THRUST = 0.04F;
    private static final int TICKS = 6;

    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);

    @Test
    void aBoatFlushAgainstAWallAnsweredInVanillaOrderPaddlesIntoItExactly() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_1, ClientVersion.V_26_1)) {
            List<Vec3> moves = mount(f);
            assertEquals(FLUSH, moves.getLast());
            // ClientPacketListener#handleMoveVehicle answers each move_vehicle, then the bundle's proof ping.
            for (Vec3 move : moves) f.moveVehicle(move, BOAT_YAW, 0, true);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertEquals(0, f.player.getSetbackTeleportUtil().vehicleTeleports().queuedVehicleTeleportCount());

            for (int tick = 0; tick < TICKS; tick++) assertVehicleExact(paddleTick(f, FLUSH), tick);
        }
    }

    /**
     * A client that answers the proof ping first, echoes only the nudge and never the resync behind it, then drives the
     * boat forward as if no wall stood there, is not let through the wall.
     */
    @Test
    void anEchoOfTheNudgeAloneDoesNotLetTheBoatThroughTheWall() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_1, ClientVersion.V_26_1)) {
            List<Vec3> moves = mount(f);
            assertEquals(2, moves.size());
            Vec3 nudge = moves.getFirst();
            f.pongThrough(f.player.lastTransactionSent.get());
            f.moveVehicle(nudge, BOAT_YAW, 0, true);

            Vec3 position = new Vec3(nudge.x, FLOOR_Y, nudge.z);
            double velocityX = 0.0;
            float thrust = 0.0F;
            boolean caught = false;
            for (int tick = 0; tick < TICKS && !caught; tick++) {
                velocityX = velocityX * LAND_FRICTION
                        + f.player.trigHandler.sin(-BOAT_YAW * ((float) Math.PI / 180F)) * thrust;
                // The first ride tick's AbstractBoat#controlBoat runs before the rider hands the boat its input.
                thrust = FORWARD_THRUST;
                position = position.add(velocityX, 0.0, 0.0);
                PredictionResult result = paddleTick(f, position);
                caught = !result.getFlags().isEmpty()
                        || f.player.getSetbackTeleportUtil().isPendingSetback();
            }
            assertTrue(caught, "the boat drove " + (position.x - FLUSH.x) + " into the wall unflagged");
        }
    }

    /**
     * The server fills the empty cells the boat rests flush against, the client withholds that ping and mounts, then
     * answers every ping before it echoes the nudge alone and drives into the new wall.
     */
    @Test
    void aWallStillUnansweredAtTheMountDoesNotLetANudgeAloneThrough() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_1, ClientVersion.V_26_1)) {
            f.player.sendTransaction();
            int wallTransaction = f.player.lastTransactionSent.get();
            for (BlockPos pos : wall()) {
                f.player.compensatedWorld.queueServerBlockUpdate(
                        pos.x(), pos.y(), pos.z(), BlockIds.STONE.defaultState(), wallTransaction);
            }
            List<Vec3> moves = mount(f, false);
            assertEquals(2, moves.size());
            f.pongThrough(f.player.lastTransactionSent.get());
            f.moveVehicle(moves.getFirst(), BOAT_YAW, 0, true);

            assertCaughtDrivingIntoTheWall(f, moves.getFirst());
        }
    }

    /**
     * A client that echoes the nudge alone ahead of the proof ping, and never the resync behind it, is not let through
     * a wall the server builds afterwards in the cells the boat rested flush against.
     */
    @Test
    void aWallBuiltAfterANudgeAloneDoesNotLetTheBoatThrough() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_1, ClientVersion.V_26_1)) {
            List<Vec3> moves = mount(f, false);
            assertEquals(2, moves.size());
            f.moveVehicle(moves.getFirst(), BOAT_YAW, 0, true);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.player.sendTransaction();
            int wallTransaction = f.player.lastTransactionSent.get();
            for (BlockPos pos : wall()) {
                f.player.compensatedWorld.queueServerBlockUpdate(
                        pos.x(), pos.y(), pos.z(), BlockIds.STONE.defaultState(), wallTransaction);
            }
            f.pongThrough(wallTransaction);

            assertCaughtDrivingIntoTheWall(f, moves.getFirst());
        }
    }

    @Test
    void a1_21_11ClientMountingInABundleThatAlreadyHoldsAPingPaddlesIntoTheWallExactly() throws Exception {
        assertMountInASharedBundlePaddlesExactly(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
    }

    @Test
    void a26_1ClientMountingInABundleThatAlreadyHoldsAPingPaddlesIntoTheWallExactly() throws Exception {
        assertMountInASharedBundlePaddlesExactly(ProtocolVersion.V26_1, ClientVersion.V_26_1);
    }

    @Test
    void a1_21_2ClientMountingInABundleThatAlreadyHoldsAPingPaddlesIntoTheWallExactly() throws Exception {
        assertMountInASharedBundlePaddlesExactly(ProtocolVersion.V1_21_3, ClientVersion.V_1_21_2);
    }

    /**
     * The mount's set_passengers goes out in a flush bundle that already holds a CultAC ping, and the client handles
     * the bundle in one task: that ping's pong, the mount, each move_vehicle's echo, then the pings after them.
     */
    private static void assertMountInASharedBundlePaddlesExactly(ProtocolVersion protocol, ClientVersion client)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, client)) {
            f.player.recordProvenance(true);
            List<Object> wire = mountThroughEncoder(f, true, true);
            assertEquals(2, vehicleMoves(wire).size());
            clientHandlesBundle(f, wire);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
            assertEquals(0, f.player.getSetbackTeleportUtil().vehicleTeleports().queuedVehicleTeleportCount());

            for (int tick = 0; tick < TICKS; tick++) assertVehicleExact(paddleTick(f, FLUSH), tick);
        }
    }

    /** As {@link #aWallStillUnansweredAtTheMountDoesNotLetANudgeAloneThrough}, for a 1.21.2 client. */
    @Test
    void aWallStillUnansweredAtTheMountDoesNotLetANudgeAloneThroughOn1_21_2() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_3, ClientVersion.V_1_21_2)) {
            f.player.recordProvenance(true);
            f.player.sendTransaction();
            int wallTransaction = f.player.lastTransactionSent.get();
            for (BlockPos pos : wall()) {
                f.player.compensatedWorld.queueServerBlockUpdate(
                        pos.x(), pos.y(), pos.z(), BlockIds.STONE.defaultState(), wallTransaction);
            }
            List<Vec3> moves = vehicleMoves(mountThroughEncoder(f, false, false));
            assertEquals(2, moves.size());
            f.pongThrough(f.player.lastTransactionSent.get());
            f.moveVehicle(moves.getFirst(), BOAT_YAW, 0, true);

            assertCaughtDrivingIntoTheWall(f, moves.getFirst());
        }
    }

    /** As {@link #aWallBuiltAfterANudgeAloneDoesNotLetTheBoatThrough}, for a 1.21.2 client. */
    @Test
    void aWallBuiltAfterANudgeAloneDoesNotLetTheBoatThroughOn1_21_2() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_3, ClientVersion.V_1_21_2)) {
            f.player.recordProvenance(true);
            List<Vec3> moves = vehicleMoves(mountThroughEncoder(f, false, false));
            assertEquals(2, moves.size());
            f.moveVehicle(moves.getFirst(), BOAT_YAW, 0, true);
            f.pongThrough(f.player.lastTransactionSent.get());
            f.player.sendTransaction();
            int wallTransaction = f.player.lastTransactionSent.get();
            for (BlockPos pos : wall()) {
                f.player.compensatedWorld.queueServerBlockUpdate(
                        pos.x(), pos.y(), pos.z(), BlockIds.STONE.defaultState(), wallTransaction);
            }
            f.pongThrough(wallTransaction);

            assertCaughtDrivingIntoTheWall(f, moves.getFirst());
        }
    }

    /** Vanilla free-space boat moves from {@code start}, facing the wall and holding forward, until caught. */
    private static void assertCaughtDrivingIntoTheWall(JavaTickFixture f, Vec3 start) {
        Vec3 position = new Vec3(start.x, FLOOR_Y, start.z);
        double velocityX = 0.0;
        float thrust = 0.0F;
        boolean caught = false;
        for (int tick = 0; tick < TICKS && !caught; tick++) {
            velocityX = velocityX * LAND_FRICTION
                    + f.player.trigHandler.sin(-BOAT_YAW * ((float) Math.PI / 180F)) * thrust;
            thrust = FORWARD_THRUST;
            position = position.add(velocityX, 0.0, 0.0);
            PredictionResult result = paddleTick(f, position);
            caught = !result.getFlags().isEmpty() || f.player.getSetbackTeleportUtil().isPendingSetback();
        }
        assertTrue(caught, "the boat drove " + (position.x - FLUSH.x) + " into the wall unflagged");
    }

    private static List<BlockPos> wall() {
        var wall = new ArrayList<BlockPos>();
        for (int y = FLOOR_Y; y <= FLOOR_Y + 1; y++) {
            for (int z = -1; z <= 4; z++) wall.add(new BlockPos(WALL_X, y, z));
        }
        return wall;
    }

    private static List<Vec3> mount(JavaTickFixture f) {
        return mount(f, true);
    }

    /** The wall, the boat resting flush against it with the rider holding forward, and the mount's move_vehicles. */
    private static List<Vec3> mount(JavaTickFixture f, boolean withWall) {
        restingBoat(f, withWall);
        var packet = new ClientboundSetPassengers(BOAT, List.of(f.player.entityID));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_PASSENGERS, packet, false);
        f.player.packetEntityReplication.onSetPassengers(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return event.writesAfter().stream()
                .map(CultWrite::packet)
                .filter(ClientboundMoveVehicle.class::isInstance)
                .map(ClientboundMoveVehicle.class::cast)
                .map(move -> new Vec3(
                        move.position().x(), move.position().y(), move.position().z()))
                .toList();
    }

    /** The wall, and the boat resting flush against it with the rider holding forward. */
    private static void restingBoat(JavaTickFixture f, boolean withWall) {
        if (withWall) {
            for (BlockPos pos : wall()) f.player.compensatedWorld.updateBlock(pos, BlockIds.STONE.defaultState());
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(new Vec3(-0.5, FLOOR_Y, 1.5), Vec3.ZERO);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, FLUSH, BOAT_YAW, 0, 0);
        f.player.compensatedEntities.getEntity(BOAT).onGround = true;
        f.player.compensatedEntities.serverPositionsMap.put(
                BOAT, new TrackerData(FLUSH.x, FLUSH.y, FLUSH.z, BOAT_YAW, 0, EntityTypeIds.OAK_BOAT, 0));
        f.input(FORWARD);
        f.tickEnd();
    }

    /** A ping CultAC wrote earlier in the flush bundle. */
    private record Pong(int transaction) {}

    /**
     * The mount's set_passengers as CultEncoder writes it, optionally into a flush bundle that already holds a CultAC
     * ping: the event shares that ping, and each write CultAC appends goes through CultAC's send handlers unless it is
     * silent. Returns the wire in order.
     */
    private static List<Object> mountThroughEncoder(JavaTickFixture f, boolean withWall, boolean sharedPing) {
        restingBoat(f, withWall);
        var wire = new ArrayList<Object>();
        var tasks = new ArrayList<Runnable>();
        int shared = 0;
        if (sharedPing) {
            f.player.sendTransaction();
            shared = f.player.lastTransactionSent.get();
            wire.add(new Pong(shared));
        }
        var packet = new ClientboundSetPassengers(BOAT, List.of(f.player.entityID));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_PASSENGERS, packet, false);
        event.sharedPing(shared);
        f.player.packetEntityReplication.onSetPassengers(event, f.player, packet);
        emit(f, event, packet, wire, tasks);
        tasks.forEach(Runnable::run);
        return wire;
    }

    private static void emit(
            JavaTickFixture f, PacketSendEvent<?> event, Object packet, List<Object> wire, List<Runnable> tasks) {
        if (event.leadingPing() != null) write(f, event.leadingPing(), wire, tasks);
        for (CultWrite write : List.copyOf(event.writesBefore())) write(f, write, wire, tasks);
        wire.add(packet);
        for (CultWrite write : List.copyOf(event.writesAfter())) write(f, write, wire, tasks);
        tasks.addAll(event.tasksAfter());
    }

    private static void write(JavaTickFixture f, CultWrite write, List<Object> wire, List<Runnable> tasks) {
        Object packet = write.packet();
        if (!write.silent() && packet instanceof ClientboundMoveVehicle move) {
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_VEHICLE, move, true);
            event.authored();
            new PacketServerTeleport().onMoveVehicle(event, f.player, move);
            if (!event.isCancelled()) emit(f, event, move, wire, tasks);
        } else if (!write.silent() && packet instanceof ClientboundEntityMotion motion) {
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_MOTION, motion, true);
            event.authored();
            f.player.packetEntityReplication.onSetEntityMotion(event, f.player, motion);
            if (!event.isCancelled()) emit(f, event, motion, wire, tasks);
        } else {
            wire.add(packet);
        }
    }

    private static List<Vec3> vehicleMoves(List<Object> wire) {
        return wire.stream()
                .filter(ClientboundMoveVehicle.class::isInstance)
                .map(ClientboundMoveVehicle.class::cast)
                .map(move -> new Vec3(
                        move.position().x(), move.position().y(), move.position().z()))
                .toList();
    }

    /**
     * ClientPacketListener#handleBundlePacket handles the bundle in order in one task: handlePing answers each ping,
     * and handleMoveVehicle snaps a target more than 1.0E-5F away, then answers with the boat's position.
     */
    private static void clientHandlesBundle(JavaTickFixture f, List<Object> wire) {
        Vec3 boat = FLUSH;
        boolean riding = false;
        for (Object packet : wire) {
            if (packet instanceof Pong pong) {
                f.pongThrough(pong.transaction());
            } else if (packet instanceof ClientboundPing ping) {
                f.pongThrough(transactionOf(f, ping.id()));
            } else if (packet instanceof ClientboundSetPassengers) {
                riding = true;
            } else if (packet instanceof ClientboundMoveVehicle move && riding) {
                Vec3 target = new Vec3(
                        move.position().x(), move.position().y(), move.position().z());
                if (target.distanceTo(boat) > 1.0E-5F) boat = target;
                f.moveVehicle(boat, BOAT_YAW, 0, true);
            }
        }
    }

    private static int transactionOf(JavaTickFixture f, int wireId) {
        for (int transaction = f.player.lastTransactionSent.get(); transaction > 0; transaction--) {
            Integer id = f.player.wireIdOf(transaction);
            if (id != null && id == wireId) return transaction;
        }
        throw new IllegalStateException("no ping " + wireId);
    }

    /** A ride tick holding forward: both paddles, the rider's Rot, the boat's move to {@code to}, the tick end. */
    private static PredictionResult paddleTick(JavaTickFixture f, Vec3 to) {
        var paddle = new ServerboundPaddleBoat(true, true);
        CheckManagerListener.receiveGeneric(f.event(ServerboundPackets.PADDLE_BOAT, paddle), f.player);
        var rot = new ServerboundMovePlayer(0, 0, 0, BOAT_YAW, 90, false, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        f.moveVehicle(to, BOAT_YAW, 0, true);
        f.tickEnd();
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }
}
