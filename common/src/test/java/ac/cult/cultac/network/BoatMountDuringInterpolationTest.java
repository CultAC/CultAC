package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.vec3d;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.prediction.OffsetHandler;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerPosition;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.enums.BoatEntityStatus;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;

/**
 * The server seats a 1.21.11 rider on a boat still settling into a source block's 8/9 surface: the
 * entity_position_sync that lowers it comes in the frame of the set_passengers. AbstractBoat#tick
 * takes one InterpolationHandler#interpolate step before floatBoat, also once the rider controls the boat, and
 * ServerboundMoveVehiclePacket#fromEntity reports the interpolation target while the step runs.
 */
class BoatMountDuringInterpolationTest {
    private static final int BOAT = 100;
    private static final int DRIVER = 101;
    /** Whether the client answers the move_vehicle sent with the driver's leave. */
    private boolean answersResync;
    private static final int WATER_Y = FLOOR_Y - 2;
    private static final float YAW = -26.68219F;
    /** Where the boat's last synced position left it before the mount. */
    private static final Vec3 SETTLING = new Vec3(0.0067505540659, 62.52408218716101, 0.120986880287);
    /** The position the sync sent with the mount lowers the boat to: the interpolation target its moves report. */
    private static final Vec3 TARGET = new Vec3(SETTLING.x, 62.45629065738505, SETTLING.z);
    /** AbstractBoat#getStatus reads a source block's surface as its block y plus 8/9F, summed in float. */
    private static final double WATER_LEVEL = (double) ((float) WATER_Y + 8 / 9.0F);

    private static final double BOAT_HEIGHT = 0.5625F;
    private static final double SEAT_DROP = 0.4125;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput LEFT =
            new ServerboundPlayerInput(false, false, true, false, false, false, false);
    /** The yaw the sync sent with the mount turns the boat to, away from the yaw it had. */
    private static final float SYNC_YAW = YAW + 41.5F;

