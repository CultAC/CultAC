package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/** AbstractBoat#positionRider turns a passenger's seat by the boat's yRot, whatever set it. */
class JavaTurnedBoatRiderSeatTest {
    private static final int BOAT = 100;
    private static final int PIG = 101;
    private static final int COW = 102;
    private static final float SPAWN_YAW = -12.65625F;
    private static final float YAW = 66.95F;
    private static final Vec3 REST = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 FAR = REST.add(0, 0, 80);

    /**
     * ClientPacketListener#handleEntityPositionSync snaps an entity to a position more than 64 blocks away, yaw
     * included.
     */
    @Test
    void aBoatSnappedByAFarSyncSeatsItsRidersAlongTheSentYaw() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            var entities = f.player.compensatedEntities;
            f.player.compensatedWorld.ensureValidationChunkLoaded(0, 5);
            boat(f, FAR);
            f.setPassengers(BOAT, List.of(PIG, COW));
            sync(f, REST);
            f.statusTick(true, false);

            assertCentre(REST, entities.getEntity(PIG).getPossibleMovementCollisionBoxes());
        }
    }

    /** The boat keeps the yaw its local driver turned it to after the driver leaves it. */
    @Test
    void aBoatItsLocalDriverTurnedKeepsItsYawForTheRidersLeftAboard() throws Exception {
        try (var f = new JavaTickFixture()) {
            var entities = f.player.compensatedEntities;
            boat(f, REST);
            entities.vehicles.applyVehiclePassengers(BOAT, new int[] {f.player.entityID, PIG});
            entities.vehicles.applyControlledVehicleMove(entities.getEntity(BOAT), REST, true, YAW, 0);

            entities.vehicles.applyVehiclePassengers(BOAT, new int[] {PIG, COW});
            f.player.packetStateData.acceptedClientTick++;
            entities.tickClientEntities(entity -> {});

            assertCentre(REST, entities.getEntity(PIG).getPossibleMovementCollisionBoxes());
        }
    }

    private static void boat(JavaTickFixture f, Vec3 at) {
        var entities = f.player.compensatedEntities;
        entities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, at, SPAWN_YAW, 0, 0);
        entities.addEntity(PIG, EntityTypeIds.PIG, at, 0, 0, 0);
        entities.addEntity(COW, EntityTypeIds.COW, at, 0, 0, 0);
    }

    private static void sync(JavaTickFixture f, Vec3 at) {
        var packet = new ClientboundEntityPositionSync(
                BOAT, new PositionPath.Linear(new Vec3d(at.x, at.y, at.z)), YAW, 0, true);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** The first of two passengers sits at 0.2, an animal 0.2 further forward. */
    private static void assertCentre(Vec3 boat, SimpleCollisionBox seat) {
        double yaw = Math.toRadians(YAW);
        assertEquals(boat.x - 0.4F * Math.sin(yaw), (seat.minX + seat.maxX) / 2, 1.0E-3, "x of " + seat);
        assertEquals(boat.z + 0.4F * Math.cos(yaw), (seat.minZ + seat.maxZ) / 2, 1.0E-3, "z of " + seat);
    }
}
