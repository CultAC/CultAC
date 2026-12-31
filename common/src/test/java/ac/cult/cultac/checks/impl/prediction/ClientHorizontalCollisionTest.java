package ac.cult.cultac.checks.impl.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.MovementTrace;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ValidMovements;
import ac.cult.cultac.utils.data.CollideAxisData;
import ac.cult.cultac.utils.data.CollideAxisData.CollideResult;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * LocalPlayer#shouldStopRunSprinting stops sprinting on {@code horizontalCollision && !minorHorizontalCollision}, and
 * Entity#move takes the minor flag from LocalPlayer#isHorizontalCollisionMinor: the angle between the key input and
 * the collided movement is below 8 degrees.
 */
public class ClientHorizontalCollisionTest {
    private static final float SPRINT_SPEED = 0.13F;

    @Test
    void aBlockedMoveCannotBeToldFromANegligibleInput() {
        // A fully blocked move is never minor, but an input too short to pass the wall's tolerance does not collide.
        assertNotEquals(DesyncStatus.TRUE, classify(0, Vec3.ZERO, Vec3.ZERO, wallAtPositiveZ()));
        assertNotEquals(
                DesyncStatus.TRUE, classify(0, new Vec3(0, 0, 0.2), new Vec3(0, 0, 0.05), wallAtPositiveZ(0.05)));
    }

    @Test
    void slidingAlongAWallMoreThan8DegreesFromTheInputIsHard() {
        // Facing yaw 80, W points 10 degrees off the -X slide, so pushing into the wall stops the sprint.
        Vec3 slide = new Vec3(-0.2, 0, 0);
        Vec3 attempted = slide.add(input(80, 0, 1, 0.13));
        assertEquals(DesyncStatus.TRUE, classify(80, slide, new Vec3(attempted.x, 0, 0), wallAtPositiveZ()));
    }

    @Test
    void anInputThatOnlyTheWallAbsorbedCannotBeTold() {
        // At yaw 0, W into the wall moves exactly like no input at all, which does not collide.
        assertEquals(DesyncStatus.UNKNOWN, classify(0, new Vec3(0.25, 0, 0), new Vec3(0.25, 0, 0), wallAtPositiveZ()));
    }

    public static Vec3 input(float yaw, int strafe, int forward, double length) {
        double radians = yaw * (Math.PI / 180.0);
        double norm = Math.sqrt(strafe * strafe + forward * forward);
        return new Vec3(
                (strafe * Math.cos(radians) - forward * Math.sin(radians)) / norm * length,
                0,
                (forward * Math.cos(radians) + strafe * Math.sin(radians)) / norm * length);
    }

    public static CollideAxisData wallAtPositiveZ() {
        return wallAtPositiveZ(0);
    }

    static CollideAxisData wallAtPositiveZ(double flushZ) {
        return collide(new CollideResult(false, 1, 0), new CollideResult(true, flushZ, 1));
    }

    public static CollideAxisData collide(CollideResult x, CollideResult z) {
        return new CollideAxisData(x, new CollideResult(false, 0), new CollideResult(false, 0), z, List.of());
    }

    public static PredictionResult result(float yaw, Vec3 attemptedMomentum, Vec3 target, CollideAxisData collide) {
        PredVector position = new PredVector(attemptedMomentum);
        return result(
                yaw,
                new MovementTrace(position, Vec3.ZERO, Vec3.ZERO, attemptedMomentum, attemptedMomentum),
                target,
                collide,
                null);
    }

    static PredictionResult result(
            float yaw, MovementTrace trace, Vec3 target, CollideAxisData collide, Vec3 stuckSpeed) {
        SimulationContext context = mock(SimulationContext.class);
        doReturn(yaw).when(context).getXRot();
        doReturn(SPRINT_SPEED * 1.3D).when(context).getHorizontalInputRadius(any(), any());
        doReturn(stuckSpeed).when(context).getLastStuckSpeed();
        ValidMovements valid = mock(ValidMovements.class);
        doReturn(trace).when(valid).getClosestTrace();
        PredictionResult result =
                new PredictionResult(null, new PredVector(Vec3.ZERO), context, target, null, List.of(), List.of());
        result.setValidMovements(valid);
        result.setCollideAxisData(collide);
        return result;
    }

    private static DesyncStatus classify(float yaw, Vec3 attemptedMomentum, Vec3 target, CollideAxisData collide) {
        return ClientHorizontalCollision.hard(result(yaw, attemptedMomentum, target, collide));
    }
}
