package ac.cult.cultac.checks.impl.prediction.checks;

import ac.cult.cultac.bedrock.prediction.BedrockPredictionResult;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMovementEngine;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.EntityWorldCollisions;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.MovementTrace;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Collisions;
import java.util.ArrayList;
import java.util.List;

// Validates steps against Entity#collide's collision-derived candidates.
final class VanillaStepProof {
    private static final double STEP_Y_MATCH_EPSILON = 1.0E-5D;
    private static final double AXIS_SAMPLE_EPSILON = 1.0E-9D;
    private static final List<Collisions.Axis> Z_BEFORE_X =
            List.of(Collisions.Axis.Y, Collisions.Axis.Z, Collisions.Axis.X);
    private static final List<Collisions.Axis> X_BEFORE_Z =
            List.of(Collisions.Axis.Y, Collisions.Axis.X, Collisions.Axis.Z);

    boolean isInvalidStep(CultPlayer player, PredictionResult result, PredictionResult lastResult) {
        if (!needsStepProof(player, result)) {
            return false;
        }
        if (result.getProfileResult(BedrockPredictionResult.class) != null) {
            return false;
        }

        return !hasSourceProvenStepCandidate(player, result, lastResult);
    }

    // Modern stepping can move beyond the shape that grounded the player.
    boolean canStandAtDestination(CultPlayer player, PredictionResult result, PredictionResult lastResult) {
        return standsOnUnknownCollision(player, result)
                || hasCollisionDirectlyBelowDestination(player, result)
                || (result.getValidMovements().isCanStep()
                        && hasSourceProvenStepCandidate(player, result, lastResult));
    }

    private boolean needsStepProof(CultPlayer player, PredictionResult result) {
        if (!result.getValidMovements().isCanStep()) {
            return false;
        }

        return true;
    }

    private boolean hasUnknownCollisionAtDestination(PredictionResult result) {
        SimpleCollisionBox extent = null;
        for (SimpleCollisionBox box : result.getCollideAxisData().getUnknown()) {
            if (extent == null) extent = result.getSimulationContext().getToMaximumExtent();
            if (box.isIntersected(extent)) {
                return true;
            }
        }
        return false;
    }

    private boolean standsOnUnknownCollision(CultPlayer player, PredictionResult result) {
        if (!(result.getCollideAxisData() instanceof EntityWorldCollisions worlds)) {
            return hasUnknownCollisionAtDestination(result);
        }
        SimpleCollisionBox destination = result.getSimulationContext().getToCubeCollision();
        for (List<SimpleCollisionBox> colliders : worlds.colliders()) {
            if (anyDirectlyBelow(colliders, destination)) return true;
        }
        return false;
    }

    private boolean hasCollisionDirectlyBelowDestination(CultPlayer player, PredictionResult result) {
        return memo(player)
                .collidesDirectlyBelow(player, result.getSimulationContext().getToCubeCollision());
    }

    private static boolean anyDirectlyBelow(List<SimpleCollisionBox> colliders, SimpleCollisionBox box) {
        double probe = -SimpleCollisionBox.COLLISION_EPSILON;
        for (int i = 0; i < colliders.size(); i++) {
            if (colliders.get(i).collideY(box, probe, SimpleCollisionBox.AxisEpsilon.JAVA) != probe) return true;
        }
        return false;
    }

    private static StepCollisionMemo memo(CultPlayer player) {
        return player.checkManager.getSimulationProcessor().getStepCollisionMemo();
    }

    private boolean hasSourceProvenStepCandidate(
            CultPlayer player, PredictionResult result, PredictionResult lastResult) {
        Boolean proven = result.getSourceProvenStep();
        if (proven == null) {
            proven = proveSourceStep(player, result, lastResult);
            result.setSourceProvenStep(proven);
        }
        return proven;
    }

    private boolean proveSourceStep(CultPlayer player, PredictionResult result, PredictionResult lastResult) {
        TravelInputMovements withInput = new TravelInputMovements(player, result, lastResult);
        if (!(result.getCollideAxisData() instanceof EntityWorldCollisions worlds)) {
            Vec3 shove = computedShove(player, result);
            if (shove != null) {
                return stepsFrom(player, result, shove) || proveSourceStep(player, result, List.of(), true, withInput);
            }
            return proveSourceStep(player, result, List.of(), !hasUnknownCollisionAtDestination(result), withInput)
                    || steppedBeforePistonPush(player, result, lastResult);
        }
        // The client collides with each entity at the one position it holds it.
        for (List<SimpleCollisionBox> colliders : worlds.colliders()) {
            if (proveSourceStep(player, result, colliders, true, withInput)) return true;
        }
        return false;
    }

