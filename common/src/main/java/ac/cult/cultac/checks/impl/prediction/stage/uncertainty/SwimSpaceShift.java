package ac.cult.cultac.checks.impl.prediction.stage.uncertainty;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.stage.MovementModifiers;
import ac.cult.cultac.checks.impl.prediction.stage.VelocityTransformer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.FluidCurrent;
import ac.cult.cultac.utils.nmsutil.WaterCurrent;

public class SwimSpaceShift implements UncertaintyHandler {
    public static final String REASON = "swim space";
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
            if (VelocityTransformer.jumpsInLiquid(player, context) || start.hasReason(LIQUID_JUMP_REASON)) return start;
            double baseY = applyLivingEntityThresholdBeforeWaterJump(start.y);
            double jump = maxJump(player, context, lastResult, start);
            return start.withY(CultMath.clamp(end.y, baseY, baseY + jump), REASON);
        } else if (context.isSneaking()) {
            double sinkY = sunk(player, context, start.y, carryCutBeforeSink(context, start), start);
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
            if (VelocityTransformer.jumpsInLiquid(player, context) || carrier.hasReason(LIQUID_JUMP_REASON)) return;
            double baseY = applyLivingEntityThresholdBeforeWaterJump(y);
            xyz[1] = CultMath.clamp(endY, baseY, baseY + maxJump(player, context, lastResult, carrier));
        } else if (context.isSneaking()) {
            xyz[1] = CultMath.clamp(endY, y, sunk(player, context, y, carryCutBeforeSink(context, carrier), carrier));
        }
    }

    /**
     * LivingEntity#aiStep adds no jumpInLiquid impulse without jump, nor in a tick that runs jumpFromGround. Preserve the
     * resolved hop or the dragged velocity left by a blocked exit probe.
     */
    private static double maxJump(
            CultPlayer player, SimulationContext context, PredictionResult lastResult, PredVector vector) {
        if (vector.isJump() && !vector.isTickSkip()) return 0.0D;
        // The two bucket worlds already account for the entire difference in Player#travel.
        // A reported no-jump cannot add a fraction of jumpInLiquid before that pull.
        if (player.compensatedWorld.stackedSwimSample(context.getStart())
                && VelocityTransformer.reportsJumping(player, context)
                && !player.packetStateData.knownInput.jump()) return 0.0D;
        return (vector.hasReason(MovementModifiers.FLUID_HOP_REASON)
                        || lastResult != null && lastResult.isBlockedColumnExit())
                        && VelocityTransformer.reportsJumping(player, context)
                        && !player.packetStateData.knownInput.jump()
                ? 0.0D
                : 0.04F;
    }

    /**
     * LivingEntity#goDownInWater's sink from {@code y} plus {@code carry}, then the LivingEntity#aiStep movement threshold
     * after it, without the fluid current, which FluidPush adds. That threshold tests the delta Entity#baseTick has
     * already pushed by the current, so a zeroed delta is the current's opposite here. LivingEntity#aiStep adds
     * jumpInLiquid's impulse in {@code vector}'s lineage after that threshold.
     */
    private static double sunk(
            CultPlayer player, SimulationContext context, double y, double carry, PredVector vector) {
        double jump = vector.additionOfReason(LIQUID_JUMP_REASON).y;
        double sinkY = y - jump + carry - 0.04F;
        double current = currentY(player, context, vector, sinkY);
        return (Math.abs(sinkY + current) < 0.003D ? -current : sinkY) + jump;
    }

    /** The y of the water and lava currents Entity#baseTick adds to the delta {@code vector} carried into this tick. */
    private static double currentY(CultPlayer player, SimulationContext context, PredVector vector, double sinkY) {
        // A water current adds at most 0.014 and a lava current at most 0.007 to an axis.
        if (Math.abs(sinkY) >= 0.003D + 0.014D + 0.007D || context.getStart() == null) return 0.0D;
        if (context.getWorldData().getInFlowingLiquid() != DesyncStatus.TRUE) return 0.0D;
        if (player.isBedrockMovement()) return 0.0D;
        Vec3 velocity = vector.carriedStart();
        if (WaterCurrent.sumsImpulses(player)) {
            Vec3 impulse = WaterCurrent.calculateImpulse(player, context, context.getStart());
            return impulse == null || !Double.isFinite(impulse.y)
                    ? 0.0D
                    : FluidCurrent.pushedImpulse(velocity.x, velocity.z, impulse).y;
        }
        double y = 0.0D;
        Vec3 water = WaterCurrent.calculateWaterCurrent(player, context, context.getStart(), velocity);
        if (water != null && Double.isFinite(water.y)) {
            y += water.y;
            velocity = velocity.add(water);
        }
        Vec3 lava = WaterCurrent.calculateLavaCurrent(player, context, context.getStart(), velocity);
        if (lava != null && Double.isFinite(lava.y)) y += lava.y;
        return y;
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
