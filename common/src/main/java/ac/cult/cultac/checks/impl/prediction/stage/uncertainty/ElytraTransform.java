package ac.cult.cultac.checks.impl.prediction.stage.uncertainty;

import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMovementMath;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaVelocityRange;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.math.Vector3dm;
import ac.cult.cultac.utils.nmsutil.ReachUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

public class ElytraTransform implements UncertaintyHandler {
    /** Holds for a start trace, whose pre-collision velocity is its position: the pipeline runs this first. */
    @Override
    public boolean skipsContext(CultPlayer player, SimulationContext context, PredictionResult lastResult) {
        return !context.usesFallFlyingMovement() || context.getWorldData().isInLiquid();
    }

    @Override
    public MovementTrace handleMovementTrace(
            CultPlayer player,
            ValidMovements valid,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastResult,
            MovementTrace trace,
            Vec3 end) {
        PredVector velocity = handleUncertainty(player, valid, result, context, lastResult, trace.position(), end);
        // LivingEntity#travelFallFlying stores this velocity before Entity#move.
        // Collision clipping changes displacement; restitution reads the stored velocity.
        return trace.withPosition(velocity).withPreCollisionVelocity(velocity);
    }

    @Override
    public PredVector handleUncertainty(
            CultPlayer player,
            ValidMovements valid,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastResult,
            PredVector start,
            Vec3 end) {
        if (!context.usesFallFlyingMovement() || context.getWorldData().isInLiquid()) return start;
        Candidate candidate = start.firstInLineage(Candidate.class);
        double gravity =
                candidate == null ? result.getPossibleGravity(start.y, start.y).getFirst() : candidate.gravity;
        Vec3 movement =
                JavaMovementMath.calculate(player, start, () -> transformElytra(player, context, start, gravity));
        // Gliding turns vertical speed into horizontal: a carried range maps through the same glide.
        UnaryOperator<Vec3> glide = velocity ->
                JavaMovementMath.calculate(player, start, () -> transformElytra(player, context, velocity, gravity));
        PredVector glided = start.with(movement, "elytra");
        // A sample at a collision or an edge inside the range: the glide moves where the move meets it.
        PredVector atSwitch = JavaVelocityRange.atSwitch(player, context, start, glided, glide);
        return atSwitch != null ? atSwitch : JavaVelocityRange.mapped(start, glided, glide);
    }

    /** What {@code difference}, a part of {@code start}, is in the velocity the glide turns {@code start} into. */
    public static Vec3 glideDifference(
            CultPlayer player, SimulationContext context, PredictionResult result, PredVector start, Vec3 difference) {
        Candidate candidate = start.firstInLineage(Candidate.class);
        double gravity =
                candidate == null ? result.getPossibleGravity(start.y, start.y).getFirst() : candidate.gravity;
        var elytra = new ElytraTransform();
        return JavaMovementMath.calculate(
                player,
                start,
                () -> elytra.transformElytra(player, context, start, gravity)
                        .subtract(elytra.transformElytra(player, context, start.subtract(difference), gravity)));
    }

    /**
     * The glide of a ranged {@link #candidates} start, ranged over the glide of its range; null for a start without a
     * range or a glide gravity.
     */
    public static PredVector glidedRange(CultPlayer player, SimulationContext context, PredVector start) {
        Candidate candidate = start.firstInLineage(Candidate.class);
        if (candidate == null || start.getVelocityRange() == null) return null;
        var elytra = new ElytraTransform();
        UnaryOperator<Vec3> glide = velocity -> JavaMovementMath.calculate(
                player, start, () -> elytra.transformElytra(player, context, velocity, candidate.gravity));
        return JavaVelocityRange.mapped(start, start.with(glide.apply(start), "elytra"), glide);
    }

