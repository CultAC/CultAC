package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.vec3d;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.utils.enums.BoatEntityStatus;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The driver of a floating boat gets out and the player behind it takes over, while its client still moves the boat
 * along the server's last sync. Until that path ends, ServerboundMoveVehiclePacket#fromEntity reports the path's
 * target beside the onGround of the boat's own Entity#move. AbstractBoat#floatBoat's distance is under 1.0E-7, and
 * Shapes#collide returns 0 for it once Entity#collide gathers the player who got out, so the boat is on the ground.
 */
class SecondRiderTakesBoatTest {
    private static final int BOAT = 100;
    private static final int DRIVER = 101;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    /** AbstractBoat#getWaterLevelAbove's surface for a source block at y 62, less the boat's float height. */
    private static final double REST_Y = (double) (62 + 8.0F / 9.0F) - 0.365625;
    /** So little above it that floatBoat's distance stays between -1.0E-7 and 0. */
    private static final double LEFT_Y = REST_Y + 1.0E-12;

    private static final double DRIVEN_Y = REST_Y + 1.0E-11;
    private static final double AIR_Y = 70.0;

    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, 0",
        "V1_21_11, V_1_21_11, 1",
        "V26_2, V_26_2, 0",
        "V26_2, V_26_2, 1",
        "V26_3, V_26_3, 0",
        "V26_3, V_26_3, 1"
    })
    void aBoatBesideTheDriverWhoGotOutIsOnTheGround(ProtocolVersion protocol, ClientVersion version, int ticksAfterSync)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            Vec3 end = takeOver(f, DRIVEN_Y, LEFT_Y, ticksAfterSync, true);
            for (int tick = 0; tick < 5; tick++) {
                PredictionResult result = f.rideTick(end, true);
                assertTrue(result.getFlags().isEmpty(), "tick " + tick + " " + describe(result));
                assertEquals(0.0, groundViolations(f), "tick " + tick);
            }
        }
    }

    /** While the path still has the boat below its resting height, floatBoat lifts it: a stop that is no ground. */
    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, 0",
        "V1_21_11, V_1_21_11, 1",
        "V26_2, V_26_2, 0",
        "V26_2, V_26_2, 1",
        "V26_3, V_26_3, 0",
        "V26_3, V_26_3, 1"
    })
    void aBoatStillRisingAlongItsPathIsNotOnTheGround(ProtocolVersion protocol, ClientVersion version, int ticksAfterSync)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            Vec3 end = takeOver(f, REST_Y - 1.0E-6, REST_Y + 1.0E-7, ticksAfterSync, true);
            // Only the last of the path's three steps puts the boat above its resting height.
            for (int tick = ticksAfterSync; tick < 2; tick++) {
                PredictionResult result = f.rideTick(end, false);
                assertTrue(result.getFlags().isEmpty(), describe(result));
                assertEquals(0.0, groundViolations(f));
            }
            for (int tick = 0; tick < 3; tick++) {
                f.rideTick(end, true);
                assertEquals(0.0, groundViolations(f), "tick " + tick);
            }
        }
    }

    /** The path's second step takes the boat past its resting height, so floatBoat sinks it from there on. */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void aBoatPastItsRestingHeightBeforeItsPathEndsIsOnTheGround(ProtocolVersion protocol, ClientVersion version)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            Vec3 end = takeOver(f, REST_Y - 1.0E-6, REST_Y + 6.0E-7, 0, true);
            for (int tick = 0; tick < 5; tick++) {
                f.rideTick(end, tick > 0);
                assertEquals(0.0, groundViolations(f), "tick " + tick);
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void aFloatingBoatWithNothingNearItIsNotOnTheGround(ProtocolVersion protocol, ClientVersion version)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            Vec3 end = takeOver(f, DRIVEN_Y, LEFT_Y, 1, false);
            f.rideTick(end, true);
            assertTrue(groundViolations(f) > 0.0);
        }
    }

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void aFallingBoatBesideTheDriverWhoGotOutIsNotOnTheGround(ProtocolVersion protocol, ClientVersion version)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            Vec3 end = takeOver(f, AIR_Y, AIR_Y, 1, true);
            f.rideTick(end, true);
            assertTrue(groundViolations(f) > 0.0);
        }
    }

    /** The place the boat is left at, once the client has handled the packets that seat the player first. */
    private static Vec3 takeOver(
            JavaTickFixture f, double drivenY, double leftY, int ticksAfterSync, boolean driverStays) {
        f.player.checkManager.getCheck(VehicleGround.class).setEnabled(true);
        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, 61, z), BlockIds.STONE.defaultState());
                f.player.compensatedWorld.updateBlock(new BlockPos(x, 62, z), BlockIds.WATER.defaultState());
                for (int y = 63; y <= 66; y++) {
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), BlockIds.AIR.defaultState());
                }
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        Vec3 start = new Vec3(-0.5, drivenY, 0.5);
        f.place(start.add(0, 1, 0), Vec3.ZERO);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, start, 0, 0, 0);
        f.player.compensatedEntities.addEntity(DRIVER, EntityTypeIds.PLAYER, start, 0, 0, 0);
        f.player.compensatedEntities.getEntity(BOAT).boatStatus =
                drivenY == AIR_Y ? BoatEntityStatus.IN_AIR : BoatEntityStatus.IN_WATER;
        f.setPassengers(BOAT, List.of(DRIVER, f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.input(NONE);
        for (int tick = 0; tick < 9; tick++) f.rideTick();

        Vec3 end = new Vec3(0.5, leftY, 0.5);
        sync(f, BOAT, end);
        f.pongThrough(f.player.lastTransactionSent.get());
        for (int tick = 0; tick < ticksAfterSync; tick++) f.rideTick();

        sync(f, DRIVER, end.add(0, 0.5625, 0));
        if (!driverStays) f.player.compensatedEntities.removeEntity(DRIVER);
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.serverMoveVehicle(end, 0, 0);
        int passengers = f.player.lastTransactionSent.get() - 1;
        stop(f);
        f.pongThrough(passengers);
        f.moveVehicle(end, 0, 0, false);
        f.pongThrough(f.player.lastTransactionSent.get());
        return end;
    }

    private static double groundViolations(JavaTickFixture f) {
        return f.player.checkManager.getCheck(VehicleGround.class).violations;
    }

    private static void sync(JavaTickFixture f, int entity, Vec3 to) {
        var packet = new ClientboundEntityPositionSync(entity, new PositionPath.Linear(vec3d(to)), 0F, 0F, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    private static void stop(JavaTickFixture f) {
        var packet = new ClientboundEntityMotion(BOAT, vec3d(Vec3.ZERO));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_MOTION, packet, false);
        f.player.checkManager.getKnockbackHandler().handleEntityVelocity(event, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
    }
}
