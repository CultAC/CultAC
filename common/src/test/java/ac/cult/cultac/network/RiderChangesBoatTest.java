package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Entity#stopRiding and Entity#startRiding move nobody, so a rider stays where it sat or stood until its new vehicle's
 * next tick.
 */
class RiderChangesBoatTest {
    private static final int FROM = 100;
    private static final int TO = 101;
    private static final int RIDER = 102;
    private static final Vec3 AT = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final double APART = 2.0;
    private static final int STAYS = 103;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, TAKEN",
        "V1_21_11, V_1_21_11, OLD_LIST_FIRST",
        "V1_21_11, V_1_21_11, OLD_BOAT_REMOVED",
        "V26_2, V_26_2, TAKEN",
        "V26_2, V_26_2, OLD_LIST_FIRST",
        "V26_2, V_26_2, OLD_BOAT_REMOVED",
        "V26_3, V_26_3, TAKEN",
        "V26_3, V_26_3, OLD_LIST_FIRST",
        "V26_3, V_26_3, OLD_BOAT_REMOVED"
    })
    void theRiderKeepsItsOldSeatUntilTheNextTick(ProtocolVersion protocol, ClientVersion version, Leaving leaving)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            f.place(AT.add(0, 0, 5), Vec3.ZERO);
            f.player.compensatedEntities.addEntity(FROM, EntityTypeIds.OAK_BOAT, AT, 0, 0, 0);
            f.player.compensatedEntities.addEntity(TO, EntityTypeIds.OAK_BOAT, AT.add(APART, 0, 0), 0, 0, 0);
            f.player.compensatedEntities.addEntity(RIDER, EntityTypeIds.PLAYER, AT, 0, 0, 0);
            f.setPassengers(FROM, List.of(RIDER));
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < 5; tick++) f.tickEnd();
            assertAt(f, AT.x);

            leaving.apply(f);
            f.setPassengers(TO, List.of(RIDER));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertSame(f.player.compensatedEntities.getEntity(TO), rider(f).getRiding());
            assertAt(f, AT.x);
            f.tickEnd();
            assertAt(f, AT.x + APART);
        }
    }

    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, false",
        "V1_21_11, V_1_21_11, true",
        "V26_2, V_26_2, false",
        "V26_2, V_26_2, true",
        "V26_3, V_26_3, false",
        "V26_3, V_26_3, true"
    })
    void aRiderWhoStoodStaysThereUntilTheNextTick(ProtocolVersion protocol, ClientVersion version, boolean mob)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            f.place(AT.add(0, 0, 5), Vec3.ZERO);
            f.player.compensatedEntities.addEntity(TO, EntityTypeIds.OAK_BOAT, AT.add(APART, 0, 0), 0, 0, 0);
            f.player.compensatedEntities.addEntity(RIDER, mob ? EntityTypeIds.COW : EntityTypeIds.PLAYER, AT, 0, 0, 0);
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < 5; tick++) f.tickEnd();
            assertEquals(AT.y, box(f).minY, 1.0E-6);
            f.setPassengers(TO, List.of(RIDER));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertAt(f, AT.x);
            assertEquals(AT.y, box(f).minY, 1.0E-6);
            f.tickEnd();
            assertAt(f, AT.x + APART);
        }
    }

    /** The rider behind moves to the seat for one only in the old boat's next tick, whichever list comes first. */
    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, true",
        "V1_21_11, V_1_21_11, false",
        "V26_2, V_26_2, true",
        "V26_2, V_26_2, false",
        "V26_3, V_26_3, true",
        "V26_3, V_26_3, false"
    })
    void theOneWhoStaysKeepsTheBackSeatUntilTheNextTick(
            ProtocolVersion protocol, ClientVersion version, boolean newListFirst) throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            f.place(AT.add(0, 0, 5), Vec3.ZERO);
            f.player.compensatedEntities.addEntity(FROM, EntityTypeIds.OAK_BOAT, AT, 0, 0, 0);
            f.player.compensatedEntities.addEntity(TO, EntityTypeIds.OAK_BOAT, AT.add(APART, 0, 0), 0, 0, 0);
            f.player.compensatedEntities.addEntity(RIDER, EntityTypeIds.PLAYER, AT, 0, 0, 0);
            f.player.compensatedEntities.addEntity(STAYS, EntityTypeIds.PLAYER, AT, 0, 0, 0);
            f.setPassengers(FROM, List.of(RIDER, STAYS));
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < 5; tick++) f.tickEnd();
            double back = z(f, STAYS);
            assertNotEquals(AT.z, back, 0.1);

            if (newListFirst) f.setPassengers(TO, List.of(RIDER));
            f.setPassengers(FROM, List.of(STAYS));
            if (!newListFirst) f.setPassengers(TO, List.of(RIDER));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertEquals(back, z(f, STAYS), 1.0E-6);
            f.tickEnd();
            assertEquals(AT.z, z(f, STAYS), 1.0E-6);
        }
    }

    /** Neither list seats it: the rider is dropped where it stood or sat before the first of them. */
    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, true",
        "V1_21_11, V_1_21_11, false",
        "V26_2, V_26_2, true",
        "V26_2, V_26_2, false",
        "V26_3, V_26_3, true",
        "V26_3, V_26_3, false"
    })
    void aRiderDroppedFromTheOwnBoatBeforeItsTickIsWhereItWas(
            ProtocolVersion protocol, ClientVersion version, boolean boards) throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            f.place(AT, Vec3.ZERO);
            f.player.compensatedEntities.addEntity(FROM, EntityTypeIds.OAK_BOAT, AT, 0, 0, 0);
            f.player.compensatedEntities.addEntity(RIDER, EntityTypeIds.PLAYER, AT.add(APART, 0, 0), 0, 0, 0);
            f.setPassengers(FROM, boards ? List.of(f.player.entityID) : List.of(f.player.entityID, RIDER));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.input(NONE);
            for (int tick = 0; tick < 5; tick++) f.rideTick();
            SimpleCollisionBox before = box(f);
            f.setPassengers(FROM, boards ? List.of(f.player.entityID, RIDER) : List.of(RIDER, f.player.entityID));
            f.setPassengers(FROM, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertEquals((before.minX + before.maxX) / 2.0, (box(f).minX + box(f).maxX) / 2.0, 1.0E-6);
            assertEquals(before.minY, box(f).minY, 1.0E-6);
            assertEquals((before.minZ + before.maxZ) / 2.0, z(f, RIDER), 1.0E-6);
        }
    }

    /** Entity#snapTo puts a rider more than 64 blocks from its seat at the synced place. */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void aRiderOfTheOwnBoatSyncedFarAwayAndDroppedIsThere(ProtocolVersion protocol, ClientVersion version)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            f.place(AT, Vec3.ZERO);
            f.player.compensatedEntities.addEntity(FROM, EntityTypeIds.OAK_BOAT, AT, 0, 0, 0);
            f.player.compensatedEntities.addEntity(RIDER, EntityTypeIds.PLAYER, AT, 0, 0, 0);
            f.setPassengers(FROM, List.of(f.player.entityID, RIDER));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.input(NONE);
            for (int tick = 0; tick < 5; tick++) f.rideTick();
            var packet = new ClientboundEntityPositionSync(
                    RIDER, new PositionPath.Linear(new Vec3d(AT.x, AT.y + 70.0, AT.z)), 0.0F, 0.0F, false);
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
            f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
            f.setPassengers(FROM, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertEquals(AT.y + 70.0, box(f).minY, 1.0E-6);
            assertEquals(AT.z, z(f, RIDER), 1.0E-6);
        }
    }

    /** How the rider leaves the old boat in the tick it mounts the new one. */
    private enum Leaving {
        TAKEN {
            @Override
            void apply(JavaTickFixture f) {}
        },
        OLD_LIST_FIRST {
            @Override
            void apply(JavaTickFixture f) {
                f.setPassengers(FROM, List.of());
            }
        },
        OLD_BOAT_REMOVED {
            @Override
            void apply(JavaTickFixture f) {
                f.player.compensatedEntities.removeEntity(FROM);
            }
        };

        abstract void apply(JavaTickFixture f);
    }

    private static PacketEntity rider(JavaTickFixture f) {
        return f.player.compensatedEntities.getEntity(RIDER);
    }

    private static SimpleCollisionBox box(JavaTickFixture f) {
        return f.player.compensatedEntities.currentMovementBox(rider(f));
    }

    private static double z(JavaTickFixture f, int id) {
        SimpleCollisionBox box =
                f.player.compensatedEntities.currentMovementBox(f.player.compensatedEntities.getEntity(id));
        return (box.minZ + box.maxZ) / 2.0;
    }

    private static void assertAt(JavaTickFixture f, double x) {
        SimpleCollisionBox box = box(f);
        assertEquals(x, (box.minX + box.maxX) / 2.0, 1.0E-6, box.toString());
        SimpleCollisionBox push = f.player.compensatedEntities.untrackedRiderPushBox(rider(f));
        assertEquals(x, (push.minX + push.maxX) / 2.0, 1.0E-6, push.toString());
    }
}
