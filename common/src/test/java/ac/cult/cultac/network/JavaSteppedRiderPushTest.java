package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A recorded 26.3 client standing still while a player that rides an armor stand on an item display moves past it. The
 * server moves the display and sends the rider's own position too, so Entity#commonTick interpolates the rider from its
 * seat along those positions before LivingEntity#pushEntities, and Entity#positionRider seats it again after the push.
 */
class JavaSteppedRiderPushTest {
    private static final int VEHICLE = 200;
    private static final int STAND = 201;
    private static final int RIDER = 202;
    private static final Vec3 STANDING = new Vec3(0.0540733446392, FLOOR_Y, -0.35897084069893);

    /** A position the server sent, by the client tick that handled it. */
    private record Sync(int tick, int entity, Vec3 position, int ticks, float yaw) {}

    private static final List<Sync> RECORDED = List.of(
            new Sync(0, RIDER, new Vec3(-2.72198486328125, FLOOR_Y + 0.092386, 1.797149658203125), 2, -96),
            new Sync(0, VEHICLE, new Vec3(-2.1610107421875, FLOOR_Y + 0.693721, 1.2463836669921875), 2, 0),
            new Sync(1, VEHICLE, new Vec3(-1.7626953125, FLOOR_Y + 0.694919, 0.8514556884765625), 2, 0),
            new Sync(2, RIDER, new Vec3(-2.16094970703125, FLOOR_Y + 0.093851, 1.246368408203125), 2, -93),
            new Sync(3, VEHICLE, new Vec3(-1.25146484375, FLOOR_Y + 1.696094, 0.5651397705078125), 2, 0),
            new Sync(3, VEHICLE, new Vec3(-0.67626953125, FLOOR_Y + 1.697253, 0.34765625), 2, 0),
            new Sync(4, RIDER, new Vec3(-1.25152587890625, FLOOR_Y + 1.096048, 0.565216064453125), 2, -91),
            new Sync(4, VEHICLE, new Vec3(-0.06561279296875, FLOOR_Y + 1.698398, 0.1702117919921875), 2, 0),
            new Sync(6, VEHICLE, new Vec3(0.56414794921875, FLOOR_Y + 1.699527, 0.0130767822265625), 2, 0),
            new Sync(6, RIDER, new Vec3(-0.06573486328125, FLOOR_Y + 1.098489, 0.170196533203125), 2, -92),
            new Sync(6, VEHICLE, new Vec3(1.1995849609375, FLOOR_Y + 1.699893, -0.1383514404296875), 2, 0),
            new Sync(7, RIDER, new Vec3(0.56414794921875, FLOOR_Y + 1.099466, 0.013214111328125), 1, -95),
            new Sync(7, VEHICLE, new Vec3(1.7635498046875, FLOOR_Y + 1.699893, -0.3095703125), 2, 0),
            new Sync(8, RIDER, new Vec3(1.19964599609375, FLOOR_Y + 1.099954, -0.138397216796875), 1, -96),
            new Sync(8, VEHICLE, new Vec3(2.288330078125, FLOOR_Y + 1.699893, -0.3097381591796875), 2, 0));

    /** The recorded moves of client ticks 7 to 10. The ticks before them moved nothing. */
    private static final int FIRST_PUSHED = 7;

    private static final List<Vec3> MOVES = List.of(
            new Vec3(0.008228699184428478, 0.0, -0.036371684050834574),
            new Vec3(0.013001870283574135, 0.0, -0.05745909330173049),
            new Vec3(-0.027861852018531863, 0.0, -0.06469457763358832),
            new Vec3(-0.015212572969062421, 0.0, -0.035323243490836376));

    @Test
    void aRiderPushesFromItsInterpolationSteps() throws Exception {
        try (var f = passing()) {
            Vec3 position = STANDING;
            for (int tick = 0; tick < FIRST_PUSHED + MOVES.size(); tick++) {
                handle(f, tick);
                if (tick >= FIRST_PUSHED) position = position.add(MOVES.get(tick - FIRST_PUSHED));
                PredictionResult result = f.tick(position, true);
                assertTrue(exact(result), "tick " + tick + " " + describe(result));
            }
        }
    }

    /** Past the player the rider no longer touches it, whatever its seat did. */
    @Test
    void aPushAfterTheRiderPassedFlags() throws Exception {
        try (var f = passing()) {
            Vec3 position = STANDING;
            for (int tick = 0; tick < FIRST_PUSHED + MOVES.size(); tick++) {
                handle(f, tick);
                if (tick >= FIRST_PUSHED) position = position.add(MOVES.get(tick - FIRST_PUSHED));
                if (tick == FIRST_PUSHED + MOVES.size() - 1) position = position.add(-0.035, 0.0, 0.0);
                PredictionResult result = f.tick(position, true);
                if (tick == FIRST_PUSHED + MOVES.size() - 1) assertFalse(result.isExempt() || result.getFlags().isEmpty(), describe(result));
            }
        }
    }

    private static JavaTickFixture passing() throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.V26_3, ClientVersion.V_26_3);
        f.place(STANDING, Vec3.ZERO);
        f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
        f.tick(STANDING, true);
        Vec3 vehicle = new Vec3(-2.49969482421875, FLOOR_Y + 0.6925155639648437, 1.57666015625);
        var entities = f.player.compensatedEntities;
        entities.addEntity(VEHICLE, EntityTypeIds.ITEM_DISPLAY, vehicle, 0, 0, 0);
        // DATA_POS_ROT_INTERPOLATION_DURATION_ID
        entities.updateEntityMetadata(VEHICLE, List.of(new EntityMetadata.Entry(10, 1, ByteBuffer.allocate(0))));
        entities.addEntity(STAND, EntityTypeIds.ARMOR_STAND, vehicle, 0, 0, 0);
        // DATA_CLIENT_FLAGS: a marker
        entities.updateEntityMetadata(STAND, List.of(new EntityMetadata.Entry(15, (byte) 16, ByteBuffer.allocate(0))));
        f.player.packetEntityReplication.addEntity(RIDER, EntityTypeIds.PLAYER, vehicle, -96, 0, 0, -1);
        f.setPassengers(VEHICLE, List.of(STAND));
        f.setPassengers(STAND, List.of(RIDER));
        f.pongThrough(f.player.lastTransactionSent.get());
        for (int tick = 0; tick < 3; tick++) f.tick(STANDING, true);
        return f;
    }

    private static void handle(JavaTickFixture f, int tick) {
        for (Sync sync : RECORDED) {
            if (sync.tick() != tick) continue;
            Vec3 at = sync.position();
            var path = new PositionPath.Stepped(
                    List.of(new PositionPath.Step(new Vec3d(at.x, at.y, at.z), sync.ticks())));
            var packet = new ClientboundEntityPositionSync(sync.entity(), path, sync.yaw(), 0.0F, false);
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
            f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
            event.tasksAfter().forEach(Runnable::run);
            f.pongThrough(f.player.lastTransactionSent.get());
        }
    }
}