    /**
     * From 26.3 Minecraft#tick runs block entities after travel. An upward push adds to the step height.
     * A sideways push can take the player back off the step before sendChanges. A falling travel can rise
     * only by stepping, so the reported rise must still be positive after subtracting the push.
     * Require the collision and the following push to reproduce both the packet end and the selected displacement.
     */
    private static boolean steppedBeforePistonPush(
            CultPlayer player, PredictionResult result, PredictionResult lastResult) {
        Vec3 pushed = result.getPositionOnlyDelta();
        if (pushed.y < 0.0D
                || pushed.lengthSqr() == 0.0D
                || result.getTarget().y - pushed.y <= STEP_Y_MATCH_EPSILON
                || result.getSimulationContext().isOnGround()
                || !result.getSimulationContext().getLastStuckSpeed().equals(new Vec3(1.0D, 1.0D, 1.0D))) return false;
        MovementTrace trace = result.getValidMovements().getClosestTrace();
        if (trace == null || trace.preCollisionMovement() == null || trace.preCollisionMovement().y >= 0.0D)
            return false;
        var shove = JavaMovementEngine.pistonShoveAfterTravel(player, result, lastResult);
        return shove != null
                && !shove.onGround()
                && shove.movement().distanceToSqr(pushed) < STEP_Y_MATCH_EPSILON * STEP_Y_MATCH_EPSILON;
    }

    /** The piston pass computed before this move, null when there is none or a stuck multiplier scales the move. */
    private static Vec3 computedShove(CultPlayer player, PredictionResult result) {
        SimulationContext context = result.getSimulationContext();
        return player.compensatedWorld == null
                        || context.getVehicle() != null
                        || player.compensatedWorld.pistons.mayHaveMetEntity(context.getStart())
                        || !context.getLastStuckSpeed().equals(new Vec3(1.0D, 1.0D, 1.0D))
                ? null
                : player.compensatedWorld.pistons.unreportedMovement(context.getStart());
    }

    /** Whether Entity#collide steps the travel up to the reported end from where {@code shove} left the box. */
    private static boolean stepsFrom(CultPlayer player, PredictionResult result, Vec3 shove) {
        SimulationContext context = result.getSimulationContext();
        SimpleCollisionBox shoved = context.getFromActualPose().offset(shove.x, shove.y, shove.z);
        Vec3 travel = result.getTarget().subtract(shove);
        Vec3 moved = Collisions.collide(
                player, shoved, travel.x, result.getInitialStartingVel().y, travel.z, false);
        return Math.abs(moved.y - travel.y) <= STEP_Y_MATCH_EPSILON;
    }

    /**
     * The selected movement before Entity#move plus each addition LivingEntity#moveRelative gives it from the
     * reported keys: the delta Entity#collide steps with. Empty when the tick's state leaves the input undecided.
     * Built on first use and kept for every collider set of the same result.
     */
    private static final class TravelInputMovements {
        private final CultPlayer player;
        private final PredictionResult result;
        private final PredictionResult lastResult;
        private List<Vec3> movements;

        TravelInputMovements(CultPlayer player, PredictionResult result, PredictionResult lastResult) {
            this.player = player;
            this.result = result;
            this.lastResult = lastResult;
        }

        List<Vec3> get() {
            if (movements == null) movements = build();
            return movements;
        }

        private List<Vec3> build() {
            MovementTrace trace = result.getValidMovements().getClosestTrace();
            if (trace == null
                    || trace.preCollisionMovement() == null
                    || trace.collisionBaseOffset().lengthSqr() > 1.0E-14) return List.of();
            List<Vec3> inputs = ReportedKeyInput.travelInputs(player, result, lastResult);
            if (inputs == null) return List.of();
            List<Vec3> built = new ArrayList<>(inputs.size());
            for (Vec3 input : inputs) built.add(trace.preCollisionMovement().add(input));
            return built;
        }
    }

    private boolean proveSourceStep(
            CultPlayer player,
            PredictionResult result,
            List<SimpleCollisionBox> colliders,
            boolean selectable,
            TravelInputMovements withInput) {
        boolean requireSelectedStep = selectable
                && !hasCollisionDirectlyBelowDestination(player, result)
                && !anyDirectlyBelow(colliders, result.getSimulationContext().getToCubeCollision());
        Vec3 target = result.getTarget();
        double desiredY = result.getInitialStartingVel().y;
        SimpleCollisionBox pose = new SimpleCollisionBox();
        if (collidesToAcceptedY(player, result, target.x, desiredY, target.z, requireSelectedStep, colliders, pose)) {
            return true;
        }
        List<Vec3> movements = withInput.get();
        for (int i = 0; i < movements.size(); i++) {
            Vec3 movement = movements.get(i);
            if (collidesToAcceptedY(
                    player, result, movement.x, movement.y, movement.z, requireSelectedStep, colliders, pose)) {
                return true;
            }
        }

        SimpleCollisionBox attempted = result.getValidMovements().getCollisionIgnoredMaxStartingVelExtents();
        if (attempted == null) {
            return false;
        }

        double[] candidateX = axisSamples(target.x, attempted.minX, attempted.maxX);
        double[] candidateY =
                axisSamples(target.y, Math.min(desiredY, attempted.minY), Math.max(desiredY, attempted.maxY));
        double[] candidateZ = axisSamples(target.z, attempted.minZ, attempted.maxZ);
        for (double desiredX : candidateX) {
            for (double stepDesiredY : candidateY) {
                for (double desiredZ : candidateZ) {
                    if (collidesToAcceptedY(
                            player, result, desiredX, stepDesiredY, desiredZ, requireSelectedStep, colliders, pose)) {
                        return true;
                    }
                }
            }
        }

        return false;
    }

