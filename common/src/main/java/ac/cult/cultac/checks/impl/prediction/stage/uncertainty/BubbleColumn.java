package ac.cult.cultac.checks.impl.prediction.stage.uncertainty;

import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMovementEngine;
import ac.cult.cultac.checks.impl.prediction.stage.VelocityTransformer;
import ac.cult.cultac.checks.impl.prediction.stage.world.WorldData;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.data.BubbleColumnData;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.data.packetentity.PacketEntityStrider;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;

public class BubbleColumn implements UncertaintyHandler {
    @Override
    public boolean skipsContext(CultPlayer player, SimulationContext context, PredictionResult lastResult) {
        return carriesPush(player, context)
                || lastResult == null
                || !lastResult
                        .getSimulationContext()
                        .getWorldData()
                        .getBubbleColumn()
                        .hasBubbleColumn();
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
        if (carriesPush(player, context)) return start;
        if (beforeElytra(context)) return start;
        return apply(context, lastResult, start, end.y);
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
        if (carriesPush(player, context)) return;
        if (beforeElytra(context)) return;
        xyz[1] = applyY(context, lastResult, xyz[1], liquidJumpY(context, carrier), endY);
    }

    /**
     * Whether the velocity carried out of the last tick holds the push of the columns Entity#applyEffectsFromBlocks
     * found after travel (JavaInsideBlockEffects#resolve).
     */
    static boolean carriesPush(CultPlayer player, SimulationContext context) {
        return !player.isBedrockMovement() && JavaMovementEngine.contextUsesExactEffects(context);
    }

    static boolean beforeElytra(SimulationContext context) {
        return context.getVehicle() == null
                && context.usesFallFlyingMovement()
                && !context.getWorldData().mustBeInLiquid();
    }

    static PredVector apply(SimulationContext context, PredictionResult lastResult, PredVector start, double targetY) {
        return start.withXYZOrSelf(
                start.x, applyY(context, lastResult, start.y, liquidJumpY(context, start), targetY), start.z,
                "bubble column");
    }

    /**
     * The y LivingEntity#jumpInLiquid added to {@code vector} this tick. LivingEntity#aiStep runs it before travel,
     * after the column's push that Entity#applyEffectsFromBlocks stored at the end of the last tick.
     */
    private static double liquidJumpY(SimulationContext context, PredVector vector) {
        if (!context.getVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)) return 0.0D;
        return vector.additionOfReason(VelocityTransformer.LIQUID_JUMP_REASON).y;
    }

    /** The y {@link #apply} moves a start at {@code startY} to. */
    private static double applyY(
            SimulationContext context, PredictionResult lastResult, double startY, double jumpY, double targetY) {
        if (lastResult == null) return startY;

        WorldData lastWorldData = lastResult.getSimulationContext().getWorldData();
        BubbleColumnData bubbleColumnData = lastWorldData.getBubbleColumn();
        if (!bubbleColumnData.hasBubbleColumn()) return startY;

        double increaseAirUp = bubbleColumnData.getUpAir() * 0.1;
        double increaseUp = bubbleColumnData.getUp() * 0.06;
        double decreaseAirDown = bubbleColumnData.getDownAir() * -0.03;
        double decreaseDown = bubbleColumnData.getDown() * -0.03;

        // Vehicles are weird... true to the original code though
        if (context.getVehicle() instanceof PacketEntityHorse
                || context.getVehicle() instanceof PacketEntityStrider
                || (context.getVehicle() != null && EntityTypeUtil.isBoat(context.getVehicle().type))) {
            increaseAirUp *= 2;
            increaseUp *= 2;
            decreaseAirDown *= 2;
            decreaseDown *= 2;
        }

        double bestY = startY;
        // The column pushed the velocity before this tick's liquid jump, so its bounds hold for the y before it.
        double pushedY = startY - jumpY;

        // Downwards velocity can be applied when in an upwards bubble column above 0.7 blocks/tick
        if ((increaseUp != 0 || increaseAirUp != 0) && pushedY > 0.7 * 0.8) {
            bestY = CultMath.clamp(targetY, bestY, 0.7 * 0.8 + jumpY);
        }
        // Upwards velocity can be applied when in a downwards bubble column below -0.3 blocks/tick
        if ((decreaseDown != 0 || decreaseAirDown != 0) && pushedY < -0.3 * 0.8) {
            bestY = CultMath.clamp(targetY, bestY, -0.3 * 0.8 + jumpY);
        }
        // Upwards velocity is applied when in an upwards bubble column up to a certain limit
        double totalUp = Math.min(pushedY + increaseUp + increaseAirUp, increaseAirUp > 0 ? 1.8 : 0.7) + jumpY;
        bestY = CultMath.clamp(targetY, bestY, totalUp);
        // Downwards velocity is applied when in a downwards bubble column up to a certain limit
        double totalDown =
                Math.max(pushedY + decreaseDown + decreaseAirDown, decreaseAirDown < 0 ? -0.9 : -0.3) + jumpY;
        bestY = CultMath.clamp(targetY, bestY, totalDown);

        return bestY;
    }
}
