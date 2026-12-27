package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A server seats a scaled shulker on a block display to give the display a collision box. Entity#positionRider places
 * it at the display, off the block centre a standing shulker snaps to, and Shulker#canBeCollidedWith admits it there.
 */
class JavaSeatedShulkerCollisionTest {
    private static final int DISPLAY = 100;
    private static final int SHULKER = 101;
    private static final float SCALE = 1.375F;
    private static final Vec3 SEAT = new Vec3(0.5D, FLOOR_Y - 0.3125D, 0.125D);
    private static final double TOP = SEAT.y + SCALE;
    // Past the box of a shulker standing where the packets spawned this one, and inside the seated one's.
    private static final double Z = -0.8D;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void thePlayerLandsAndStaysOnAShulkerRidingADisplay(boolean tracked) throws Exception {
        try (var f = seatedShulker(ClientVersion.V_1_21_11, tracked)) {
            assertBox(f);
            double fall = JavaTickFixture.RESTING_Y;
            f.place(at(TOP + 0.05D), new Vec3(0.0D, fall, 0.0D));
            for (int tick = 0; tick < 4; tick++) {
                PredictionResult stood = f.tick(at(TOP), true);
                assertTrue(exact(stood), "tick " + tick + " " + describe(stood));
            }
        }
    }

    /** Entity#setRemoved stops the passengers riding, which leaves each where it is. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void theShulkerKeepsItsSeatWhenTheDisplayIsRemoved(ClientVersion version) throws Exception {
        try (var f = seatedShulker(version)) {
            f.place(at(TOP), new Vec3(0.0D, JavaTickFixture.RESTING_Y, 0.0D));
            PredictionResult seated = f.tick(at(TOP), true);
            assertTrue(exact(seated), describe(seated));
            f.player.compensatedEntities.removeEntity(DISPLAY);
            assertBox(f);
            for (int tick = 0; tick < 4; tick++) {
                PredictionResult stood = f.tick(at(TOP), true);
                assertTrue(exact(stood), "tick " + tick + " " + describe(stood));
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void standingAboveOrBesideThatShulkerFlags(boolean tracked) throws Exception {
        try (var f = seatedShulker(ClientVersion.V_1_21_11, tracked)) {
            f.place(at(TOP + 0.3D), new Vec3(0.0D, JavaTickFixture.RESTING_Y, 0.0D));
            assertRejected(f.tick(at(TOP + 0.3D), true), "GroundSpoof");
        }
        try (var f = seatedShulker(ClientVersion.V_1_21_11, tracked)) {
            Vec3 beside = new Vec3(0.5D, TOP, SEAT.z - SCALE / 2.0D - 0.31D);
            f.place(beside, new Vec3(0.0D, JavaTickFixture.RESTING_Y, 0.0D));
            assertRejected(f.tick(beside, true), "GroundSpoof");
        }
    }

    /** Entity#canCollideWith excludes a passenger of the same root vehicle. */
    @Test
    void aShulkerRidingTheLocalPlayerDoesNotStopIt() throws Exception {
        try (var f = seatedShulker()) {
            f.setPassengers(DISPLAY, List.of());
            f.setPassengers(f.player.entityID, List.of(SHULKER));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.place(new Vec3(3.5D, FLOOR_Y, 3.5D), Vec3.ZERO);
            for (int tick = 0; tick < 3; tick++) {
                PredictionResult still = f.tick(new Vec3(3.5D, FLOOR_Y, 3.5D), true);
                assertTrue(exact(still), "tick " + tick + " " + describe(still));
            }
        }
    }

    private static Vec3 at(double y) {
        return new Vec3(0.5D, y, Z);
    }

    private static SimpleCollisionBox box(JavaTickFixture f) {
        return f.player.compensatedEntities.getEntity(SHULKER).getPossibleMovementCollisionBoxes();
    }

    private static void assertBox(JavaTickFixture f) {
        SimpleCollisionBox box = box(f);
        assertEquals(SEAT.y, box.minY, 1.0E-6D);
        assertEquals(TOP, box.maxY, 1.0E-6D);
        assertEquals(SEAT.z - SCALE / 2.0D, box.minZ, 1.0E-6D);
        assertEquals(SEAT.z + SCALE / 2.0D, box.maxZ, 1.0E-6D);
    }

    private static JavaTickFixture seatedShulker() throws Exception {
        return seatedShulker(ClientVersion.V_1_21_11);
    }

    private static JavaTickFixture seatedShulker(ClientVersion version) throws Exception {
        return seatedShulker(version, false);
    }

    private static JavaTickFixture seatedShulker(ClientVersion version, boolean tracked) throws Exception {
        var f = new JavaTickFixture(
                version == ClientVersion.V_26_3 ? ProtocolVersion.V26_3 : ProtocolVersion.V1_21_11, version);
        f.trackDisplays(tracked);
        f.addEntity(DISPLAY, "minecraft:block_display", SEAT);
        f.addEntity(SHULKER, "minecraft:shulker", new Vec3(0.5D, FLOOR_Y, 0.5D));
        f.pongThrough(f.player.lastTransactionSent.get());
        var shulker = f.player.compensatedEntities.getEntity(SHULKER);
        shulker.onScale(SCALE);
        shulker.refreshDimensions(f.player);
        f.setPassengers(DISPLAY, List.of(SHULKER));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.place(new Vec3(5.5D, FLOOR_Y, 5.5D), Vec3.ZERO);
        f.tick(new Vec3(5.5D, FLOOR_Y, 5.5D), true);
        return f;
    }
}
