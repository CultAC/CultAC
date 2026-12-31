package ac.cult.cultac.checks.impl.prediction.stage.uncertainty;

import static org.junit.Assert.assertSame;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.utils.data.CollideAxisData;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class ClippedAxisReselectTest {
    private static final double RADIUS = 0.25D;
    private static final double CLIP_X = 0.1D;

    private static final UncertaintyHandler CIRCULAR =
            (player, valid, result, context, last, start, end) -> UncertaintyHelper.handleCircular(start, end, RADIUS);

    @Test
    public void targetOffTheClipKeepsTheTarget() {
        Vec3 target = new Vec3(0.15D, 0.0D, 0.2D);
        ValidMovements valid = selectAndClip(new Vec3(0.3D, 0.0D, 0.0D), target, clippedX(CLIP_X), CIRCULAR);

        assertSame(target, valid.targetPastClippedAxes());
    }

    @Test
    public void startingVelocityShortOfTheClipKeepsTheTarget() {
        Vec3 target = new Vec3(CLIP_X, 0.0D, 0.2D);
        ValidMovements valid = selectAndClip(new Vec3(0.05D, 0.0D, 0.0D), target, clippedX(CLIP_X), CIRCULAR);

        assertSame(target, valid.targetPastClippedAxes());
    }

    @Test
    public void circularStepOnlyOnTheFreeAxisKeepsTheTarget() {
        Vec3 target = new Vec3(CLIP_X, 0.0D, 0.2D);
        ValidMovements valid = selectAndClip(new Vec3(CLIP_X, 0.0D, 0.0D), target, clippedX(CLIP_X), CIRCULAR);

        assertSame(target, valid.targetPastClippedAxes());
    }

    private static ValidMovements selectAndClip(
            Vec3 start, Vec3 target, CollideAxisData collisions, UncertaintyHandler... handlers) {
        ValidMovements valid = validMovements(start, target, handlers);
        valid.computeCollisionIgnoredMovement(null);
        valid.getResult().setCollideAxisData(collisions);
        valid.applyCollisionsToSelectedMovement(null);
        return valid;
    }

    private static ValidMovements validMovements(Vec3 start, Vec3 target, UncertaintyHandler... handlers) {
        PredVector startingVelocity = new PredVector(start);
        PredictionResult result =
                new PredictionResult(null, startingVelocity, context(), target, null, List.of(), List.of());
        return new ValidMovements(startingVelocity, null, result, false, List.of(handlers));
    }

    private static CollideAxisData clippedX(double clip) {
        return new CollideAxisData(
                new CollideAxisData.CollideResult(true, clip),
                null,
                null,
                new CollideAxisData.CollideResult(false, 0.0D),
                new ArrayList<>());
    }

    private static SimulationContext context() {
        return new SimulationContext(
                Vec3.ZERO,
                Vec3.ZERO,
                Vec3.ZERO,
                ClientVersion.V_1_21_11,
                null,
                null,
                null,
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
