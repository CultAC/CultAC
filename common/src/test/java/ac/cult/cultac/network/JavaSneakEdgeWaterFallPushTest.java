package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The block under a client holding shift in water goes while an entity pushes it. Player#maybeBackOffFromEdge holds
 * that tick's move and leaves the push in deltaMovement. A tick later nothing is within a step below the sinking
 * player, so Player#isAboveGround is false and the whole delta moves it: the kept push and the new one.
 */
class JavaSneakEdgeWaterFallPushTest {
    private static final List<ClientVersion> CLIENTS =
            List.of(ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3);
    private static final ServerboundPlayerInput SHIFT =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final BlockPos UNDER = new BlockPos(0, FLOOR_Y + 1, 0);
    private static final Vec3 START = new Vec3(0.5, FLOOR_Y + 2, 0.5);
    private static final Vec3 PUSHER = START.add(-0.59, 0.0, -0.59);
    /** The walk that ends at the start, whose water friction leaves a delta of its own under the pushes. */
    private static final Vec3 WALK = new Vec3(-0.004, 0.0, -0.004);
    private static final double WATER_SLOWDOWN = 0.8F;
    /** The sink of a client standing in water, which LocalPlayer#aiStep's goDownInWater adds 0.04F to. */
    private static final double FIRST_SINK = -0.005D - 0.04F;
    private static final double SECOND_SINK = FIRST_SINK * WATER_SLOWDOWN - 0.005D - 0.04F;

    @Test
    void thePushTheEdgeHidIsPartOfTheFall() throws Exception {
        for (ClientVersion client : CLIENTS) {
            PredictionResult fall = fall(client, true, 0.0);
            assertTrue(exact(fall), client + " " + describe(fall));
        }
    }

    @Test
    void aFallBeyondThePushesFlags() throws Exception {
        for (ClientVersion client : CLIENTS) {
            PredictionResult fall = fall(client, true, 0.05);
            assertFalse(exact(fall), client + " " + describe(fall));
        }
    }

    @Test
    void theSameFallWithoutAPusherFlags() throws Exception {
        for (ClientVersion client : CLIENTS) {
            PredictionResult fall = fall(client, false, 0.0);
            assertFalse(exact(fall), client + " " + describe(fall));
        }
    }

    private static PredictionResult fall(ClientVersion client, boolean pushed, double past) throws Exception {
        try (var f = new JavaTickFixture(
                client == ClientVersion.V_1_21_11 ? ProtocolVersion.V1_21_11 : ProtocolVersion.MODEL, client)) {
            f.water(new BlockPos(-8, FLOOR_Y, -8), new BlockPos(8, FLOOR_Y + 4, 8));
            set(f, BlockIds.STONE.defaultState());
            f.place(START.subtract(WALK), WALK.add(0.0, -0.005D, 0.0));
            f.input(SHIFT);
            PredictionResult standing = f.tick(START, true);
            assertTrue(exact(standing), client + " standing: " + describe(standing));

            if (pushed) {
                f.player.compensatedEntities.addEntity(100, EntityTypeIds.ZOMBIE, PUSHER, 0, 0, 0);
                f.player.compensatedEntities.getEntity(100).setClientTickOrder(-1L);
            }
            set(f, BlockIds.AIR.defaultState());
            Vec3 position = START.add(0.0, FIRST_SINK, 0.0);
            PredictionResult held = f.tick(position, false);
            assertTrue(exact(held), client + " held: " + describe(held));

            Vec3 push = push();
            double x = (WALK.x * WATER_SLOWDOWN + push.x) * WATER_SLOWDOWN + push.x;
            double z = (WALK.z * WATER_SLOWDOWN + push.z) * WATER_SLOWDOWN + push.z;
            double beyond = 1.0D + past / Math.hypot(x, z);
            return f.tick(position.add(x * beyond, SECOND_SINK, z * beyond), false);
        }
    }

    private static void set(JavaTickFixture f, int state) {
        f.player.compensatedWorld.updateBlock(UNDER, state);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    /** Entity#push from the pusher onto the player. */
    private static Vec3 push() {
        double x = START.x - PUSHER.x;
        double z = START.z - PUSHER.z;
        double root = Math.sqrt(Math.max(Math.abs(x), Math.abs(z)));
        double scale = Math.min(1.0D, 1.0D / root) * 0.05F / root;
        return new Vec3(x * scale, 0.0, z * scale);
    }
}
