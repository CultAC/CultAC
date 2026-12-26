package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.enums.BoatEntityStatus;
import ac.cult.cultac.utils.latency.ClientInterpolationOptIn;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Entity#recreateFromPacket places a spawned boat with Entity#snapTo and starts no InterpolationHandler path, so a rider
 * seated in the same tick moves the boat from where its last move left it, whatever entity stands in its box.
 */
class BoatSpawnedUnderRiderTest {
    private static final int BOAT = 100;
    private static final int COW = 101;
    private static final int WATER_Y = FLOOR_Y - 2;
    private static final double WATER_LEVEL = (double) ((float) WATER_Y + 8 / 9.0F);
    private static final double BOAT_HEIGHT = 0.5625F;
    private static final Vec3 SPAWN = new Vec3(0.5, 62.75, 0.5);
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    @ParameterizedTest
    @CsvSource({
        "V1_21_11, V_1_21_11, false", "V1_21_11, V_1_21_11, true", "V26_3, V_26_3, false", "V26_3, V_26_3, true",
        "V26_4, V_26_4, false", "V26_4, V_26_4, true"
    })
    void aBoatMountedAsItSpawnsFloatsFromItsOwnMoves(ProtocolVersion protocol, ClientVersion version, boolean cow)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            seat(f, cow);
            double y = SPAWN.y;
            double dy = 0.0;
            for (int tick = 0; tick < 8; tick++) {
                dy = floatBoat(dy, y);
                y += dy;
                PredictionResult result = f.rideTick(new Vec3(SPAWN.x, y, SPAWN.z), false);
                assertTrue(result.getOffset() < 1.0E-9, "tick " + tick + " " + describe(result));
                assertEquals(0, f.player.checkManager.getCheck(VehicleOffset.class).violations, "tick " + tick);
                assertFalse(f.player.getSetbackTeleportUtil().isPendingSetback(), "tick " + tick);
            }
        }
    }

    /** A boat reported a twentieth of a block under where its fall takes it flags. */
    @ParameterizedTest
    @CsvSource({"V26_3, V_26_3, false", "V26_3, V_26_3, true", "V26_4, V_26_4, false", "V26_4, V_26_4, true"})
    void aBoatMountedAsItSpawnsCannotSinkFaster(ProtocolVersion protocol, ClientVersion version, boolean cow)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            seat(f, cow);
            double dy = floatBoat(0.0, SPAWN.y);
            f.rideTick(new Vec3(SPAWN.x, SPAWN.y + dy, SPAWN.z), false);
            double y = SPAWN.y + dy + floatBoat(dy, SPAWN.y + dy) - 0.05;
            PredictionResult low = f.rideTick(new Vec3(SPAWN.x, y, SPAWN.z), false);
            assertTrue(low.hasFlag(VehicleOffset.class), describe(low));
        }
    }

    /**
     * A living mount whose client took the server's offer of a LinearInterpolationHandler, and a boat, beside a block in
     * their box: the step before each travel leaves the root where its own last move did.
     */
    @ParameterizedTest
    @CsvSource({
        "V_26_3, oak_boat", "V_26_3, horse", "V_26_3, camel", "V_26_3, pig", "V_26_3, happy_ghast",
        "V_26_4, oak_boat", "V_26_4, horse", "V_26_4, camel", "V_26_4, pig", "V_26_4, happy_ghast"
    })
    void aSpawnedRootStepsNowhereBeforeItsTravel(ClientVersion version, String type) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.player.interpolationOptIn.loginSent(true);
            f.player.interpolationOptIn.loginHandled(true);
            f.player.interpolationOptIn.channelChanged(ClientInterpolationOptIn.CHANNEL, true);
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y, 0), BlockIds.STONE.defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.place(SPAWN, Vec3.ZERO);
            Vec3 at = new Vec3(0.5, FLOOR_Y, 0.5);
            f.addEntity(BOAT, "minecraft:" + type, at);
            f.pongThrough(f.player.lastTransactionSent.get());
            if (f.player.compensatedEntities.getEntity(BOAT) instanceof PacketEntityHorse horse) horse.hasSaddle = true;
            f.setPassengers(BOAT, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            PacketEntity root = f.player.compensatedEntities.getEntity(BOAT);
            assertFalse(f.player.compensatedEntities.vehicles.reportsHandOverTarget(root, at), type);
            for (int tick = 0; tick < 4; tick++) {
                root.interpolateBeforeLocalTravel(f.player);
                assertEquals(at, root.clientPhysicalPosition, type + " tick " + tick);
                at = at.add(0.125, 0, 0.0625);
                root.moveLocallyControlledRoot(
                        GetBoundingBox.getPacketEntityBoundingBox(f.player, at.x, at.y, at.z, root), 0, 0);
            }
        }
    }

    private static void seat(JavaTickFixture f, boolean cow) {
        f.player.setExperimentalChecks(true);
        f.player.checkManager.getCheck(VehicleOffset.class).setEnabled(true);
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
        f.place(SPAWN, Vec3.ZERO);
        f.player.xRot = 0;
        f.player.yRot = 0;
        if (cow) f.addEntity(COW, "minecraft:cow", SPAWN.add(0.6, 0.2, 0.0));
        f.addEntity(BOAT, "minecraft:oak_boat", SPAWN);
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.compensatedEntities.getEntity(BOAT).boatStatus = BoatEntityStatus.IN_WATER;
        f.input(NONE);
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(Vec3.ZERO);
    }

    /** AbstractBoat#floatBoat's IN_WATER buoyancy on {@code dy} at {@code y}. */
    private static double floatBoat(double dy, double y) {
        return ((dy - 0.04) + (WATER_LEVEL - y) / BOAT_HEIGHT * (0.04 / 0.65)) * 0.75;
    }
}
