package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.EntityPositionWorlds;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class JavaCartBoatCollisionTest {
    private static final int CART = 100;
    private static final int BOAT = 101;
    private static final double TOP = FLOOR_Y + 0.1875D + 0.5625D;
    private static final Vec3 FALL = new Vec3(0, JavaTickFixture.RESTING_Y, 0);

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void landsAndStaysOnTheBoat(ClientVersion version) throws Exception {
        try (var f = mounted(version)) {
            f.place(new Vec3(0.5, TOP + 0.05, 0.5), FALL);
            for (int i = 0; i < 4; i++) {
                var result = f.tick(new Vec3(0.5, TOP, 0.5), true);
                assertTrue(exact(result), describe(result));
            }
        }
    }

    @Test
    void sideContactStartsAtTheExactHull() throws Exception {
        try (var f = mounted(ClientVersion.V_26_3)) {
            double side = 0.5 + 0.6875;
            Vec3 start = new Vec3(side + 0.4, FLOOR_Y, 0.5);
            var sweep = SimpleCollisionBox.between(side + 0.001, FLOOR_Y, 0.2, side + 0.7, FLOOR_Y + 1.8, 0.8);
            assertFalse(EntityPositionWorlds.mayMeetEntity(f.player, start, sweep));
            sweep.minX = side - 0.001;
            assertTrue(EntityPositionWorlds.mayMeetEntity(f.player, start, sweep));
        }
    }

    @Test
    void noSupportAboveBesideOrAtTheOldBoatPosition() throws Exception {
        for (Vec3 at : List.of(new Vec3(0.5, TOP + 0.03, 0.5),
                new Vec3(0.5 + 0.6875 + 0.31, TOP, 0.5), new Vec3(4.5, FLOOR_Y + 0.5625, 0.5))) {
            try (var f = mounted(ClientVersion.V_1_21_11)) {
                f.place(at, FALL);
                assertRejected(f.tick(at, true), "GroundSpoof");
            }
        }
    }

    private static JavaTickFixture mounted(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(switch (version) {
            case V_26_3 -> ProtocolVersion.V26_3;
            case V_26_2 -> ProtocolVersion.V26_2;
            default -> ProtocolVersion.V1_21_11;
        }, version);
        f.addEntity(CART, "minecraft:minecart", new Vec3(0.5, FLOOR_Y, 0.5));
        f.addEntity(BOAT, "minecraft:oak_boat", new Vec3(4.5, FLOOR_Y, 0.5));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.setPassengers(CART, List.of(BOAT));
        f.pongThrough(f.player.lastTransactionSent.get());
        Vec3 away = new Vec3(5.5, FLOOR_Y, 5.5);
        f.place(away, Vec3.ZERO);
        f.tick(away, true);
        var entities = f.player.compensatedEntities;
        assertTrue(entities.isUntrackedRider(entities.getEntity(BOAT)));
        return f;
    }
}