    @Test
    void theMountTickReportsTheTargetOfTheSyncItIsFollowing() throws Exception {
        try (var f = inWater()) {
            Check offset = enabled(f, VehicleOffset.class);
            Check simulation = enabled(f, OffsetHandler.class);
            PredictionResult result = mountAndReport(f, SETTLING, TARGET, false);

            assertEquals(0, offset.violations, describe(result));
            assertEquals(0, simulation.violations, describe(result));
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /**
     * Each later step carries the boat's floatBoat travel into the target; the last one lands on it, and the report
     * after it is where the boat floats to from there.
     */
    @Test
    void theTicksAfterTheMountFollowTheCarriedTarget() throws Exception {
        try (var f = inWater()) {
            Check offset = enabled(f, VehicleOffset.class);
            Check simulation = enabled(f, OffsetHandler.class);
            mountAndReport(f, SETTLING, TARGET, false);
            double first = SETTLING.y + (TARGET.y - SETTLING.y) * (1.0 / 3);
            double firstDy = floatBoat(0.0, first);
            double carried = TARGET.y + firstDy;
            double second = first + firstDy + (carried - (first + firstDy)) * (1.0 / 2);
            double secondDy = floatBoat(firstDy, second);
            PredictionResult following = f.rideTick(new Vec3(TARGET.x, carried, TARGET.z), false);

            assertFalse(following.hasFlag(VehicleOffset.class), describe(following));
            assertFalse(following.hasFlag(OffsetHandler.class), describe(following));

            double landed = carried + secondDy;
            double thirdDy = floatBoat(secondDy, landed);
            PredictionResult ended = f.rideTick(new Vec3(TARGET.x, landed + thirdDy, TARGET.z), false);

            assertTrue(ended.getOffset() < 1.0E-5, describe(ended));
            assertEquals(0, offset.violations, describe(ended));
            assertEquals(0, simulation.violations, describe(ended));
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /**
     * A recorded mount of a boat placed in the air, while the sync that lowers it onto the water runs:
     * AbstractBoat#tick takes getStatus() before InterpolationHandler#interpolate moves the boat, so it falls on the
     * mount tick although the step ends in the water, and floatBoat lands it on the next.
     */
    @ParameterizedTest
    @CsvSource({"V1_21_11, V_1_21_11", "V26_2, V_26_2"})
    void aBoatMountedInTheAirFallsBeforeItLands(ProtocolVersion protocol, ClientVersion version) throws Exception {
        try (var f = inWater(protocol, version)) {
            Check offset = enabled(f, VehicleOffset.class);
            Check simulation = enabled(f, OffsetHandler.class);
            Vec3 falling = new Vec3(0.5, 62.96, 0.5);
            Vec3 target = new Vec3(0.5, 62.53724989232772, 0.5);
            float yaw = -71.120361328125F;
            PredictionResult mount =
                    mountAndReport(f, falling, BoatEntityStatus.IN_AIR, target, target, yaw, yaw, FORWARD, false);
            assertFalse(mount.hasFlag(VehicleOffset.class), describe(mount));

            // The recorded moves after the mount, from the boat's column.
            double[][] recorded = {
                {0.0, 62.49724989232772, 0.0},
                {0.10975900313917464, 62.407895585877576, 0.03752559401914368},
                {0.21232689749274414, 62.42509595415185, 0.07259261406147743},
                {0.3424859323936289, 62.44605107003692, 0.1170927913764217},
            };
            for (double[] move : recorded) {
                PredictionResult result = f.rideTick(new Vec3(0.5 + move[0], move[1], 0.5 + move[2]), false);
                assertFalse(result.hasFlag(VehicleOffset.class), describe(result));
                assertFalse(result.hasFlag(OffsetHandler.class), describe(result));
            }
            assertEquals(0, offset.violations);
            assertEquals(0, simulation.violations);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /** A report a quarter block off the carried target is not where the step or floatBoat can take the boat. */
    @ParameterizedTest
    @CsvSource({"0, 0.25, 0", "0.25, 0, 0"})
    void aReportOffTheCarriedTargetSetsBack(double dx, double dy, double dz) throws Exception {
        try (var f = inWater()) {
            enabled(f, VehicleOffset.class);
            mountAndReport(f, SETTLING, TARGET, false);
            double first = SETTLING.y + (TARGET.y - SETTLING.y) * (1.0 / 3);
            double carried = TARGET.y + floatBoat(0.0, first);
            PredictionResult result = f.rideTick(new Vec3(TARGET.x + dx, carried + dy, TARGET.z + dz), false);

            assertTrue(result.getOffset() > 0.2, describe(result));
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback(), describe(result));
        }
    }

    /**
     * A boat turned away from the sync's yaw and steered from the mount: each step lerps the yaw toward a target that
     * InterpolationHandler#interpolate turns by the boat's last controlBoat turn, and the move after the last step
     * reports the boat's own yaw.
     */
    @Test
    void aBoatSteeredDuringTheHandOverTurnsFromItsInterpolatedYaw() throws Exception {
        try (var f = inWater()) {
            Check offset = enabled(f, VehicleOffset.class);
            Check simulation = enabled(f, OffsetHandler.class);
            VanillaBoat boat = new VanillaBoat(SETTLING, YAW, TARGET, SYNC_YAW);
            // LocalPlayer#rideTick gives the boat its keys only after the mount tick's AbstractBoat#tick.
            boat.tick(false);
            PredictionResult mount = mountAndReport(f, SETTLING, boat.reportedPosition(), SYNC_YAW, LEFT, false);
            assertFalse(mount.hasFlag(VehicleOffset.class), describe(mount));

            for (int tick = 0; tick < 4; tick++) {
                boat.tick(true);
                PacketReceiveEvent<ServerboundMoveVehicle> move = drive(f, boat.reportedPosition(), boat.reportedYaw());
                PredictionResult result =
                        f.player.checkManager.getSimulationProcessor().getLastPrediction();

                assertFalse(result.hasFlag(VehicleOffset.class), "tick " + tick + " " + describe(result));
                assertFalse(result.hasFlag(OffsetHandler.class), "tick " + tick + " " + describe(result));
                assertEquals(boat.reportedYaw(), move.getPacket().yaw(), "tick " + tick);
                if (!boat.interpolating()) {
                    assertTrue(result.getOffset() < 1.0E-5, "tick " + tick + " " + describe(result));
                    assertEquals(boat.yaw, f.player.compensatedEntities.getEntity(BOAT).clientPhysicalYaw);
                }
            }
            assertEquals(0, offset.violations);
            assertEquals(0, simulation.violations);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /** The first move after the hand-over claiming a yaw the boat did not turn to reaches the server as its turn. */
    @Test
    void aYawTheBoatDidNotTurnToAfterTheHandOverIsReplaced() throws Exception {
        try (var f = inWater()) {
            enabled(f, VehicleOffset.class);
            VanillaBoat boat = new VanillaBoat(SETTLING, YAW, TARGET, SYNC_YAW);
            boat.tick(false);
            mountAndReport(f, SETTLING, boat.reportedPosition(), SYNC_YAW, LEFT, false);
            boat.tick(true);
            drive(f, boat.reportedPosition(), boat.reportedYaw());
            boat.tick(true);
            PacketReceiveEvent<ServerboundMoveVehicle> move =
                    drive(f, boat.reportedPosition(), boat.reportedYaw() + 30.0F);

            assertFalse(move.isCancelled());
            assertEquals(boat.yaw, move.getPacket().yaw());
            assertEquals(boat.yaw, f.player.compensatedEntities.getEntity(BOAT).clientPhysicalYaw);
        }
    }

    /** A boat resting on the floor with no sync running is where its first ridden move reports it. */
    @Test
    void aBoatMountedAtRestOnLandReportsItsPosition() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            Check offset = enabled(f, VehicleOffset.class);
            Check simulation = enabled(f, OffsetHandler.class);
            Vec3 resting = new Vec3(SETTLING.x, FLOOR_Y, SETTLING.z);
            PredictionResult result = mountAndReport(f, resting, resting, true);

            assertTrue(result.getOffset() < 1.0E-5, describe(result));
            assertEquals(0, offset.violations, describe(result));
            assertEquals(0, simulation.violations, describe(result));
        }
    }

    /** The rider of the back seat steers once the driver leaves, while the boat still follows the last two syncs. */
    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, false",
        "V1_21_11, V_1_21_11, true",
        "V26_2, V_26_2, false",
        "V26_2, V_26_2, true"
    })
    void aRiderLeftAloneReportsTheTargetTheBoatIsFollowing(
            ProtocolVersion protocol, ClientVersion version, boolean tickBeforeHandled) throws Exception {
        try (var f = new JavaTickFixture(protocol, version);
                var ignored = JavaTickFixture.observeOnly()) {
            Check offset = enabled(f, VehicleOffset.class);
            Check simulation = enabled(f, OffsetHandler.class);
            Vec3 target = driverLeavesDuringSync(f, tickBeforeHandled);
            for (int tick = 0; tick < 4; tick++) {
                drive(f, target, YAW, true);
                PredictionResult result =
                        f.player.checkManager.getSimulationProcessor().getLastPrediction();
                assertFalse(result.hasFlag(VehicleOffset.class), "tick " + tick + " " + describe(result));
                assertFalse(result.hasFlag(OffsetHandler.class), "tick " + tick + " " + describe(result));
            }
            assertEquals(0, offset.violations);
            assertEquals(0, simulation.violations);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    @ParameterizedTest
    @CsvSource({"0, 0.25, 0", "0.25, 0, 0", "0, 0, 0.05"})
    void aRiderLeftAloneOffTheTargetIsFlagged(double dx, double dy, double dz) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
                var ignored = JavaTickFixture.observeOnly()) {
            enabled(f, VehicleOffset.class);
            Vec3 target = driverLeavesDuringSync(f, true);
            drive(f, target.add(dx, dy, dz), YAW, true);
            PredictionResult result =
                    f.player.checkManager.getSimulationProcessor().getLastPrediction();
            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
        }
    }

    /**
     * The move_vehicle sent with the passengers names the target the boat follows, so ClientPacketListener#handleMoveVehicle
     * leaves it on its path. The client answers it ahead of the ping that proves the passengers.
     */
    @Test
    void theMoveSentWithTheNewPassengersLeavesTheBoatOnItsPath() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            Check offset = enabled(f, VehicleOffset.class);
            Check simulation = enabled(f, OffsetHandler.class);
            answersResync = true;
            Vec3 target = driverLeavesDuringSync(f, true);
            for (int tick = 0; tick < 4; tick++) {
                drive(f, target, YAW, true);
                PredictionResult result =
                        f.player.checkManager.getSimulationProcessor().getLastPrediction();
                assertFalse(result.hasFlag(VehicleOffset.class), "tick " + tick + " " + describe(result));
                assertFalse(result.hasFlag(OffsetHandler.class), "tick " + tick + " " + describe(result));
            }
            assertTrue(f.player.compensatedEntities.getEntity(BOAT).clientPhysicalPosition.distanceTo(target) < 1.0E-9);
            assertEquals(0, offset.violations);
            assertEquals(0, simulation.violations);
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /**
     * A boat at rest on the floor slides over two syncs under its driver and the local player behind, then the driver
     * leaves; the last sync's target. With {@code tickBeforeHandled}, the server sends the new passengers before the
     * client handles that sync.
     */
    private Vec3 driverLeavesDuringSync(JavaTickFixture f, boolean tickBeforeHandled) throws Exception {
        f.player.platformPlayer = inWorld();
        Vec3 from = new Vec3(SETTLING.x, FLOOR_Y, SETTLING.z);
        Vec3 seat = from.subtract(0, SEAT_DROP, 0);
        f.place(seat, Vec3.ZERO);
        f.player.xRot = YAW;
        f.player.yRot = 0F;
        f.addEntity(BOAT, "minecraft:oak_boat", from);
        f.addEntity(DRIVER, "minecraft:villager", seat);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.compensatedEntities.getEntity(BOAT).setClientPhysicalRotation(YAW, 0F);
        f.setPassengers(BOAT, List.of(DRIVER, f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        for (int tick = 0; tick < 4; tick++) ride(f);
        positionSync(f, from.add(-0.01, 0, 0.04), YAW);
        f.pongThrough(f.player.lastTransactionSent.get());
        ride(f);
        Vec3 target = from.add(-0.02, 0, 0.1);
        positionSync(f, target, YAW);
        int synced = f.player.lastTransactionSent.get();
        if (!tickBeforeHandled) {
            f.pongThrough(synced);
            ride(f);
        }
        f.setPassengers(BOAT, List.of(f.player.entityID));
        if (tickBeforeHandled) {
            // The client handles the last sync and ticks before the passengers sent after it reach it.
            f.pongThrough(synced);
            ride(f);
        }
        if (answersResync) f.moveVehicle(target, YAW, 0F, true);
        f.pongThrough(f.player.lastTransactionSent.get());
        return target;
    }

    /** A client tick of a rider that does not steer. */
    private static void ride(JavaTickFixture f) {
        var rot = new ServerboundMovePlayer(0, 0, 0, YAW, 0F, false, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        f.tickEnd();
    }

    /** AbstractBoat#floatBoat's IN_WATER buoyancy on {@code dy} at {@code y}, from rest horizontally. */
    private static double floatBoat(double dy, double y) {
        return ((dy - 0.04) + (WATER_LEVEL - y) / BOAT_HEIGHT * (0.04 / 0.65)) * 0.75;
    }

    /** A 1.21.11 client over a source-block pool whose surface is at {@link #WATER_LEVEL}. */
    private static JavaTickFixture inWater() throws Exception {
        return inWater(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
    }

    private static JavaTickFixture inWater(ProtocolVersion protocol, ClientVersion version) throws Exception {
        var f = new JavaTickFixture(protocol, version);
        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                for (int y = WATER_Y + 1; y <= FLOOR_Y; y++) {
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), BlockIds.AIR.defaultState());
                }
                f.player.compensatedWorld.updateBlock(new BlockPos(x, WATER_Y, z), BlockIds.WATER.defaultState());
                f.player.compensatedWorld.updateBlock(new BlockPos(x, WATER_Y - 1, z), BlockIds.STONE.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        return f;
    }

    /**
     * Adds the boat at {@code from}, then sends the sync to {@link #TARGET} when the boat floats, the seat teleport,
     * the set_passengers and the boat's zero motion in one frame, and plays the mount tick: the acceptance and its
     * PosRot, the root's answer to the mount's MoveVehicle, the Rot and the ticked root move at {@code report}.
     */
    private static PredictionResult mountAndReport(JavaTickFixture f, Vec3 from, Vec3 report, boolean onGround) {
        return mountAndReport(f, from, report, YAW, NONE, onGround);
    }

    /**
     * {@link #mountAndReport(JavaTickFixture, Vec3, Vec3, boolean)} with the sync turning the boat to {@code syncYaw},
     * which the moves of the mount tick report, and the rider holding {@code input}.
     */
    private static PredictionResult mountAndReport(
            JavaTickFixture f, Vec3 from, Vec3 report, float syncYaw, ServerboundPlayerInput input, boolean onGround) {
        return mountAndReport(
                f, from, BoatEntityStatus.IN_WATER, TARGET, report, YAW, syncYaw, input, onGround);
    }

    /** The boat at {@code from} last ticked with {@code status}, and the sync sent with the mount goes to {@code to}. */
    private static PredictionResult mountAndReport(
            JavaTickFixture f,
            Vec3 from,
            BoatEntityStatus status,
            Vec3 to,
            Vec3 report,
            float yaw,
            float syncYaw,
            ServerboundPlayerInput input,
            boolean onGround) {
        f.player.platformPlayer = inWorld();
        Vec3 at = onGround ? from : to;
        Vec3 seat = at.subtract(0, SEAT_DROP, 0);
        f.place(seat, Vec3.ZERO);
        f.player.xRot = yaw;
        f.player.yRot = 0F;
        f.addEntity(BOAT, "minecraft:oak_boat", from);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.compensatedEntities.getEntity(BOAT).setClientPhysicalRotation(yaw, 0F);
        if (!onGround) f.player.compensatedEntities.getEntity(BOAT).boatStatus = status;
        f.input(input);

        if (!onGround) positionSync(f, to, syncYaw);
        var teleport = new ClientboundPlayerPosition(
                3, vec3d(seat), new Vec3d(0, 0, 0), 0, 0, Set.of(Relative.Y_ROT, Relative.X_ROT));
        var teleportEvent = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.PLAYER_POSITION, teleport, false);
        new PacketServerTeleport().onPlayerPosition(teleportEvent, f.player, teleport);
        teleportEvent.getTasksAfterSend().forEach(Runnable::run);
        int seated = f.player.lastTransactionSent.get();
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.entityMotion(BOAT, Vec3.ZERO);
        f.pongThrough(seated - 1);
        f.acceptTeleport(3);
        var posRot = new ServerboundMovePlayer(seat.x, seat.y, seat.z, yaw, 0F, false, false, true, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, posRot), f.player, posRot);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.moveVehicle(at, syncYaw, 0F, onGround);
        var rot = new ServerboundMovePlayer(0, 0, 0, yaw, 0F, false, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        f.moveVehicle(report, syncYaw, 0F, onGround);
        f.tickEnd();
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }

    /** A client tick whose rider Rot keeps the rider's yaw and whose MoveVehicle reports {@code yaw}. */
    private static PacketReceiveEvent<ServerboundMoveVehicle> drive(JavaTickFixture f, Vec3 to, float yaw) {
        return drive(f, to, yaw, false);
    }

    private static PacketReceiveEvent<ServerboundMoveVehicle> drive(
            JavaTickFixture f, Vec3 to, float yaw, boolean onGround) {
        var rot = new ServerboundMovePlayer(0, 0, 0, f.player.xRot, f.player.yRot, false, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        PacketReceiveEvent<ServerboundMoveVehicle> move = f.moveVehicle(to, yaw, 0F, onGround);
        f.tickEnd();
        return move;
    }

    /**
     * A 1.21.11 boat floating IN_WATER with its rider holding left, ticked as AbstractBoat#tick does:
     * InterpolationHandler#interpolate, floatBoat, controlBoat and its move, with no collision in the way.
     */
    private static final class VanillaBoat {
        private double x, y, z;
        private double vx, vy, vz;
        private float yaw;
        private float deltaRotation;
        private double targetX, targetY, targetZ;
        private float targetYaw;
        private int steps = 3;
        private double previousX, previousY, previousZ;
        private float previousYaw;

        VanillaBoat(Vec3 at, float yaw, Vec3 target, float targetYaw) {
            x = previousX = at.x;
            y = previousY = at.y;
            z = previousZ = at.z;
            this.yaw = previousYaw = yaw;
            targetX = target.x;
            targetY = target.y;
            targetZ = target.z;
            this.targetYaw = targetYaw;
        }

        void tick(boolean left) {
            if (steps > 0) {
                double alpha = 1.0 / steps;
                targetX += x - previousX;
                targetY += y - previousY;
                targetZ += z - previousZ;
                targetYaw += yaw - previousYaw;
                x = x + alpha * (targetX - x);
                y = y + alpha * (targetY - y);
                z = z + alpha * (targetZ - z);
                yaw = (float) CultMath.rotLerp(alpha, (double) yaw, (double) targetYaw);
                steps--;
                previousX = x;
                previousY = y;
                previousZ = z;
                previousYaw = yaw;
            }
            vx *= 0.9F;
            vy -= 0.04;
            vz *= 0.9F;
            deltaRotation *= 0.9F;
            double buoyancy = (WATER_LEVEL - y) / BOAT_HEIGHT;
            if (buoyancy > 0.0) vy = (vy + buoyancy * (0.04 / 0.65)) * 0.75;
            float thrust = 0.0F;
            if (left) {
                deltaRotation--;
                thrust += 0.005F;
            }
            yaw += deltaRotation;
            vx += VanillaMath.sin(ClientVersion.V_1_21_11, -yaw * (float) (Math.PI / 180.0)) * thrust;
            vz += VanillaMath.cos(ClientVersion.V_1_21_11, yaw * (float) (Math.PI / 180.0)) * thrust;
            x += vx;
            y += vy;
            z += vz;
        }

        boolean interpolating() {
            return steps > 0;
        }

        /** ServerboundMoveVehiclePacket#fromEntity: the interpolation target while steps remain. */
        Vec3 reportedPosition() {
            return interpolating() ? new Vec3(targetX, targetY, targetZ) : new Vec3(x, y, z);
        }

        float reportedYaw() {
            return interpolating() ? targetYaw : yaw;
        }
    }

    private static void positionSync(JavaTickFixture f, Vec3 to, float yaw) {
        var packet = new ClientboundEntityPositionSync(BOAT, new PositionPath.Linear(vec3d(to)), yaw, 0F, false);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    private static PlatformPlayer inWorld() {
        PlatformWorld world = Mockito.mock(PlatformWorld.class);
        Mockito.when(world.getName()).thenReturn("world");
        PlatformPlayer player = Mockito.mock(PlatformPlayer.class);
        Mockito.when(player.getWorld()).thenReturn(world);
        return player;
    }

    private static <T extends Check> T enabled(JavaTickFixture f, Class<T> type) {
        f.player.setExperimentalChecks(true);
        T check = f.player.checkManager.getCheck(type);
        check.setEnabled(true);
        check.reload();
        check.violations = 0;
        return check;
    }
}
