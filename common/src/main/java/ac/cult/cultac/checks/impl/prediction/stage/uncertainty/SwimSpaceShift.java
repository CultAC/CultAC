package ac.cult.cultac.checks.impl.prediction.stage.uncertainty;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.stage.VelocityTransformer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;

public class SwimSpaceShift implements UncertaintyHandler {
    private static final String THRESHOLD_REASON = "Inertia threshold";
    private static final String LIQUID_JUMP_REASON = "LivingEntity#jumpInLiquid";

    @Override
    public boolean skipsContext(CultPlayer player, SimulationContext context, PredictionResult lastResult) {
        return !context.getWorldData().maybeInLiquid() || context.getVehicle() != null;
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
        if (!result.getSimulationContext().getWorldData().maybeInLiquid()) return start;
        if (context.getVehicle() != null) return start;

        if (end.y - start.y > 0) {
            if (VelocityTransformer.jumpsInLiquid(player, context)) return start;
            double baseY = applyLivingEntityThresholdBeforeWaterJump(start.y);
            return start.withY(CultMath.clamp(end.y, baseY, baseY + 0.04F), "swim space");
        } else if (context.isSneaking()) {
            double sinkY = sunk(start.y, carryCutBeforeSink(context, start), start);
            return start.withY(CultMath.clamp(end.y, start.y, sinkY), "swim sneak");
        }

        return start;
    }

    @Override
    public void positionInto(
            double[] xyz,
            CultPlayer player,
            ValidMovements valid,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastResult,
            PredVector carrier,
            double endX,
            double endY,
            double endZ) {
        if (!result.getSimulationContext().getWorldData().maybeInLiquid()) return;
        if (context.getVehicle() != null) return;

        double y = xyz[1];
        if (endY - y > 0) {
            if (VelocityTransformer.jumpsInLiquid(player, context)) return;
            double baseY = applyLivingEntityThresholdBeforeWaterJump(y);
            xyz[1] = CultMath.clamp(endY, baseY, baseY + 0.04F);
        } else if (context.isSneaking()) {
            xyz[1] = CultMath.clamp(endY, y, sunk(y, carryCutBeforeSink(context, carrier), carrier));
        }
    }

    /**
     * LivingEntity#goDownInWater's sink from {@code y} plus {@code carry}, then the LivingEntity#aiStep movement threshold
     * after it. LivingEntity#aiStep adds jumpInLiquid's impulse in {@code vector}'s lineage after that threshold.
     */
    private static double sunk(double y, double carry, PredVector vector) {
        double jump = vector.additionOfReason(LIQUID_JUMP_REASON).y;
        double sinkY = y - jump + carry - 0.04F;
        return (Math.abs(sinkY) < 0.003D ? 0.0D : sinkY) + jump;
    }

    /**
     * The y that LivingEntity#aiStep's movement threshold zeroed in {@code vector}'s lineage. LocalPlayer#aiStep runs
     * goDownInWater before that threshold, so a sinking tick in water keeps it.
     */
    private static double carryCutBeforeSink(SimulationContext context, PredVector vector) {
        if (context.getWorldData().getInWater() == DesyncStatus.FALSE) return 0.0D;
        PredVector threshold = vector.latestWithReason(THRESHOLD_REASON);
        return threshold == null ? 0.0D : vector.vectorBeforeFirstReason(THRESHOLD_REASON).y - threshold.y;
    }

    private double applyLivingEntityThresholdBeforeWaterJump(double y) {
        // MCP-Reborn Entity#onAboveBubbleColumn/onInsideBubbleColumn mutates deltaMovement
        // after travel. On the next tick, LivingEntity#aiStep zeroes |deltaY| < 0.003
        // before LivingEntity#jumpInLiquid adds the 0.04 water jump impulse.
        if (Math.abs(y) < 0.003D) {
            return 0.0D;
        }
        return y;
    }
}
