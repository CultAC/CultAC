package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ElytraTransform;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ReachUtils;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

/**
 * A 26.2 client glides along a wall over the floor with shift held while its rocket still boosts it. The tick after the
 * server ends the glide travels on the ground from the last boost: Player#maybeBackOffFromEdge cuts that move at the
 * floor's end, and the whole boosted velocity moves the next tick. The floor ends at x = 0, the wall at z = 0.
 */
class JavaSneakEdgeRocketTest {
    private static final int ROCKET = 4242;
    private static final float YAW = 196.1015F;
    private static final float PITCH = 33.480328F;
    private static final double GRAVITY = 0.08;
    private static final double FRICTION = 0.6F * 0.91F;

    @Test
    void theBoostTheEdgeHidesMovesTheNextTick() throws Exception {
        PredictionResult last = land(0.0);
        assertTrue(exact(last), describe(last));
    }

    @Test
    void aMovePastTheHiddenBoostIsFlagged() throws Exception {
        PredictionResult last = land(0.06);
        assertFalse(last.isExempt(), describe(last));
        assertFalse(last.getFlags().isEmpty(), describe(last));
    }

    private static PredictionResult land(double past) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V26_2, ClientVersion.V_26_2)) {
            for (int x = -8; x <= 8; x++) {
                for (int z = -8; z <= 8; z++) {
                    if (x >= 0) set(f, x, FLOOR_Y - 1, z, BlockIds.AIR.defaultState());
                    if (z < 0) for (int y = 0; y < 3; y++) set(f, x, FLOOR_Y + y, z, BlockIds.STONE.defaultState());
                }
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.player.isGliding = true;
            f.player.refreshPlayerPose();
            f.player.xRot = YAW;
            f.player.yRot = PITCH;
            double x = -0.62;
            Vec3 velocity = new Vec3(0.3, 0.0, 0.0);
            f.place(new Vec3(x, FLOOR_Y, 0.3F), velocity);
            f.input(new ServerboundPlayerInput(false, false, false, false, false, true, false));
            spawnRocket(f);
            f.pongThrough(f.player.sendTrailingTransaction());

            for (int tick = 0; tick < 2; tick++) {
                if (tick > 0) velocity = boost(f, velocity);
                // The floor and the wall take the y and the z of each glide.
                velocity = new Vec3(glide(f, velocity).x, 0.0, 0.0);
                x += velocity.x;
                assertExact("glide " + tick, f.tick(new Vec3(x, FLOOR_Y, 0.3F), true));
            }

            f.player.isGliding = false;
            f.player.refreshPlayerPose();
            double hidden = boost(f, velocity).x;
            double moved = backOff(x, hidden);
            assertTrue(moved < hidden && moved > 0.0, "the edge cuts " + hidden + " to " + moved);
            x += moved;
            assertExact("landing", f.tick(new Vec3(x, FLOOR_Y, 0.3F), true));

            hidden *= FRICTION;
            return f.tick(new Vec3(x + backOff(x, hidden) + past, FLOOR_Y, 0.3F), true);
        }
    }

    /** Player#maybeBackOffFromEdge along +x over the floor's end at x = 0. */
    private static double backOff(double x, double delta) {
        while (delta != 0.0 && x - 0.3F + 1.0E-7 + delta >= 0.0) delta = delta <= 0.05 ? 0.0 : delta - 0.05;
        return delta;
    }

    private static Vec3 glide(JavaTickFixture f, Vec3 velocity) {
        return ElytraTransform.getElytraMovement(
                f.player, velocity, ReachUtils.getLook(f.player, YAW, PITCH), PITCH, GRAVITY);
    }

    private static Vec3 boost(JavaTickFixture f, Vec3 velocity) {
        return ElytraTransform.boostFirework(velocity, ReachUtils.getLook(f.player, YAW, PITCH));
    }

    private static void assertExact(String tick, PredictionResult result) {
        assertTrue(exact(result), tick + " " + describe(result));
    }

    private static void set(JavaTickFixture f, int x, int y, int z, int state) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), state);
    }

    private static void spawnRocket(JavaTickFixture f) {
        var add = new ClientboundAddEntity(
                ROCKET, "minecraft:firework_rocket", new Vec3d(f.player.x, f.player.y, f.player.z), 0, 0, 0);
        var addEvent =
                new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY, add, false);
        f.player.packetEntityReplication.onAddEntity(addEvent, f.player, add);
        addEvent.tasksAfter().forEach(Runnable::run);
        // DATA_ATTACHED_TO_TARGET
        var entry = new EntityMetadata.Entry(9, OptionalInt.of(f.player.entityID), ByteBuffer.wrap(new byte[] {1}));
        var data = new EntityMetadata(ROCKET, List.of(entry));
        var dataEvent = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, metadataType(), data, false);
        f.player.packetEntityReplication.onSetEntityData(dataEvent, f.player, data);
        dataEvent.tasksAfter().forEach(Runnable::run);
    }

    @SuppressWarnings("unchecked")
    private static PacketType<EntityMetadata> metadataType() {
        return (PacketType<EntityMetadata>) TestProtocolRuntime.catalog().stream()
                .filter(type -> type.recordClass() == EntityMetadata.class)
                .findFirst()
                .orElseThrow();
    }
}
