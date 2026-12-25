package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveVehicle;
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
            f.pongThrough(f.player.lastTransactionSent.get() - 1);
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
        if (withWall) {
            for (BlockPos pos : wall()) f.player.compensatedWorld.updateBlock(pos, BlockIds.STONE.defaultState());
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        f.place(new Vec3(-0.5, FLOOR_Y, 1.5), Vec3.ZERO);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, FLUSH, BOAT_YAW, 0, 0);
        f.player.compensatedEntities.getEntity(BOAT).onGround = true;
        f.player.compensatedEntities.serverPositionsMap.put(
                BOAT, new TrackerData(FLUSH.x, FLUSH.y, FLUSH.z, BOAT_YAW, 0, EntityTypeIds.OAK_BOAT, 0));
        f.input(FORWARD);
        f.tickEnd();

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
