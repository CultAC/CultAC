package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.runner.SimulationProcessor;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPaddleBoat;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHappyGhast;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.PassengerRideTick;
import java.lang.reflect.Field;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * From 1.21.11, Mth#sin and Mth#cos index their table by {@code (long) (x * 10430.378350470453)}, which at
 * {@link #YAW} lands one entry past the float-scaled index older clients use. Entity#getInputVector and
 * AbstractBoat#controlBoat rotate by that table.
 */
class ModernSinTableRideTest {
    static final float YAW = 1206.134033203125F;
    private static final float[] MTH_SIN = new float[65536];

    static {
        for (int i = 0; i < MTH_SIN.length; i++) MTH_SIN[i] = (float) Math.sin(i / 10430.378350470453D);
    }

    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final int VEHICLE = 100;
    private static final Vec3 REST = new Vec3(0.5, FLOOR_Y, 0.5);

    /** Mth#sin of a 1.21.11 client. */
    static float sin(double radians) {
        return MTH_SIN[(int) ((long) (radians * 10430.378350470453D) & 65535L)];
    }

    /** Mth#cos of a 1.21.11 client. */
    static float cos(double radians) {
        return MTH_SIN[(int) ((long) (radians * 10430.378350470453D + 16384.0D) & 65535L)];
    }

    static float radians(float degrees) {
        return degrees * (float) (Math.PI / 180.0);
    }

    @Test
    void theYawIndexesTheTablesApart() {
        float radians = radians(YAW);
        assertNotEquals((int) (radians * 10430.378F) & 65535, (int) ((long) (radians * 10430.378350470453D) & 65535L));
    }

    /** LivingEntity#travel moves a passenger by its own input, rotated by its yaw, before Entity#positionRider. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aPassengerWalksAlongTheClientsTable(boolean sprinting) throws Exception {
        try (var f = fixture()) {
            Vec3 standing = new Vec3(REST.x, FLOOR_Y, REST.z);
            f.place(standing, Vec3.ZERO);
            f.tick(standing, true);
            f.player.compensatedEntities.addEntity(VEHICLE, EntityTypeIds.ARMOR_STAND, REST, 0, 0, 0);
            f.setPassengers(VEHICLE, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
            f.player.xRot = f.player.lastTickXRot = YAW;
            f.player.isSprinting = sprinting;
            f.input(FORWARD);
            f.rideTick();

            SimulationProcessor runner = f.player.checkManager.getSimulationProcessor();
            runner.recordRideTick();
            List<Vec3> velocities = rideTick(runner).velocities();
            assertFalse(velocities.isEmpty());
            float radians = radians(YAW);
            int travelled = 0;
            for (Vec3 velocity : velocities) {
                // Entity#move's collision can zero an axis; the travel itself leaves both.
                if (velocity.x == 0.0D || velocity.z == 0.0D) continue;
                travelled++;
                double horizontal = Math.hypot(velocity.x, velocity.z);
                // Forward input moves along (-sin, cos), so nothing remains along (cos, sin).
                double across = velocity.x * cos(radians) + velocity.z * sin(radians);
                assertEquals(0.0D, across / horizontal, 1.0E-12, velocity.toString());
            }
            assertTrue(travelled > 0, velocities.toString());
        }
    }

    /** HappyGhast#travel reaches Entity#moveRelative with the ridden input. */
    @Test
    void aRiddenHappyGhastTravelsAlongTheClientsTable() throws Exception {
        try (var f = fixture()) {
            var ghast = new PacketEntityHappyGhast(f.player, VEHICLE, EntityTypeIds.HAPPY_GHAST, 0, 0, 0, YAW);
            Vec3 input = new Vec3(0.2D, 0.1D, 0.9D);
            Vec3 scaled = input.scale(ghast.flyingSpeedAttribute * 5.0F / 3.0F);
            float radians = radians(YAW);
            float sin = sin(radians);
            float cos = cos(radians);
            Vec3 vanilla = new Vec3(
                    scaled.x * cos - scaled.z * sin, scaled.y, scaled.z * cos + scaled.x * sin);

            Vec3 travel = ghast.getTravelInputVector(f.player, input, YAW);
            assertEquals(vanilla.x, travel.x, 0.0D);
            assertEquals(vanilla.y, travel.y, 0.0D);
            assertEquals(vanilla.z, travel.z, 0.0D);
        }
    }

    /** AbstractBoat#controlBoat adds the forward thrust along the boat's yaw after AbstractBoat#floatBoat. */
    @Test
    void aBoatPaddlesAlongTheClientsTable() throws Exception {
        try (var f = fixture()) {
            f.place(REST.add(1.5, 0, 1.5), Vec3.ZERO);
            f.player.compensatedEntities.addEntity(VEHICLE, EntityTypeIds.OAK_BOAT, REST, YAW, 0, 0);
            f.setPassengers(VEHICLE, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.input(NONE);
            for (int tick = 0; tick < 8; tick++) boatTick(f, false, REST);
            f.input(FORWARD);
            boatTick(f, false, REST);

            float radians = radians(YAW);
            Vec3 thrust = new Vec3(sin(-radians) * 0.04F, 0.0D, cos(radians) * 0.04F);
            PredictionResult paddled = boatTick(f, true, REST.add(thrust));
            double offset = paddled.getTarget().subtract(paddled.getAcceptedClosestToTarget()).length();
            assertEquals(0.0D, offset, 1.0E-12, JavaTickFixture.describe(paddled));
            assertTrue(paddled.getFlags().isEmpty(), JavaTickFixture.describe(paddled));
        }
    }

    /** AbstractBoat#tick sends its paddles, then LocalPlayer#sendPosition the passenger's Rot and the boat's move. */
    private static PredictionResult boatTick(JavaTickFixture f, boolean paddling, Vec3 to) {
        var paddle = new ServerboundPaddleBoat(paddling, paddling);
        CheckManagerListener.receiveGeneric(f.event(ServerboundPackets.PADDLE_BOAT, paddle), f.player);
        var rot = new ServerboundMovePlayer(0, 0, 0, YAW, 0, false, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        f.moveVehicle(to, YAW, 0, true);
        f.tickEnd();
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }

    private static JavaTickFixture fixture() throws Exception {
        return new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
    }

    private static PassengerRideTick rideTick(SimulationProcessor runner) throws ReflectiveOperationException {
        Field field = SimulationProcessor.class.getDeclaredField("passengerRideTick");
        field.setAccessible(true);
        return (PassengerRideTick) field.get(runner);
    }
}
