package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.UnknownCollisionProvider;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.SneakEdgeBackoff;
import java.lang.reflect.Method;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * SneakEdgeBackoff#backOff, which passes runs of 0.05 steps whose probes share one box that can fall, ends where
 * Player#maybeBackOffFromEdge's step-by-step loops do, and a server-sent delta no longer costs a probe per step.
 */
class JavaSneakEdgeBackoffRunsTest {

    /** A plugin's set_entity_motion carries up to 1.7E10 a tick; standing on a pillar, the loops end in moments. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3"})
    void aServerSentDeltaDoesNotProbeEveryStep(ClientVersion version) throws Exception {
        Method backOff = backOff();
        try (var f = new JavaTickFixture()) {
            for (int x = -8; x <= 8; x++)
                for (int z = -8; z <= 8; z++)
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, 63, z), BlockIds.AIR.defaultState());
            f.player.compensatedWorld.updateBlock(new BlockPos(0, 63, 0), BlockIds.STONE.defaultState());
            SimpleCollisionBox box = new SimpleCollisionBox(0.2, 64, 0.2, 0.8, 65.8, 0.8);
            Vec3 small = new Vec3(40, -0.0784, -25);
            assertEquals(stepByStep(f.player, box, small, 0.6F), backOff.invoke(null, f.player, box, small, 0.6F));
            // Probing each of the 2E7 steps of a million-block delta took seconds; 3.4E11 steps took hours.
            for (Vec3 delta : new Vec3[] {new Vec3(1.0E6, -0.0784, 0), new Vec3(1.0E6, -0.0784, -1.7E10)}) {
                long start = System.nanoTime();
                Vec3 backedOff = (Vec3) backOff.invoke(null, f.player, box, delta, 0.6F);
                long elapsed = System.nanoTime() - start;
                assertTrue(elapsed < 500_000_000L, delta + " took " + elapsed + " ns");
                assertTrue(Math.abs(backedOff.x) < 1.0 && Math.abs(backedOff.z) < 1.0, "backed off to " + backedOff);
            }
        }
    }

    private static Method backOff() throws Exception {
        Method method = SneakEdgeBackoff.class.getDeclaredMethod(
                "backOff", CultPlayer.class, SimpleCollisionBox.class, Vec3.class, float.class);
        method.setAccessible(true);
        return method;
    }

    /** Player#maybeBackOffFromEdge's loops, one canFallAtLeast per 0.05 step. */
    private static Vec3 stepByStep(CultPlayer player, SimpleCollisionBox box, Vec3 delta, float maxDownStep) {
        double deltaX = delta.x;
        double deltaZ = delta.z;
        double stepX = Math.signum(deltaX) * 0.05;
        double stepZ = Math.signum(deltaZ) * 0.05;
        while (deltaX != 0.0 && canFallAtLeast(player, box, deltaX, 0.0, maxDownStep)) {
            if (Math.abs(deltaX) <= 0.05) {
                deltaX = 0.0;
                break;
            }
            deltaX -= stepX;
        }
        while (deltaZ != 0.0 && canFallAtLeast(player, box, 0.0, deltaZ, maxDownStep)) {
            if (Math.abs(deltaZ) <= 0.05) {
                deltaZ = 0.0;
                break;
            }
            deltaZ -= stepZ;
        }
        while (deltaX != 0.0 && deltaZ != 0.0 && canFallAtLeast(player, box, deltaX, deltaZ, maxDownStep)) {
            deltaX = Math.abs(deltaX) <= 0.05 ? 0.0 : deltaX - stepX;
            deltaZ = Math.abs(deltaZ) <= 0.05 ? 0.0 : deltaZ - stepZ;
        }
        return new Vec3(deltaX, delta.y, deltaZ);
    }

    private static boolean canFallAtLeast(
            CultPlayer player, SimpleCollisionBox box, double deltaX, double deltaZ, double minHeight) {
        boolean modern = player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_5);
        double horizontalMargin = modern ? 1.0E-7 : 0.0;
        double verticalMargin = modern ? 1.0E-7 : (double) 1.0E-5F;
        SimpleCollisionBox probe = new SimpleCollisionBox(
                box.minX + horizontalMargin + deltaX,
                box.minY - minHeight - verticalMargin,
                box.minZ + horizontalMargin + deltaZ,
                box.maxX - horizontalMargin + deltaX,
                box.minY,
                box.maxZ - horizontalMargin + deltaZ);
        return Collisions.isEmpty(player, probe, box.minY)
                && !UnknownCollisionProvider.hasEntityCollision(player, Collisions.feet(box), probe);
    }
}
