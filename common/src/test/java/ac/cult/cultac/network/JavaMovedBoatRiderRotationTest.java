package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaLivingEntityPushes;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Two pistons push a boat with two chickens on it, and the player stands between the chickens. The server sends the
 * riders rotations only, so their codec stays on the spawn point; a repeated set_passengers seats them on the boat
 * where it spawned. The client pushes the player from each chicken's seat on the moved boat, also while a rotation
 * packet interpolates a chicken: its handler starts from the seat, which positionRider keeps it on.
 */
class JavaMovedBoatRiderRotationTest {
    private static final int BOAT = 113, FRONT = 114, BACK = 115;

    @Test
    void ridersPushFromTheirSeatsOnTheMovedBoatThroughRotationPackets() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_4)) {
            Vec3 park = new Vec3(6.5, FLOOR_Y, 0.5);
            f.place(park, new Vec3(0, -.0784000015258789, 0));
            f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
            var registry = DataTables.defaults().registry();
            int piston = registry.block("minecraft:piston").defaultState();
            BlockPos east = new BlockPos(0, FLOOR_Y, 0), west = new BlockPos(4, FLOOR_Y, 0);
            f.player.compensatedWorld.updateBlock(east, registry.with(piston, "facing", "east"));
            f.player.compensatedWorld.updateBlock(west, registry.with(piston, "facing", "west"));
            for (int i = 0; i < 3; i++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();

            int transaction = f.player.lastTransactionReceived.get();
            Vec3 spawn = new Vec3(2.5, FLOOR_Y, .5);
            var replication = f.player.packetEntityReplication;
            replication.addEntity(BOAT, EntityTypeIds.OAK_BOAT, spawn, -39.3F, 0, 0, transaction);
            replication.addEntity(FRONT, EntityTypeIds.CHICKEN, spawn, 50.7F, 0, 0, transaction);
            replication.addEntity(BACK, EntityTypeIds.CHICKEN, spawn, 230.7F, 0, 0, transaction);
            // /summon sends set_passengers twice; the second one seats the known riders on the unmoved boat.
            for (int i = 0; i < 2; i++) {
                f.setPassengers(BOAT, List.of(FRONT, BACK));
                f.pongThrough(f.player.lastTransactionSent.get());
            }
            for (int i = 0; i < 3; i++) f.tick(park, true);
            rotate(f, BACK, -100F, false);
            for (int i = 0; i < 6; i++) f.tick(park, true);

            f.player.compensatedWorld.pistons.handleBlockEvent(east, 0, 5);
            f.player.compensatedWorld.pistons.handleBlockEvent(west, 0, 4);
            for (int i = 0; i < 6; i++) f.tick(park, true);

            var entities = f.player.compensatedEntities;
            Vec3[] seats = {seat(entities.getEntity(FRONT)), seat(entities.getEntity(BACK))};
            Vec3 position = new Vec3(2.6, FLOOR_Y + .5625, .5);
            f.place(position, Vec3.ZERO);
            Vec3 velocity = Vec3.ZERO;
            for (int tick = 0; tick < 12; tick++) {
                if (tick == 3) rotate(f, BACK, -129.375F, true);
                Vec3 move = new Vec3(velocity.x, 0, velocity.z);
                position = position.add(move);
                var result = f.tick(position, tick > 0);
                assertTrue(exact(result), "tick " + tick + ": " + describe(result));
                // The first move after the teleport is airborne; chickens tick after the player.
                double friction = tick > 1 ? 0.6F * 0.91F : 0.91F;
                Vec3 push = Vec3.ZERO;
                for (Vec3 seat : seats) {
                    if (Math.abs(seat.x - position.x) < .5 && Math.abs(seat.z - position.z) < .5)
                        push = push.add(JavaLivingEntityPushes.impulse(seat, position));
                }
                velocity = new Vec3(move.x * friction + push.x, 0, move.z * friction + push.z);
            }
        }
    }

    /** move_entity_rot for a rider, optionally followed by the boat's position sync on the pushed position. */
    private static void rotate(JavaTickFixture f, int id, float yaw, boolean boatSync) {
        var packet = new ClientboundMoveEntity(
                id, new EntityDelta.Linear((short) 0, (short) 0, (short) 0), yaw, 0F, false, false, true);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, packet, false);
        f.player.packetEntityReplication.onMoveEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        if (boatSync) {
            var sync = new ClientboundEntityPositionSync(
                    BOAT, new PositionPath.Linear(new Vec3d(2.6875, FLOOR_Y, .5)), -39.3F, 0F, true);
            var syncEvent = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, sync, false);
            f.player.packetEntityReplication.onEntityPositionSync(syncEvent, f.player, sync);
            syncEvent.tasksAfter().forEach(Runnable::run);
        }
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static Vec3 seat(PacketEntity rider) {
        var box = rider.getPossibleMovementCollisionBoxCandidates().getFirst();
        return new Vec3((box.minX + box.maxX) / 2, box.minY, (box.minZ + box.maxZ) / 2);
    }
}
