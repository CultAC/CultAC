package ac.cult.cultac.checks.impl.prediction.stage.uncertainty;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ReachUtils;
import ac.cult.cultac.utils.nmsutil.SneakEdgeBackoff;

public class AquaticUpdateSwim implements UncertaintyHandler {
    @Override
    public boolean skipsContext(CultPlayer player, SimulationContext context, PredictionResult lastResult) {
        return context.getVehicle() != null
                || context.getWorldData().getInWater() == DesyncStatus.FALSE
                        && !context.getWorldData().isSwimming();
    }

    @Override
    public PredVector handleUncertainty(
            CultPlayer player,
            ValidMovements valid,
            PredictionResult result,
            SimulationContext context,
            PredictionResult lastContext,
            PredVector start,
            Vec3 end) {
        if (skipsContext(player, context, lastContext)) return start;
        if (context.getWorldData().getInWater() == DesyncStatus.FALSE) {
            // Entity#updateSwimming starts a swim on the last tick's eye while the client sprints.
            if (start.getAttackSlows() > 0) return start;
            double pulledY = SneakEdgeBackoff.swimPull(player, context, start.y);
            return Math.abs(end.y - pulledY) < Math.abs(end.y - start.y)
                    ? start.withXYZOrSelf(start.x, pulledY, start.z, "AquaticSwim")
                    : start;
        }

        double lookYAmount =
                ReachUtils.getLook(player, player.xRot, player.yRot).getY();

        double upwardsSwimReducer = lookYAmount < -0.2 ? 0.085 : 0.06;

        double yChange = ((lookYAmount - start.y) * upwardsSwimReducer);
        double bestY = CultMath.clamp(end.y, start.y, start.y + yChange);

        return start.withXYZOrSelf(start.x, bestY, start.z, "AquaticSwim");
    }
}
