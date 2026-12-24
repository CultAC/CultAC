package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A player at rest on the edge of a boat the server pushes out from under it. ClientLevel#tickEntities ticks the
 * entities in the order the level added them, so a boat added after the local player lerps (InterpolationHandler to
 * 26.2, LinearInterpolationHandler from 26.3, three steps) after the player's travel of the same client tick: a tick
 * that sends no position collides with the boat where the previous tick left it, and the player falls one tick after
 * the boat's box leaves its feet. A boat added before the player has stepped by then.
 */
class JavaIdleOnLerpingBoatTest {
    private static final int BOAT = 43835;
    private static final double BOAT_Y = 16.0;
    private static final double BOAT_Z = 43.16684992811867;
    private static final double BOAT_YAW = 36.48386764526367;
    private static final double START_X = -278.3791402061249;
    private static final double FIRST_SYNC_X = -278.34914020448576;
    private static final double FIRST_SYNC_Z = 43.175584231415975;
    private static final double SECOND_SYNC_X = -278.3011402011479;
    private static final double SECOND_SYNC_Z = 43.190048196473995;
    private static final Vec3 STANDING = new Vec3(-279.29966307936104, 16.5625, 42.8611915730026);
    private static final double FALL_Y = 16.48409999847412;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void idleTicksOnTheBoatTheClientStillShowsUnderTheFeetAreExact(ClientVersion version) throws Exception {
        try (var f = standingOnTheBoat(version)) {
            positionSync(f, FIRST_SYNC_X, FIRST_SYNC_Z);
            f.tickEnd();
            positionSync(f, SECOND_SYNC_X, SECOND_SYNC_Z);
            // Steps to -278.346, -278.324 and -278.301; the player's travel sees each a tick late.
            for (int tick = 0; tick < 3; tick++) {
                f.tickEnd();
                PredictionResult result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
                assertTrue(exact(result), "idle tick " + tick + ": " + describe(result));
            }
            PredictionResult fall = f.tick(new Vec3(STANDING.x, FALL_Y, STANDING.z), false);
            assertTrue(exact(fall), "fall: " + describe(fall));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void anIdleGroundClaimAfterTheBoatLeftTheFeetStillFlags(ClientVersion version) throws Exception {
        try (var f = standingOnTheBoat(version)) {
            positionSync(f, FIRST_SYNC_X, FIRST_SYNC_Z);
            f.tickEnd();
            positionSync(f, SECOND_SYNC_X, SECOND_SYNC_Z);
            for (int tick = 0; tick < 3; tick++) f.tickEnd();
            f.tickEnd();
            assertRejected(f.player.checkManager.getSimulationProcessor().getLastPrediction(), "GroundSpoof");
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aBoatThatTicksBeforeThePlayerLeavesTheFeetInTheSameTick(ClientVersion version) throws Exception {
        try (var f = standingOnTheBoat(version)) {
            long boat = f.player.compensatedEntities.getEntity(BOAT).getClientTickOrder();
            f.player.compensatedEntities.getSelf().setClientTickOrder(boat + 1);
            positionSync(f, FIRST_SYNC_X, FIRST_SYNC_Z);
            f.tickEnd();
            positionSync(f, SECOND_SYNC_X, SECOND_SYNC_Z);
            for (int tick = 0; tick < 2; tick++) {
                f.tickEnd();
                PredictionResult result = f.player.checkManager.getSimulationProcessor().getLastPrediction();
                assertTrue(exact(result), "idle tick " + tick + ": " + describe(result));
            }
            f.tickEnd();
            assertRejected(f.player.checkManager.getSimulationProcessor().getLastPrediction(), "GroundSpoof");
        }
    }

    private static JavaTickFixture standingOnTheBoat(ClientVersion version) throws Exception {
        JavaTickFixture f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        for (int x = -19; x <= -17; x++) {
            for (int z = 1; z <= 3; z++) f.player.compensatedWorld.ensureValidationChunkLoaded(x, z);
        }
        for (int x = -283; x <= -276; x++) {
            for (int z = 40; z <= 46; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, 15, z), BlockIds.STONE.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.compensatedEntities.addEntity(
                BOAT, EntityTypeIds.OAK_BOAT, new Vec3(START_X, BOAT_Y, BOAT_Z), (float) BOAT_YAW, 0, 0);
        f.place(STANDING, new Vec3(0.0, JavaTickFixture.RESTING_Y, 0.0));
        f.player.onGround = f.player.lastOnGround = true;
        f.player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.fromBoolean(true));
        f.input(NONE);
        PredictionResult settled = f.tick(STANDING, true);
        assertTrue(exact(settled), "settle: " + describe(settled));
        for (int tick = 0; tick < 3; tick++) f.tickEnd();
        return f;
    }

    private static void positionSync(JavaTickFixture f, double x, double z) {
        var sync = new ClientboundEntityPositionSync(
                BOAT, new PositionPath.Linear(new Vec3d(x, BOAT_Y, z)), (float) BOAT_YAW, 0.0F, true);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, sync, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, sync);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