    /**
     * Each concrete gravity choice gets its own forward collision result. LivingEntity#getEffectiveGravity reads the
     * deltaMovement updateFallFlyingMovement starts from, so a carried range spanning zero glides on both gravities.
     */
    public static List<PredVector> candidates(SimulationContext context, List<PredVector> velocities) {
        if (!context.usesFallFlyingMovement() || context.getWorldData().isInLiquid()) return velocities;
        var actor = context.getEntities().getEntityInControl();
        double normal = actor.hasGravity ? actor.gravity : 0.0D;
        boolean slow = actor.hasGravity && context.getEntities().getSlowFallingAmplifier() != null;
        var candidates = new ArrayList<PredVector>(velocities.size() * 2);
        for (PredVector velocity : velocities) {
            if (!slow) {
                candidates.add(new Candidate(velocity, normal));
                continue;
            }
            for (PredVector part : JavaVelocityRange.splitAtFalling(velocity))
                candidates.add(new Candidate(part, part.y <= 0.0D ? Math.min(normal, 0.01D) : normal));
        }
        return candidates;
    }

    private static final class Candidate extends PredVector {
        private final double gravity;

        private Candidate(PredVector velocity, double gravity) {
            super(velocity, velocity, "glide gravity " + gravity);
            this.gravity = gravity;
        }
    }

    public Vec3 transformElytra(CultPlayer player, SimulationContext context, Vec3 start, double gravity) {
        // MCP-Reborn LivingEntity#updateFallFlyingMovement reads getLookAngle()
        // and getXRot() from the entity state being ticked. In Cult that state
        // is the packet-local SimulationContext, not mutable CultPlayer fields
        // that may already have advanced while candidate vectors are replayed.
        Vector3dm currentLook = ReachUtils.getLook(player, context.getXRot(), context.getYRot());
        return getElytraMovement(player, start, currentLook, context.getYRot(), gravity);
    }

    public static Vec3 getElytraMovement(
            CultPlayer player, Vec3 vector, Vector3dm lookVector, float pitch, double gravity) {
        float yRotRadians = pitch * 0.017453292F;
        double horizontalLookLength =
                Math.sqrt(lookVector.getX() * lookVector.getX() + lookVector.getZ() * lookVector.getZ());
        double velocityHorizLength = new Vec3(vector.x, 0, vector.z).length();
        double length = lookVector.length();

        double vertCosRotation = Math.cos(yRotRadians);
        // Modern clients retain this intermediate as a double. Casting it back
        // to float here produces measurable 1.20.2+ glide drift.
        vertCosRotation = vertCosRotation * vertCosRotation * Math.min(1.0D, length / 0.4D);

        vector = vector.add(new Vec3(0.0D, gravity * (-1.0D + vertCosRotation * 0.75D), 0.0D));

        // Handle slowing the player down when falling
        if (vector.y < 0.0D && horizontalLookLength > 0.0D) {
            double d5 = vector.y * -0.1D * vertCosRotation;
            vector = vector.add(new Vec3(
                    lookVector.getX() * d5 / horizontalLookLength, d5, lookVector.getZ() * d5 / horizontalLookLength));
        }

        // Handle accelerating the player when they are looking down
        if (yRotRadians < 0.0F && horizontalLookLength > 0.0D) {
            double d5 = velocityHorizLength * (double) (-player.trigHandler.clientSin(yRotRadians)) * 0.04D;
            vector = vector.add(new Vec3(
                    -lookVector.getX() * d5 / horizontalLookLength,
                    d5 * 3.2D,
                    -lookVector.getZ() * d5 / horizontalLookLength));
        }

        // Handle accelerating the player sideways
        if (horizontalLookLength > 0) {
            vector = vector.add(new Vec3(
                    (lookVector.getX() / horizontalLookLength * velocityHorizLength - vector.x) * 0.1D,
                    0.0D,
                    (lookVector.getZ() / horizontalLookLength * velocityHorizLength - vector.z) * 0.1D));
        }

        return vector.multiply(0.99F, 0.98F, 0.99F);
    }
}
