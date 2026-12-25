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
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.enums.BoatEntityStatus;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;

/**
 * A rider from 26.3 on is seated on a boat still sinking into a source block's 8/9 surface along an entity_position_sync.
 * ClientLevel#tickNonPassenger runs Entity#commonTick, which steps the boat's three-step LinearInterpolationHandler,
 * before AbstractBoat#tick floats it, also once the rider controls it; ServerboundMoveVehiclePacket#fromEntity reports
 * Entity#getClientPositionAndRotation, the interpolation target while steps remain.
 */
class BoatMountDuringLinearInterpolationTest {
    private static final int BOAT = 100;
    private static final int COW = 101;
    private static final int WATER_Y = FLOOR_Y - 2;
    private static final float YAW = 159.8607177734375F;
    /** Where the boat's previous sync left it. */
    private static final Vec3 SETTLING = new Vec3(0.5, 62.683737124297664, 0.5);
    /** The sync before the mount lowers the boat here: the interpolation target its moves report. */
    private static final Vec3 TARGET = new Vec3(SETTLING.x, 62.52408218716101, SETTLING.z);
    /** AbstractBoat#getStatus reads a source block's surface as its block y plus 8/9F, summed in float. */
    private static final double WATER_LEVEL = (double) ((float) WATER_Y + 8 / 9.0F);

    private static final double BOAT_HEIGHT = 0.5625F;
    private static final double SEAT_DROP = 0.4125;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    @ParameterizedTest
    @CsvSource({"V26_3, V_26_3", "V26_4, V_26_4"})
    void theMountTickReportsTheTargetOfTheSyncItIsFollowing(ProtocolVersion protocol, ClientVersion version)
            throws Exception {
        try (var f = inWater(protocol, version)) {
            Check offset = enabled(f, VehicleOffset.class);
            Check simulation = enabled(f, OffsetHandler.class);
            PredictionResult result = mountAndReport(f, TARGET);

            assertEquals(0, offset.violations, describe(result));
            assertEquals(0, simulation.violations, describe(result));
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /**
     * Each later step carries the boat's floatBoat travel into the target, the last one lands on it, and the report
     * after it is where the boat floats to from there.
     */
    @ParameterizedTest
    @CsvSource({"V26_3, V_26_3", "V26_4, V_26_4"})
    void theTicksAfterTheMountFollowTheCarriedTarget(ProtocolVersion protocol, ClientVersion version)
            throws Exception {
        try (var f = inWater(protocol, version)) {
            Check offset = enabled(f, VehicleOffset.class);
            Check simulation = enabled(f, OffsetHandler.class);
            mountAndReport(f, TARGET);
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
     * AbstractInterpolationHandler#adjustInterpolationPosition leaves the target alone where the boat moved with it would
     * meet an entity, so the boat reports the unmoved target until its last step lands there.
     */
    @ParameterizedTest
    @CsvSource({"V26_3, V_26_3", "V26_4, V_26_4"})
    void anEntityInTheBoatsBoxKeepsTheTargetWhereItIs(ProtocolVersion protocol, ClientVersion version)
            throws Exception {
        try (var f = inWater(protocol, version)) {
            Check offset = enabled(f, VehicleOffset.class);
            Check simulation = enabled(f, OffsetHandler.class);
            f.addEntity(COW, "minecraft:cow", TARGET.add(0.6, 0.4, 0.0));
            mountAndReport(f, TARGET);
            double y = SETTLING.y + (TARGET.y - SETTLING.y) * (1.0 / 3);
            double dy = floatBoat(0.0, y);
            y += dy;
            for (int remaining = 2; remaining > -4; remaining--) {
                if (remaining > 0) y += (TARGET.y - y) * (1.0 / remaining);
                dy = floatBoat(dy, y);
                y += dy;
                PredictionResult result = f.rideTick(new Vec3(TARGET.x, remaining > 1 ? TARGET.y : y, TARGET.z), false);
                assertEquals(0, offset.violations, remaining + " " + describe(result));
                assertEquals(0, simulation.violations, remaining + " " + describe(result));
                if (remaining <= 1) assertTrue(result.getOffset() < 1.0E-5, remaining + " " + describe(result));
            }
            assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback());
        }
    }

    /** A report a quarter block off the target is not where the step or floatBoat can take the boat. */
    @ParameterizedTest
    @CsvSource({"0, 0.25, 0", "0, -0.25, 0", "0.25, 0, 0"})
    void aMountReportOffTheTargetSetsBack(double dx, double dy, double dz) throws Exception {
        try (var f = inWater()) {
            enabled(f, VehicleOffset.class);
            PredictionResult result = mountAndReport(f, TARGET.add(dx, dy, dz));

            assertTrue(result.hasFlag(VehicleOffset.class), describe(result));
            assertTrue(f.player.getSetbackTeleportUtil().isPendingSetback(), describe(result));
        }
    }

    /** AbstractBoat#floatBoat's IN_WATER buoyancy on {@code dy} at {@code y}, from rest horizontally. */
    private static double floatBoat(double dy, double y) {
        return ((dy - 0.04) + (WATER_LEVEL - y) / BOAT_HEIGHT * (0.04 / 0.65)) * 0.75;
    }

    /** A 26.3 client over a source-block pool whose surface is at {@link #WATER_LEVEL}. */
    private static JavaTickFixture inWater() throws Exception {
        return inWater(ProtocolVersion.V26_3, ClientVersion.V_26_3);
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
     * Adds the boat at {@link #SETTLING}, sends the sync to {@link #TARGET}, then the seat teleport, the
     * set_passengers and the boat's zero motion in one frame, and plays the mount tick: the acceptance and the
     * MoveVehicle a seated 26.3 client answers it with, the Rot and the ticked root move at {@code report}.
     */
    private static PredictionResult mountAndReport(JavaTickFixture f, Vec3 report) {
        f.player.platformPlayer = inWorld();
        Vec3 seat = TARGET.subtract(0, SEAT_DROP, 0);
        f.place(seat, Vec3.ZERO);
        f.player.xRot = YAW;
        f.player.yRot = 0F;
        f.addEntity(BOAT, "minecraft:oak_boat", SETTLING);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.compensatedEntities.getEntity(BOAT).setClientPhysicalRotation(YAW, 0F);
        f.player.compensatedEntities.getEntity(BOAT).boatStatus = BoatEntityStatus.IN_WATER;
        f.input(NONE);

        positionSync(f, TARGET, YAW);
        var teleport = new ClientboundPlayerPosition(
                4, vec3d(seat), new Vec3d(0, 0, 0), 0, 0, Set.of(Relative.Y_ROT, Relative.X_ROT));
        var teleportEvent = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.PLAYER_POSITION, teleport, false);
        new PacketServerTeleport().onPlayerPosition(teleportEvent, f.player, teleport);
        teleportEvent.getTasksAfterSend().forEach(Runnable::run);
        int seated = f.player.lastTransactionSent.get();
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.entityMotion(BOAT, Vec3.ZERO);
        f.pongThrough(seated - 1);
        f.acceptTeleport(4);
        f.moveVehicle(TARGET, YAW, 0F, false);
        f.pongThrough(f.player.lastTransactionSent.get());
        var rot = new ServerboundMovePlayer(0, 0, 0, YAW, 0F, false, false, false, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, rot), f.player, rot);
        f.moveVehicle(report, YAW, 0F, false);
        f.tickEnd();
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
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
