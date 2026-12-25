package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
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

    private static void assertAt(JavaTickFixture f, double x) {
        SimpleCollisionBox box = box(f);
        assertEquals(x, (box.minX + box.maxX) / 2.0, 1.0E-6, box.toString());
        SimpleCollisionBox push = f.player.compensatedEntities.untrackedRiderPushBox(rider(f));
        assertEquals(x, (push.minX + push.maxX) / 2.0, 1.0E-6, push.toString());
    }
}
