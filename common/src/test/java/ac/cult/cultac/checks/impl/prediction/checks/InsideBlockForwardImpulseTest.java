package ac.cult.cultac.checks.impl.prediction.checks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.InsideBlock;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldData;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A 1.21.11 client sprinting forward and right whose east corners stand in a barrier column with the west and north
 * neighbors free: LocalPlayer#moveTowardsClosestSpace sets X to -0.1 (west is the nearest free side of both corners)
 * and keeps Z, and the sprint input lands on top of it.
 */
class InsideBlockForwardImpulseTest {
    private static final float YAW = -109.14036F;
    private static final Vec3 TARGET = new Vec3(0.016980325866825297, 0, 0.0894004963356565);
    /** The airborne tick before carries its move times LivingEntity#travel's 0.91. */
    private static final Vec3 CARRIED = new Vec3(0.050780276179466455 * 0.91F, 0, 0.035927703880588524 * 0.91F);

    @Test
    void thePushedSprintInputKeepsItsForwardImpulse() {
        SimpleCollisionBox starts = starts(CARRIED);
        assertEquals(-0.1, starts.minX, 0);
        assertEquals(CARRIED.x, starts.maxX, 0);
        assertEquals(CARRIED.z, starts.maxZ, 0);
        Vec3 closest = new Vec3(TARGET.x, 0, CARRIED.z);
        assertEquals(
                0,
                HorizontalAnalyzer.distanceToForwardImpulse(starts, closest, TARGET, YAW, ClientVersion.V_1_21_11),
                0);
    }

    @Test
    void aCarriedVelocityTheClientDidNotHaveLeavesTheForwardCone() {
        Vec3 carried = new Vec3(0.036147653072749864, 0, 0.0267080223338292);
        Vec3 closest = new Vec3(TARGET.x, 0, carried.z);
        assertEquals(
                0.005234093643588268,
                HorizontalAnalyzer.distanceToForwardImpulse(
                        starts(carried), closest, TARGET, YAW, ClientVersion.V_1_21_11),
                1.0E-9);
    }

    @Test
    void theRecordedMoveIsTheWestPushPlusTheSprintInput() {
        float radians = YAW * (float) (Math.PI / 180.0);
        float sin = (float) Math.sin((int) ((long) (radians * 10430.378350470453D) & 65535L) / 10430.378350470453D);
        float cos =
                (float) Math.sin((int) ((long) (radians * 10430.378350470453D + 16384.0D) & 65535L) / 10430.378350470453D);
        double strafe = -0.13 / Math.sqrt(2);
        double forward = 0.13 / Math.sqrt(2);
        double inputX = strafe * cos - forward * sin;
        double inputZ = forward * cos + strafe * sin;
        assertEquals(TARGET.x, -0.1 + inputX, 1.0E-6);
        assertEquals(TARGET.z, CARRIED.z + inputZ, 1.0E-6);
    }

    @Test
    void aBackwardSprintFromThePushStillFlags() {
        SimpleCollisionBox starts = starts(CARRIED);
        double radians = Math.toRadians(YAW);
        Vec3 backward = new Vec3(-0.1 + 0.13 * Math.sin(radians), 0, CARRIED.z - 0.13 * Math.cos(radians));
        Vec3 closest = new Vec3(backward.x, 0, CARRIED.z);
        assertTrue(HorizontalAnalyzer.distanceToForwardImpulse(starts, closest, backward, YAW, ClientVersion.V_1_21_11)
                > 0.001);
    }

    /** ValidMovements#computeAABB's horizontal extents of the pushed starting velocity. */
    private static SimpleCollisionBox starts(Vec3 carried) {
        WorldData world = mock(WorldData.class);
        when(world.isMightBeInBlock()).thenReturn(true);
        when(world.getClosestSpaceEscapes()).thenReturn(WorldData.ESCAPE_WEST | WorldData.ESCAPE_NORTH);
        SimulationContext context = mock(SimulationContext.class);
        when(context.getWorldData()).thenReturn(world);
        when(context.getVersion()).thenReturn(ClientVersion.V_1_21_11);
        PredVector carrier = new PredVector(carried);
        double minX = extent(context, carrier, -1000, 0);
        double maxX = extent(context, carrier, 1000, 0);
        double minZ = extent(context, carrier, 0, -1000);
        double maxZ = extent(context, carrier, 0, 1000);
        return new SimpleCollisionBox(minX, 0, minZ, maxX, 0, maxZ);
    }

    private static double extent(SimulationContext context, PredVector carrier, double towardsX, double towardsZ) {
        double[] xyz = {carrier.x, carrier.y, carrier.z};
        double endX = towardsX == 0 ? carrier.x : towardsX;
        double endZ = towardsZ == 0 ? carrier.z : towardsZ;
        new InsideBlock().positionInto(xyz, null, null, null, context, null, carrier, endX, carrier.y, endZ);
        return towardsX != 0 ? xyz[0] : xyz[2];
    }
}
