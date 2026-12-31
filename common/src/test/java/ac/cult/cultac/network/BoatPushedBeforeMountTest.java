package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static ac.cult.cultac.network.JavaTickFixture.vec3d;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.prediction.OffsetHandler;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerPosition;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;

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

    /**
     * The seat's player_position zeroes the player's own delta movement in the tick that handles the mount; the boat
     * keeps its push.
     */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void aTeleportToTheSeatLeavesTheBoatItsPush(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            place(f, BESIDE);
            Vec3 seat = BOAT_AT.add(0, -0.4125, 0);
            var teleport = new ClientboundPlayerPosition(
                    5, vec3d(seat), new Vec3d(0, 0, 0), 0, 0, Set.of(Relative.Y_ROT, Relative.X_ROT));
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.PLAYER_POSITION, teleport, false);
            new PacketServerTeleport().onPlayerPosition(event, f.player, teleport);
            event.getTasksAfterSend().forEach(Runnable::run);
            int trailing = f.player.lastTransactionSent.get();
            f.setPassengers(BOAT, List.of(f.player.entityID));
            f.tick(BESIDE, false);
            f.pongThrough(trailing - 1);
            f.acceptTeleport(5);
            var posRot = new ServerboundMovePlayer(seat.x, seat.y, seat.z, 0F, 0F, false, false, true, true);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, posRot), f.player, posRot);
            f.pongThrough(f.player.lastTransactionSent.get());
            assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
            PredictionResult first =
                    f.rideTick(BOAT_AT.add(PUSH_X * 0.9F, -0.04, PUSH_Z * 0.9F), false);
            assertTrue(exact(first), describe(first));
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

    /** The delta movement AbstractBoat#tick leaves holds nothing of what the boat's last reports carried. */
    @ParameterizedTest
    @CsvSource({"-1.075832965861, -0.6135812728339", "-1.3, -0.6"})
    void theBoatsOwnTickLeavesNothingOfItsReportedMotion(double dx, double dy) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            place(f, BOAT_AT.add(dx, dy, 0));
            var boat = f.player.compensatedEntities.getEntity(BOAT);
            boat.deltaMovement = new Vec3(0.25, 0.0, 0.0);
            boat.reportedDeltaMovement = new Vec3(0.2, 0.0, 0.0);
            f.player.compensatedEntities.vehicles.tickUncontrolledBoat(boat);
            assertEquals(Vec3.ZERO, boat.reportedDeltaMovement);
        }
    }

    /** The boat tick was read from 1.21.1. */
    @Test
    void theBoatOfAnOlderClientKeepsItsMotion() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", ClientVersion.V_1_20_5);
            place(f, BESIDE);
            var boat = f.player.compensatedEntities.getEntity(BOAT);
            Vec3 motion = new Vec3(0.25, 0.0, 0.0);
            boat.deltaMovement = motion;
            f.player.compensatedEntities.vehicles.tickUncontrolledBoat(boat);
            assertEquals(motion, boat.deltaMovement);
        }
    }

    /** One tick beside a boat in the air at {@code beside}, then the mount and no key. */
    private static void mount(JavaTickFixture f, Vec3 beside) {
        place(f, beside);
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.tick(beside, false);
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
        f.player.checkManager.getCheck(VehicleOffset.class).violations = 0;
        f.player.checkManager.getCheck(OffsetHandler.class).violations = 0;
    }

    /** The boat in the air and the player at {@code beside}, with both checks on. */
    private static void place(JavaTickFixture f, Vec3 beside) {
        f.player.setExperimentalChecks(true);
        for (var type : List.of(VehicleOffset.class, OffsetHandler.class)) {
            Check check = f.player.checkManager.getCheck(type);
            check.setEnabled(true);
            check.reload();
        }
        f.addEntity(BOAT, "minecraft:oak_boat", BOAT_AT);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.place(beside, Vec3.ZERO);
    }
}