    private boolean collidesToAcceptedY(
            CultPlayer player,
            PredictionResult result,
            double desiredX,
            double desiredY,
            double desiredZ,
            boolean requireSelectedStep,
            List<SimpleCollisionBox> colliders,
            SimpleCollisionBox pose) {
        // Entity#move scales the delta by the stuck speed before Entity#collide; the target and desired axes are
        // divided by it.
        Vec3 stuck = result.getSimulationContext().getLastStuckSpeed();
        desiredX *= stuck.x;
        desiredY *= stuck.y;
        desiredZ *= stuck.z;
        List<Collisions.Axis> order =
                requireSelectedStep ? (Math.abs(desiredX) < Math.abs(desiredZ) ? Z_BEFORE_X : X_BEFORE_Z) : null;
        Vec3 collidedMovement;
        Vec3 collisionWithoutStep = null;
        if (order != null && !player.isBedrockMovement()) {
            boolean onGroundForStep =
                    result.getSimulationContext().getLastOnGround().determineOptimistically();
            Collisions.SteppedCollision collision = colliders.isEmpty()
                    ? memo(player)
                            .steppedCollision(
                                    player,
                                    result.getSimulationContext().getFromActualPose(pose),
                                    desiredX,
                                    desiredY,
                                    desiredZ,
                                    order,
                                    onGroundForStep)
                    : Collisions.collideWithStepComparison(
                            player,
                            result.getSimulationContext().getFromActualPose(pose),
                            desiredX,
                            desiredY,
                            desiredZ,
                            order,
                            colliders,
                            onGroundForStep);
            collidedMovement = collision.movement();
            collisionWithoutStep = collision.withoutStep();
        } else {
            collidedMovement = collideLikeClient(
                    player,
                    result,
                    result.getSimulationContext().getFromActualPose(pose),
                    desiredX,
                    desiredY,
                    desiredZ,
                    order,
                    true,
                    colliders);
        }
        if (Math.abs(collidedMovement.y - result.getTarget().y * stuck.y) > STEP_Y_MATCH_EPSILON) {
            return false;
        }
        if (!requireSelectedStep) {
            return true;
        }
        if (result.getSimulationContext().isOnGround() && (desiredY >= 0.0D || collidedMovement.y == desiredY)) {
            return false;
        }

        if (collisionWithoutStep == null) {
            collisionWithoutStep = collideLikeClient(
                    player,
                    result,
                    result.getSimulationContext().getFromActualPose(pose),
                    desiredX,
                    desiredY,
                    desiredZ,
                    order,
                    false,
                    colliders);
        }
        return Collisions.getHorizontalDistanceSqr(collidedMovement)
                > Collisions.getHorizontalDistanceSqr(collisionWithoutStep);
    }

    private double[] axisSamples(double packetDelta, double minAttemptedDelta, double maxAttemptedDelta) {
        if (Math.abs(maxAttemptedDelta - minAttemptedDelta) <= AXIS_SAMPLE_EPSILON) {
            if (Math.abs(packetDelta - minAttemptedDelta) <= AXIS_SAMPLE_EPSILON) {
                return new double[] {packetDelta};
            }
            return new double[] {packetDelta, minAttemptedDelta};
        }
        if (Math.abs(packetDelta - minAttemptedDelta) <= AXIS_SAMPLE_EPSILON) {
            return new double[] {packetDelta, maxAttemptedDelta};
        }
        if (Math.abs(packetDelta - maxAttemptedDelta) <= AXIS_SAMPLE_EPSILON) {
            return new double[] {packetDelta, minAttemptedDelta};
        }
        return new double[] {packetDelta, minAttemptedDelta, maxAttemptedDelta};
    }

    private Vec3 collideLikeClient(
            CultPlayer player,
            PredictionResult result,
            SimpleCollisionBox box,
            double desiredX,
            double desiredY,
            double desiredZ,
            List<Collisions.Axis> order,
            boolean allowStepping,
            List<SimpleCollisionBox> colliders) {
        if (order == null) {
            return Collisions.collideWithAdditionalCollisionBoxes(
                    player,
                    box,
                    desiredX,
                    desiredY,
                    desiredZ,
                    colliders,
                    result.getSimulationContext().getLastOnGround().determineOptimistically());
        }

        return Collisions.collideWithAdditionalCollisionBoxes(
                player,
                box,
                desiredX,
                desiredY,
                desiredZ,
                order,
                allowStepping,
                colliders,
                result.getSimulationContext().getLastOnGround().determineOptimistically());
    }
}
