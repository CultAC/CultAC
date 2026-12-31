package ac.cult.cultac.checks.impl.prediction.stage.uncertainty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import ac.cult.blocksim.engine.shapes.Shapes;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.VoxelShapeCollisionBox;
import ac.cult.cultac.utils.data.CollideAxisData;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class CollisionModifierTest {
    @Test
    public void ceilingClipAtExactGapIsApplied() {
        // MCP-Reborn 1.21.11: the standing player box is 1.8f tall, so the ceiling
        // block at y = 27 clips a +0.42 jump to 27.0 - (25.0 + 1.8f).
        double trueClip = 27.0D - (25.0D + 1.8F);
        // CollisionModifier.expandUpwards raises the unknown-height box by
        // (maxHeight - initialHeight) - COLLISION_EPSILON, so the probe reports a
        // clip as trueClip + COLLISION_EPSILON. This is the exact value the probe
        // produced in the flagged tick, and subtracting the epsilon back rounds
        // 1.17E-15 above trueClip: a plain epsilon comparison drops the clamp.
        double probeClip = 0.200000147683717D;
        assertFalse(trueClip >= probeClip - SimpleCollisionBox.COLLISION_EPSILON);

        PredVector start = new PredVector(new Vec3(-0.26878598925804453D, 0.41999998688697815D, -0.2671391848841353D));
        CollideAxisData collide = new CollideAxisData(
                new CollideAxisData.CollideResult(true, -0.2167751367791848D),
                new CollideAxisData.CollideResult(true, probeClip),
                null,
                new CollideAxisData.CollideResult(false, -0.3556917605745653D),
                new ArrayList<>());

        PredVector clipped = CollisionModifier.transformWithCollisions(
                context(), collide, start, new Vec3(-0.2167751367791848D, trueClip, -0.3556917605745653D), null);

        assertEquals(probeClip, clipped.y, 1.0E-9D);
        assertTrue("ceiling clip must not keep the unclipped jump velocity", clipped.y < 0.21D);
    }

    @Test
    public void ceilingClipIsNotAppliedToDownwardPacketMovement() {
        // The same ceiling must not rescue a candidate whose packet moves down.
        PredVector start = new PredVector(new Vec3(0.0D, 0.41999998688697815D, 0.0D));
        CollideAxisData collide = new CollideAxisData(
                new CollideAxisData.CollideResult(false, 0.0D),
                new CollideAxisData.CollideResult(true, 0.200000147683717D),
                null,
                new CollideAxisData.CollideResult(false, 0.0D),
                new ArrayList<>());

        PredVector result = CollisionModifier.transformWithCollisions(
                context(), collide, start, new Vec3(0.0D, -0.0784000015258789D, 0.0D), null);

        assertEquals(0.41999998688697815D, result.y, 1.0E-12D);
    }

    @Test
    public void floorClipIsAppliedAtExactGap() {
        double fall = -0.5D;
        double clip = -0.3216D;
        PredVector start = new PredVector(new Vec3(0.0D, fall, 0.0D));
        CollideAxisData collide = new CollideAxisData(
                new CollideAxisData.CollideResult(false, 0.0D),
                null,
                new CollideAxisData.CollideResult(true, clip),
                new CollideAxisData.CollideResult(false, 0.0D),
                new ArrayList<>());

        PredVector result =
                CollisionModifier.transformWithCollisions(context(), collide, start, new Vec3(0.0D, clip, 0.0D), null);

        assertEquals(clip, result.y, 1.0E-9D);
    }

    @Test
    public void tinyFloorPenetrationRecoveryDoesNotCommitPosition() {
        // VoxelShape#collideX keeps d2 <= 1e-7 on a downward move, so feet sunk under 1e-7 into a floor clip upward.
        // Entity#move still does not setPos: clipped length squared <= 1e-7, with >= 1e-7 removed by collision.
        double fall = -0.0784000015258789D;
        double clip = 5.0E-8D;
        PredVector start = new PredVector(new Vec3(0.0D, fall, 0.0D));
        CollideAxisData collide = new CollideAxisData(
                new CollideAxisData.CollideResult(false, 0.0D),
                null,
                new CollideAxisData.CollideResult(true, clip),
                new CollideAxisData.CollideResult(false, 0.0D),
                new ArrayList<>());

        PredVector result =
                CollisionModifier.transformWithCollisions(context(), collide, start, new Vec3(0.0D, clip, 0.0D), null);

        assertEquals(0.0D, result.y, 0.0D);
    }

    @Test
    public void tinyCeilingPenetrationRecoveryDoesNotCommitPosition() {
        // VoxelShape#collideX keeps d2 >= -1e-7 on an upward move, so a head sunk under 1e-7 into a ceiling clips down.
        // Entity#move's setPos guard likewise prevents this tiny collided displacement from changing position.
        double rise = 0.41999998688697815D;
        double clip = -5.0E-8D;
        PredVector start = new PredVector(new Vec3(0.0D, rise, 0.0D));
        CollideAxisData collide = new CollideAxisData(
                new CollideAxisData.CollideResult(false, 0.0D),
                new CollideAxisData.CollideResult(true, clip),
                null,
                new CollideAxisData.CollideResult(false, 0.0D),
                new ArrayList<>());

        PredVector result =
                CollisionModifier.transformWithCollisions(context(), collide, start, new Vec3(0.0D, clip, 0.0D), null);

        assertEquals(0.0D, result.y, 0.0D);
    }

    @Test
    public void vehicleMovingLevelKeepsItsHeightOverAPenetratedFloor() {
        // Entity#collideWithShapes moves an axis only when its movement is not 0.
        PredVector start = new PredVector(new Vec3(0.2D, 0.0D, 0.0D));
        CollideAxisData collide = new CollideAxisData(
                new CollideAxisData.CollideResult(false, 0.0D),
                null,
                new CollideAxisData.CollideResult(true, 5.0E-8D),
                new CollideAxisData.CollideResult(false, 0.0D),
                new ArrayList<>());

        PredVector result = CollisionModifier.transformWithCollisions(
                context(new PacketEntity(EntityTypeIds.HORSE, 1)), collide, start, new Vec3(0.2D, 0.0D, 0.0D), null);

        assertEquals(0.0D, result.y, 0.0D);
    }

    @Test
    public void prunedCeilingCubesLeaveEveryPoseFaceUnchanged() {
        Pose[] poses = {Pose.SWIMMING, Pose.CROUCHING, Pose.STANDING};
        double x = 0.5D, y = 64.0D, z = 0.5D;
        double lowestTop = GetBoundingBox.getBoundingBoxFromPosAndSize(x, y, z, 0.6F, Pose.SWIMMING.height).maxY;
        double face = lowestTop - Shapes.EPSILON;
        SimpleCollisionBox ceiling = new VoxelShapeCollisionBox(Shapes.block(), true).offset(0.0D, 66.0D, 0.0D);
        int pruned = 0;
        for (double bottom : new double[] {
            Math.nextDown(Math.nextDown(face)),
            Math.nextDown(face),
            face,
            Math.nextUp(face),
            Math.nextUp(Math.nextUp(face))
        }) {
            VoxelShapeCollisionBox cube = new VoxelShapeCollisionBox(Shapes.block(), true);
            cube.offset(0.0D, bottom, 0.0D);
            if (!cube.isUnitCubeWithBottomAtOrBelow(face)) continue;
            pruned++;
            for (double reach : new double[] {Shapes.EPSILON, 0.42D, 1.5D}) {
                for (Pose pose : poses) {
                    SimpleCollisionBox box = GetBoundingBox.getBoundingBoxFromPosAndSize(x, y, z, 0.6F, pose.height);
                    double full = Collisions.collideAxisEachShape(
                            reach, box, List.of(ceiling, cube), Collisions.Axis.Y, SimpleCollisionBox.AxisEpsilon.JAVA);
                    double kept = Collisions.collideAxisEachShape(
                            reach, box, List.of(ceiling), Collisions.Axis.Y, SimpleCollisionBox.AxisEpsilon.JAVA);
                    assertEquals(Double.doubleToRawLongBits(full), Double.doubleToRawLongBits(kept));
                }
            }
        }
        assertEquals(3, pruned);
    }

    private static SimulationContext context() {
        return context(null);
    }

    @Test
    public void threeGenerationResultPoolKeepsPriorGenerationsIsolatedAndReusesOnWrap() {
        CollisionModifier modifier = new CollisionModifier();
        assertNull(modifier.nextPooledResult());

        modifier.openResultPool(0);
        assertTrue(modifier.hasOpenResultPool());
        CollideAxisData.Reusable g0 = modifier.nextPooledResult();
        g0.reset().combineX(true, 0.25D, 1);
        modifier.closeResultPool();
        assertFalse(modifier.hasOpenResultPool());

        // Second generation (e.g. travelled) leaves generation 0 (lastPrediction) untouched.
        modifier.openResultPool(1);
        CollideAxisData.Reusable g1 = modifier.nextPooledResult();
        assertNotSame(g0, g1);
        g1.reset().combineX(true, -0.5D, -1);
        modifier.closeResultPool();

        // Third generation (e.g. byKeys in the same tick) leaves both generation 0 and 1 untouched.
        modifier.openResultPool(2);
        CollideAxisData.Reusable g2 = modifier.nextPooledResult();
        assertNotSame(g0, g2);
        assertNotSame(g1, g2);
        g2.reset().combineX(false, 0.1D, 0);
        modifier.closeResultPool();

        assertEquals(0.25D, g0.getX().getResult(), 0.0D);
        assertEquals(-0.5D, g1.getX().getResult(), 0.0D);
        assertEquals(0.1D, g2.getX().getResult(), 0.0D);

        // Reopening generation 0 reuses its slot without allocating and leaves generations 1 and 2 intact.
        modifier.openResultPool(0);
        assertSame(g0, modifier.nextPooledResult());
        for (int i = 1; i < 64; i++) assertNotSame(g0, modifier.nextPooledResult());
        assertNull("pool past cap must fall back to unpooled allocation", modifier.nextPooledResult());
        modifier.closeResultPool();
        assertEquals(-0.5D, g1.getX().getResult(), 0.0D);
        assertEquals(0.1D, g2.getX().getResult(), 0.0D);
    }

    @Test
    public void circularInputVecMatchesHandleCircularInputBitForBitAndReturnsPlainVec3() {
        Vec3[] starts = {
            new Vec3(0.0D, -0.0D, 0.0D),
            new Vec3(0.1D, -0.0784D, -0.2D),
            new PredVector(new Vec3(0.1D, -0.0784D, -0.2D)).withY(0.42D, "jump"),
            new PredVector(new Vec3(0.0D, -0.0D, 0.0D))
        };
        Vec3[] ends = {
            new Vec3(0.0D, -0.0D, 0.0D),
            new Vec3(0.1D, 0.5D, -0.2D),
            new Vec3(0.35D, -0.0784D, 0.15D),
            new Vec3(-1.0D, 0.0D, 2.0D)
        };
        double[] radii = {0.0D, 0.05D, 0.1D, 1.0D};
        for (Vec3 start : starts) {
            for (Vec3 end : ends) {
                for (double radius : radii) {
                    Vec3 expected = UncertaintyHelper.handleCircularInput(new PredVector(start), end, radius);
                    Vec3 actual = UncertaintyHelper.circularInputVec(start, end, radius);
                    assertSame(Vec3.class, actual.getClass());
                    assertEquals(Double.doubleToRawLongBits(expected.x), Double.doubleToRawLongBits(actual.x));
                    assertEquals(Double.doubleToRawLongBits(expected.y), Double.doubleToRawLongBits(actual.y));
                    assertEquals(Double.doubleToRawLongBits(expected.z), Double.doubleToRawLongBits(actual.z));
                }
            }
        }
    }

    private static SimulationContext context(PacketEntity vehicle) {
        return new SimulationContext(
                Vec3.ZERO,
                Vec3.ZERO,
                Vec3.ZERO,
                ClientVersion.V_1_21_11,
                null,
                null,
                vehicle,
                0.0F,
                0.0F,
                0.0F,
                0.0F,
                true,
                false,
                false,
                false,
                null,
                0.0F,
                0,
                DesyncStatus.FALSE,
                0,
                0,
                0,
                null,
                false,
                null,
                false,
                null,
                null,
                Pose.STANDING,
                1.0F);
    }
}
