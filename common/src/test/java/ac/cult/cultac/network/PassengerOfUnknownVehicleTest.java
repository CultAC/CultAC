package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A set_passengers that lists the player on an entity the client was never sent.
 * ClientPacketListener#handleSetEntityPassengersPacket ignores it, so the player keeps moving on foot, and its Rot is
 * a LocalPlayer#tick whose travel moved it less than LocalPlayer#sendPosition reports.
 */
class PassengerOfUnknownVehicleTest {
    private static final int VEHICLE = 7197;
    private static final double FALL = -0.0784000015258789;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y + 10, 0.5);

    @Test
    void aTickThatOnlyTurnsStartsTheFall() throws Exception {
        try (var f = listed()) {
            assertNull(f.player.compensatedEntities.vehicles.serverPlayerVehicle);
            f.rideTick();
            PredictionResult fall = f.tick(START.add(0, FALL, 0), false);
            assertTrue(exact(fall), describe(fall));
        }
    }

    @Test
    void hoveringFlags() throws Exception {
        try (var f = listed()) {
            f.rideTick();
            f.tick(START, false);
            assertFalse(exact(f.tick(START, false)));
        }
    }

    @Test
    void aVehicleTheClientHoldsSeatsThePlayer() throws Exception {
        try (var f = new JavaTickFixture()) {
            f.place(START, Vec3.ZERO);
            f.addEntity(VEHICLE, "minecraft:strider", START);
            f.setPassengers(VEHICLE, List.of(f.player.entityID));
            assertEquals(VEHICLE, f.player.compensatedEntities.vehicles.serverPlayerVehicle);
        }
    }

    private static JavaTickFixture listed() throws Exception {
        var f = new JavaTickFixture();
        f.place(START, Vec3.ZERO);
        f.setPassengers(VEHICLE, List.of(3, f.player.entityID, 4));
        f.pongThrough(f.player.lastTransactionSent.get());
        return f;
    }
}
