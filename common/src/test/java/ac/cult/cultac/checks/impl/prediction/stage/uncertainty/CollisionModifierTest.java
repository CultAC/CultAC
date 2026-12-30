package ac.cult.cultac.checks.impl.prediction.stage.uncertainty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.utils.data.CollideAxisData;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import org.junit.Test;

public class CollisionModifierTest {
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

    private static SimulationContext context() {
        return context(null);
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
