package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.observeOnly;
import static ac.cult.cultac.network.JavaTickFixture.vec3d;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.crash.CrashF;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundTeleportEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A teleport_entity for the vehicle its rider steers. ClientPacketListener#handleTeleportEntity starts the vehicle's
 * interpolation path, and ServerboundMoveVehiclePacket#fromEntity reports the path's target while it runs, so the next
 * move already stands at the target.
 */
class VehicleTeleportUnderRiderTest {
    private static final int VEHICLE = 100;
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 TARGET = START.add(0, 0, 4);
    private static final double SPEED = 0.225F;
    private static final double FAR = 70;
    /** What a rider's own travel leaves of the forward key: Player#getFlyingSpeed times the input, then air friction. */
    private static final double RIDER_STEP = 0.02F * 0.98F * 0.91F;

    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, horse",
        "V26_2, V_26_2, horse",
        "V26_3, V_26_3, horse",
        "V26_4, V_26_4, horse",
        "V1_21_11, V_1_21_11, oak_boat",
        "V26_2, V_26_2, oak_boat",
        "V26_3, V_26_3, oak_boat",
        "V26_4, V_26_4, oak_boat"
    })
    void theNextMovesStandAtTheTarget(ProtocolVersion protocol, ClientVersion version, String type) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            Check offset = mounted(f, type);
            teleport(f, TARGET);
            for (int tick = 0; tick < 6; tick++) {
                // The teleport leaves a zero delta movement: a horse's first travel meets no floor, and
                // AbstractBoat#floatBoat adds a boat's gravity before its move.
                PredictionResult result = f.rideTick(TARGET, tick > 0 || !type.equals("horse"));
                assertClean(result, offset, tick);
            }
        }
    }

    /** Up to 64 blocks the client interpolates, and its first move after the packet names the whole way. */
    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, horse",
        "V26_4, V_26_3, horse",
        "V1_21_11, V_1_21_11, oak_boat",
        "V26_4, V_26_3, oak_boat"
    })
    void aFarTargetWithinThePathsReachIsNoCrashMove(ProtocolVersion protocol, ClientVersion version, String type)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            Check offset = mounted(f, type);
            Vec3 far = START.add(30, 0, 50);
            for (int x = -1; x <= 1; x++) {
                for (int z = -1; z <= 1; z++) {
                    int blockX = (int) far.x + x, blockZ = (int) far.z + z;
                    f.player.compensatedWorld.ensureValidationChunkLoaded(blockX >> 4, blockZ >> 4);
                    f.player.compensatedWorld.updateBlock(
                            new BlockPos(blockX, FLOOR_Y - 1, blockZ), BlockIds.STONE.defaultState());
                }
            }
            teleport(f, far);
            for (int tick = 0; tick < 6; tick++) {
                assertClean(f.rideTick(far, tick > 2), offset, tick);
            }
            assertEquals(0, f.player.checkManager.getCheck(CrashF.class).violations);
        }
    }

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_4, V_26_3"})
    void aFarMovePastTheTargetIsACrashMove(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            mounted(f, "oak_boat");
            teleport(f, START.add(30, 0, 50));
            Vec3 past = START.add(30, 0, 50.05);
            var rot = new ServerboundMovePlayer(0, 0, 0, 0, 0, true, false, false, true);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
            f.moveVehicle(past, 0, 0, true);
            assertTrue(f.player.checkManager.getCheck(CrashF.class).violations > 0);
        }
    }

    /** With forward held, each move holds the travels up to the last, and the one after the last step its own too. */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2"})
    void aSteeredHorseCarriesItsTravelIntoThePath(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            Check offset = mounted(f, "horse");
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
            f.rideTick(START, true);
            teleport(f, TARGET);
            double carried = 0;
            double z = TARGET.z;
            double hidden = 0;
            for (int tick = 0; tick < 6; tick++) {
                boolean grounded = tick != 1;
                double travel = carried + 0.98F * SPEED * (grounded ? 1 : 0.1F);
                carried = travel * (grounded ? 0.6F * 0.91F : 0.91F);
                z += hidden;
                hidden = tick < 2 ? travel : 0;
                if (tick >= 2) z += travel;
                PredictionResult result = f.rideTick(new Vec3(TARGET.x, FLOOR_Y, z), tick > 0);
                assertClean(result, offset, tick);
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11, horse", "V26_4, V_26_4, horse", "V1_21_11, V_1_21_11, oak_boat"})
    void aMovePastTheTargetFlags(ProtocolVersion protocol, ClientVersion version, String type) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            mounted(f, type);
            teleport(f, TARGET);
            PredictionResult result = f.rideTick(TARGET.add(0, 0, 0.05), false);
            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
        }
    }

    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11, horse", "V26_4, V_26_4, horse", "V1_21_11, V_1_21_11, oak_boat"})
    void aMovePastTheTargetAfterThePathFlags(ProtocolVersion protocol, ClientVersion version, String type)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            mounted(f, type);
            teleport(f, TARGET);
            for (int tick = 0; tick < 4; tick++) f.rideTick(TARGET, tick > 0);
            PredictionResult result = f.rideTick(TARGET.add(0, 0, 0.05), true);
            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
        }
    }

    private static void assertClean(PredictionResult result, Check offset, int tick) {
        String report = "tick " + tick + " " + describe(result) + " target " + result.getTarget() + " closest "
                + result.getAcceptedClosestToTarget();
        assertTrue(!result.hasEffectiveFlags() && !result.isExempt(), report);
        assertEquals(0, offset.violations, report);
    }

    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, horse",
        "V26_2, V_26_2, horse",
        "V26_3, V_26_3, horse",
        "V1_21_11, V_1_21_11, oak_boat",
        "V26_3, V_26_3, oak_boat"
    })
    void theSameMoveWithoutATeleportFlags(ProtocolVersion protocol, ClientVersion version, String type)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            mounted(f, type);
            PredictionResult result = f.rideTick(TARGET, true);
            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
        }
    }

    /** One teleport takes the vehicle to its target once: during the path and after it a second hop flags. */
    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, horse, 1",
        "V1_21_11, V_1_21_11, horse, 4",
        "V26_3, V_26_3, horse, 1",
        "V26_3, V_26_3, horse, 4",
        "V1_21_11, V_1_21_11, oak_boat, 1",
        "V26_3, V_26_3, oak_boat, 4"
    })
    void aSecondHopFlags(ProtocolVersion protocol, ClientVersion version, String type, int ticks) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            mounted(f, type);
            teleport(f, TARGET);
            for (int tick = 0; tick < ticks; tick++) f.rideTick(TARGET, tick > 0);
            PredictionResult result = f.rideTick(TARGET.add(0, 0, 4), true);
            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
        }
    }

    /** Back at the place it left, and at the target again: the path is spent. */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11, horse", "V26_3, V_26_3, oak_boat"})
    void theTargetIsTakenOnlyOnce(ProtocolVersion protocol, ClientVersion version, String type) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            mounted(f, type);
            teleport(f, TARGET);
            for (int tick = 0; tick < 4; tick++) f.rideTick(TARGET, tick > 0);
            assertTrue(f.rideTick(START, true).hasFlag(VehicleOffset.class));
            PredictionResult result = f.rideTick(TARGET, true);
            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
        }
    }

    /**
     * Entity#sendTeleportTransitionToRidingPlayers passes the relative flags on to the rider, whose client adds them to
     * where the vehicle is by then. The horse walked on after the packet was sent.
     */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3"})
    void aRelativeTeleportStartsWhereTheClientHandlesIt(ProtocolVersion protocol, ClientVersion version)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            Check offset = mounted(f, "horse");
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
            f.rideTick(START, true);
            send(f, new Vec3(0, 0, 4), Set.of(Relative.X, Relative.Y, Relative.Z));
            f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
            double walked = START.z + 0.98F * SPEED;
            assertClean(f.rideTick(new Vec3(START.x, FLOOR_Y, walked), true), offset, -1);
            f.pongThrough(f.player.lastTransactionSent.get());
            PredictionResult result = f.rideTick(new Vec3(START.x, FLOOR_Y, walked + 4), false);
            assertClean(result, offset, 0);
            result = f.rideTick(new Vec3(START.x, FLOOR_Y, walked + 4), true);
            assertClean(result, offset, 1);
        }
    }

    /** The place an earlier teleport's answer found the horse at is no start for the next teleport. */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_4, V_26_4"})
    void aRelativeTeleportTakesNoOtherAnswersStart(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            Check offset = mounted(f, "horse");
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
            f.rideTick(START, true);
            f.player.packetEntityReplication.teleportAnswered(
                    f.player.compensatedEntities.getEntity(VEHICLE), f.player.lastTransactionSent.get());
            send(f, new Vec3(0, 0, 4), Set.of(Relative.X, Relative.Y, Relative.Z));
            f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
            double walked = START.z + 0.98F * SPEED;
            assertClean(f.rideTick(new Vec3(START.x, FLOOR_Y, walked), true), offset, -1);
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < 2; tick++) {
                assertClean(f.rideTick(new Vec3(START.x, FLOOR_Y, walked + 4), tick > 0), offset, tick);
            }
        }
    }

    /**
     * PositionMoveRotation#of reads Entity#getKnownMovement, the rider's own deltaMovement, for a relative delta: the
     * boat at rest starts its fall with the gravity of its rider's last ride tick.
     */
    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, true",
        "V26_2, V_26_2, true",
        "V26_4, V_26_4, true",
        "V1_21_11, V_1_21_11, false",
        "V26_4, V_26_4, false"
    })
    void aRelativeDeltaStartsFromTheRidersOwn(ProtocolVersion protocol, ClientVersion version, boolean relative)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            Check offset = mounted(f, "oak_boat");
            Vec3 air = TARGET.add(0, 6, 0);
            send(f, air, relative ? Set.of(Relative.DELTA_X, Relative.DELTA_Y, Relative.DELTA_Z) : Set.of());
            f.pongThrough(f.player.lastTransactionSent.get());
            double velocity = relative ? 0.98F * -0.08 : 0;
            double hidden = 0;
            double y = air.y;
            for (int tick = 0; tick < 6; tick++) {
                velocity -= 0.04;
                y += hidden;
                hidden = tick < 2 ? velocity : 0;
                if (tick >= 2) y += velocity;
                assertClean(f.rideTick(new Vec3(air.x, y, air.z), false), offset, tick);
            }
        }
    }

    /**
     * The client answers a teleport past 64 blocks from its handler, before the ping behind it: the answer already
     * holds the relative position once.
     */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_4, V_26_3", "V26_4, V_26_4"})
    void aFarRelativeTeleportMovesTheVehicleOnce(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            Check offset = mounted(f, "oak_boat");
            Vec3 far = START.add(0, 0, FAR);
            sendFar(f, far, new Vec3(0, 0, FAR), 0, Set.of(Relative.X, Relative.Y, Relative.Z));
            for (int tick = 0; tick < 4; tick++) assertClean(f.rideTick(far, true), offset, tick);
        }
    }

    /** PositionMoveRotation#calculateAbsolute turns the rider's own deltaMovement by the yaw the teleport turns it. */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11, true", "V26_4, V_26_4, true", "V1_21_11, V_1_21_11, false", "V26_4, V_26_4, false"})
    void aFarTeleportTurnsTheRidersDelta(ProtocolVersion protocol, ClientVersion version, boolean turned)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            Check offset = mounted(f, "oak_boat");
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
            assertClean(f.rideTick(START, true), offset, -1);
            Vec3 far = START.add(0, 0, FAR);
            var relatives =
                    EnumSet.of(Relative.DELTA_X, Relative.DELTA_Y, Relative.DELTA_Z, Relative.ROTATE_DELTA);
            sendFar(f, far, far, 90, relatives);
            f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
            double carried = RIDER_STEP * 0.6F;
            Vec3 start = turned ? new Vec3(-carried, 0, 0) : new Vec3(0, 0, carried);
            PredictionResult result = drive(f, far.add(start).add(thrust(90, 0.04F)), 90);
            if (turned) assertClean(result, offset, 0);
            else assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
        }
    }

    /** The horse at rest takes the forward key its rider's last ride tick turned into deltaMovement. */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_4, V_26_4"})
    void aHorseAtRestTakesItsRidersStep(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            Check offset = mounted(f, "horse");
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
            assertClean(f.rideTick(START, true), offset, -1);
            Vec3 far = START.add(0, 0, FAR);
            sendFar(f, far, far, 0, Set.of(Relative.DELTA_X, Relative.DELTA_Y, Relative.DELTA_Z));
            f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
            assertClean(f.rideTick(far.add(0, 0, RIDER_STEP + 0.98F * SPEED), true), offset, 0);
        }
    }

    /** An absolute delta replaces the rider's own. */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_4, V_26_4"})
    void theRidersFallAfterAnAbsoluteDeltaFlags(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            mounted(f, "oak_boat");
            Vec3 air = TARGET.add(0, 6, 0);
            teleport(f, air);
            f.rideTick(air, false);
            PredictionResult result = f.rideTick(air.add(0, 0.98F * -0.08 - 0.04, 0), false);
            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
        }
    }

    /**
     * TeleportCommand#getRelatives makes the rotation of a plain "/tp vehicle x y z" relative, and the client adds it to
     * the yaw the boat has when it handles the packet. The boat turned left while the packet was in flight.
     */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2", "V26_3, V_26_3", "V26_4, V_26_4"})
    void aBoatKeepsTheYawItTurnedToWhileTheTeleportWasInFlight(ProtocolVersion protocol, ClientVersion version)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            Check offset = mounted(f, "oak_boat");
            float yaw = turnInFlight(f, offset);
            Vec3 at = TARGET;
            Vec3 velocity = Vec3.ZERO;
            for (int tick = 0; tick < 4; tick++) {
                velocity = velocity.multiply(0.6F, 0, 0.6F).add(thrust(yaw, 0.04F));
                at = at.add(velocity);
                assertClean(drive(f, at, yaw), offset, tick);
            }
        }
    }

    /** The yaw the boat had when the packet was sent is not the one it thrusts along. */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_3, V_26_3"})
    void thrustAlongTheYawBeforeTheTurnFlags(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = observeOnly()) {
            turnInFlight(f, mounted(f, "oak_boat"));
            PredictionResult result = drive(f, TARGET.add(thrust(0, 0.04F)), 0);
            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
        }
    }

    /**
     * Turns the boat left between the send of a teleport to {@link #TARGET} with relative rotation and its handling,
     * rides out the path and presses forward. Returns the boat's yaw.
     */
    private static float turnInFlight(JavaTickFixture f, Check offset) {
        send(f, TARGET, Set.of(Relative.Y_ROT, Relative.X_ROT));
        Vec3 at = START;
        Vec3 velocity = Vec3.ZERO;
        float yaw = 0;
        float turn = 0;
        // AbstractBoat#controlBoat reads the keys LocalPlayer#rideTick set in the previous tick.
        boolean left = false;
        for (int tick = 0; tick < 40; tick++) {
            f.input(new ServerboundPlayerInput(false, false, tick < 10, false, false, false, false));
            turn *= 0.6F;
            if (left) turn--;
            yaw += turn;
            velocity = velocity.multiply(0.6F, 0, 0.6F).add(left ? thrust(yaw, 0.005F) : Vec3.ZERO);
            at = at.add(velocity);
            assertClean(drive(f, at, yaw), offset, -40 + tick);
            left = tick < 10;
        }
        assertTrue(yaw < -15, "turned to " + yaw);
        f.pongThrough(f.player.lastTransactionSent.get());
        for (int tick = 0; tick < 6; tick++) assertClean(drive(f, TARGET, yaw), offset, tick);
        f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
        assertClean(drive(f, TARGET, yaw), offset, 6);
        return yaw;
    }

    private static Vec3 thrust(float yaw, float force) {
        double radians = Math.toRadians(yaw);
        return new Vec3(-Math.sin(radians) * force, 0, Math.cos(radians) * force);
    }

    /** A ride tick whose rider looks along the boat and whose move reports {@code yaw}. */
    private static PredictionResult drive(JavaTickFixture f, Vec3 to, float yaw) {
        f.player.xRot = yaw;
        return f.rideTick(to, true);
    }

    /**
     * ClientPacketListener#handleMoveEntity sets the onGround of a horse its rider does not control, and leaves that of
     * one the client moves itself.
     */
    @Test
    void aServerMoveSetsTheGroundOfAHorseItsRiderDoesNotControl() throws Exception {
        try (var f = new JavaTickFixture()) {
            mounted(f, "horse");
            var vehicles = f.player.compensatedEntities.vehicles;
            var horse = (PacketEntityHorse) f.player.compensatedEntities.getEntity(VEHICLE);
            vehicles.onTickMoveGround(horse, false);
            turn(f, true);
            assertTrue(vehicles.clientHoldsAirborne(horse));
            horse.hasSaddle = false;
            turn(f, true);
            assertFalse(vehicles.clientHoldsAirborne(horse));
            turn(f, false);
            assertTrue(vehicles.clientHoldsAirborne(horse));
        }
    }

    private static void turn(JavaTickFixture f, boolean onGround) {
        var packet = new ClientboundMoveEntity(VEHICLE, EntityDelta.ZERO, 0F, 0F, onGround, false, true);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, packet, false);
        f.player.packetEntityReplication.onMoveEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.sendTrailingTransaction());
    }

    /** The player on a saddled horse or a boat at rest on the floor, two ride ticks after the client seated it. */
    private static Check mounted(JavaTickFixture f, String type) {
        f.player.platformPlayer = MountDuringLinearInterpolationTest.inWorld();
        f.player.setExperimentalChecks(true);
        Check offset = f.player.checkManager.getCheck(VehicleOffset.class);
        offset.setEnabled(true);
        offset.reload();
        f.place(START, Vec3.ZERO);
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.addEntity(VEHICLE, "minecraft:" + type, START);
        f.pongThrough(f.player.lastTransactionSent.get());
        if (f.player.compensatedEntities.getEntity(VEHICLE) instanceof PacketEntityHorse horse) {
            horse.hasSaddle = true;
            horse.isTame = true;
            horse.movementSpeedAttribute = (float) SPEED;
        }
        f.setPassengers(VEHICLE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        for (int tick = 0; tick < 12; tick++) f.rideTick(START, tick > 0 || !type.equals("horse"));
        offset.violations = 0;
        return offset;
    }

    private static void teleport(JavaTickFixture f, Vec3 to) {
        send(f, to, Set.of());
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** A teleport onto a floor at {@code target}, past the interpolation reach, and the client's answer ahead of its ping. */
    private static void sendFar(JavaTickFixture f, Vec3 target, Vec3 sent, float yaw, Set<Relative> relatives) {
        f.player.compensatedWorld.ensureValidationChunkLoaded((int) target.x >> 4, (int) target.z >> 4);
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                BlockPos floor = BlockPos.containing(target.x + x, FLOOR_Y - 1, target.z + z);
                f.player.compensatedWorld.updateBlock(floor, BlockIds.STONE.defaultState());
            }
        }
        int before = f.player.lastTransactionSent.get();
        send(f, sent, yaw, relatives);
        f.pongThrough(before);
        f.moveVehicle(target, yaw, 0, true);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void send(JavaTickFixture f, Vec3 to, Set<Relative> relatives) {
        send(f, to, 0F, relatives);
    }

    private static void send(JavaTickFixture f, Vec3 to, float yaw, Set<Relative> relatives) {
        var packet = new ClientboundTeleportEntity(VEHICLE, vec3d(to), new Vec3d(0, 0, 0), yaw, 0F, relatives, true);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.TELEPORT_ENTITY, packet, false);
        f.player.packetEntityReplication.onTeleportEntity(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }
}
