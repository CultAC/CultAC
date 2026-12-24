package ac.cult.cultac.checks.impl.prediction.pipeline.java;

import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.stage.VelocityTransformer;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.BoatTransform;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ElytraTransform;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.Ladder;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.MovementTrace;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.SneakEdgeBackoff;

/**
 * The part of a deltaMovement that only earlier flagged reports explain, through a client tick: each step that is not a
 * plain addition runs on the travel's own velocity and on that velocity without the part, and the part becomes the
 * difference of the two.
 */
public final class JavaCarriedDifference {
    private JavaCarriedDifference() {}

    /** What {@code carried} is in the deltaMovement {@code result}'s travel hands Entity#move. */
    public static Vec3 beforeMove(CultPlayer player, PredictionResult result, Vec3 carried) {
        PredVector start = result.getInitialStartingVel();
        SimulationContext context = result.getSimulationContext();
        // Player#causeExtraKnockback damps X and Z, then the entities ticking before the player write its velocity.
        double slowed = Math.pow(0.6D, start.getAttackSlows());
        Vec3 difference = carried.multiply(slowed, 1.0D, slowed).scale(JavaEntityVelocityTicks.keptBeforeTravel(start));
        if (context.getVehicle() != null && context.getVehicle().isBoat())
            return BoatTransform.afterFloatBoat(player, result, difference);
        if (start.hasReason(VelocityTransformer.CAMEL_REFUSAL_REASON)) difference = new Vec3(0.0D, difference.y, 0.0D);
        Vec3 pushedOut = start.additionOfReason(VelocityTransformer.PUSH_OUT_REASON);
        if (pushedOut.x != 0.0D) difference = new Vec3(0.0D, difference.y, difference.z);
        if (pushedOut.z != 0.0D) difference = new Vec3(difference.x, difference.y, 0.0D);
        difference = afterMovementThreshold(start, context, difference);
        if (start.isJump()) difference = new Vec3(difference.x, 0.0D, difference.z);
        if (difference.equals(Vec3.ZERO)
                || !context.usesFallFlyingMovement()
                || context.getWorldData().isInLiquid()) return difference;
        return ElytraTransform.glideDifference(player, context, result, start, difference);
    }

    /** LivingEntity#aiStep's cutoff, which runs before jumpFromGround's sprint boost and moveRelative's input. */
    private static Vec3 afterMovementThreshold(PredVector start, SimulationContext context, Vec3 difference) {
        Vec3 before = start;
        if (start.hasReason(VelocityTransformer.THRESHOLD_REASON)) {
            before = start.vectorBeforeFirstReason(VelocityTransformer.THRESHOLD_REASON);
        } else {
            before = before.subtract(start.additionOfReason(VelocityTransformer.SPRINT_JUMP_REASON));
            if (start.hasTravelInput()) before = before.subtract(start.getTravelInput());
        }
        return threshold(before, context).subtract(threshold(before.subtract(difference), context));
    }

    private static Vec3 threshold(Vec3 velocity, SimulationContext context) {
        return VelocityTransformer.applyMovementThreshold(
                new PredVector(velocity), context.getVersion(), context.getVehicle() == null);
    }

    /**
     * Where {@code result}'s move ends without {@code difference}, its {@link #beforeMove} part: the climbable clamp and
     * the edge backoff run again, and an axis that collided stops at the same collider or short of it.
     */
    public static Vec3 moveWithout(CultPlayer player, PredictionResult result, Vec3 difference) {
        Vec3 predicted = result.getLegacyLikePredictionVector();
        MovementTrace trace = result.getValidMovements().getClosestTrace();
        SimulationContext context = result.getSimulationContext();
        Vec3 delta = trace.preCollisionVelocity();
        if (trace.position().hasReason(Ladder.CLAMP_REASON)) {
            Vec3 climbing = trace.position().vectorBeforeFirstReason(Ladder.CLAMP_REASON);
            delta = Ladder.handleOnClimbable(player, context, climbing);
            difference = delta.subtract(Ladder.handleOnClimbable(player, context, climbing.subtract(difference)));
        }
        if (!(result.getCollideAxisData() instanceof JavaMoveCollision move)) return predicted.subtract(difference);
        Vec3 stuck = trace.position().collisionStuckSpeedMultiplier(context);
        if (stuck == null) stuck = new Vec3(1.0D, 1.0D, 1.0D);
        Vec3 attempted = JavaMoveCollision.unscale(move.attempted(), stuck);
        Vec3 without = attempted.subtract(difference);
        if (context.isSneaking()
                && trace.passAfterTravel() == null
                && (attempted.x != delta.x || attempted.z != delta.z)) {
            Vec3 shorter = delta.subtract(difference).multiply(stuck);
            without = JavaMoveCollision.unscale(SneakEdgeBackoff.travelMovement(player, result, shorter), stuck);
        }
        return new Vec3(
                end(move.collidedX(), attempted.x, without.x, predicted.x),
                end(move.verticalCollision(), attempted.y, without.y, predicted.y),
                end(move.collidedZ(), attempted.z, without.z, predicted.z));
    }

    /** Where an axis that ended at {@code end} ends when it attempts {@code without} in place of {@code attempted}. */
    private static double end(boolean collided, double attempted, double without, double end) {
        if (!collided) return end - (attempted - without);
        // Entity#collide's step up ends an axis against its attempt, wherever the attempt went.
        if (attempted == without || attempted < 0 && end > 0) return end;
        return end < 0 || end == 0 && attempted < 0 ? Math.max(without, end) : Math.min(without, end);
    }
}
