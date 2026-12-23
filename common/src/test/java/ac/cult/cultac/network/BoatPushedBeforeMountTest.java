package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.prediction.OffsetHandler;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * AbstractBoat#tick zeroes the delta movement of a boat the client does not control and then pushes it from the local
 * player whose box meets its own inflated by 0.2F, so the first ridden tick starts from the push of the tick before the
 * mount. EntitySelector#pushableBy offers a client's boat no other entity. Observing, no resync resets the boat's motion.
 */
class BoatPushedBeforeMountTest {
    private static final int BOAT = 100;
    private static final double AIR_Y = FLOOR_Y + 8;
    private static final Vec3 BOAT_AT = new Vec3(3.5, AIR_Y, 0.5);
    /** Where a recorded rider falling past the boat was one tick before the client handled its mount. */
    private static final Vec3 BESIDE = BOAT_AT.add(-1.075832965861, -0.6135812728339, 0.119496062);

    private static final double PUSH_X = 0.05F;
    private static final double PUSH_Z = -0.119496062 / 1.075832965861 * 0.05F;

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void theLastPushCarriesIntoTheFirstRiddenTick(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            mount(f, BESIDE);
            Check offset = f.player.checkManager.getCheck(VehicleOffset.class);
            Check simulation = f.player.checkManager.getCheck(OffsetHandler.class);
            PredictionResult first =
                    f.rideTick(BOAT_AT.add(PUSH_X * 0.9F, -0.04, PUSH_Z * 0.9F), false);
            assertTrue(exact(first), describe(first));
            assertEquals(0, offset.violations);
            assertEquals(0, simulation.violations);
        }
    }

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void aFirstTickBeyondThePushFlags(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            mount(f, BESIDE);
            PredictionResult first =
                    f.rideTick(BOAT_AT.add(PUSH_X * 0.9F + 0.03, -0.04, PUSH_Z * 0.9F), false);
            assertTrue(first.hasFlag(VehicleOffset.class), describe(first));
        }
    }

    /** Out of the inflated box, or with its feet above the boat's, the player gives the boat no push. */
    @ParameterizedTest
    @CsvSource({"-1.3, -0.6", "-1.05, 0.1"})
    void aPlayerOutOfReachPushesNothing(double dx, double dy) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
                var ignored = observeOnly()) {
            mount(f, BOAT_AT.add(dx, dy, 0));
            PredictionResult first = f.rideTick(BOAT_AT.add(0.045, -0.04, 0), false);
            assertTrue(first.hasFlag(VehicleOffset.class), describe(first));
        }
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
                var ignored = observeOnly()) {
            mount(f, BOAT_AT.add(dx, dy, 0));
            PredictionResult first = f.rideTick(BOAT_AT.add(0, -0.04, 0), false);
            assertTrue(exact(first), describe(first));
        }
    }

    /** One tick beside a boat in the air at {@code beside}, then the mount and no key. */
    private static void mount(JavaTickFixture f, Vec3 beside) {
        f.player.setExperimentalChecks(true);
        for (var type : List.of(VehicleOffset.class, OffsetHandler.class)) {
            Check check = f.player.checkManager.getCheck(type);
            check.setEnabled(true);
            check.reload();
        }
        f.addEntity(BOAT, "minecraft:oak_boat", BOAT_AT);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.place(beside, Vec3.ZERO);
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.tick(beside, false);
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
        f.player.checkManager.getCheck(VehicleOffset.class).violations = 0;
        f.player.checkManager.getCheck(OffsetHandler.class).violations = 0;
    }
}
