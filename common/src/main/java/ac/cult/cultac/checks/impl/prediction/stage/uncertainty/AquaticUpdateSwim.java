package ac.cult.cultac.checks.impl.prediction.stage.uncertainty;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.stage.VelocityTransformer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ReachUtils;
import ac.cult.cultac.utils.nmsutil.SneakEdgeBackoff;

public class AquaticUpdateSwim implements UncertaintyHandler {
    private final boolean beforeCollision;

    public AquaticUpdateSwim(boolean beforeCollision) {
        this.beforeCollision = beforeCollision;
    }

    /**
     * A withheld move clips in the probe itself. Both the probe and the travel it commits need Player#travel's
     * full pull of the known liquid jump before Entity#move picks a ceiling. Shift leaves the sink open and
     * a riptide push can replace the jump. Reported moves already select a pull before clipping.
     */
    public static boolean pullsBeforeCollision(CultPlayer player, SimulationContext context) {
        return context.getWorldData().isSwimming()
                && !context.getWorldData().isSwimMayHaveEnded()
                && context.getWorldData().getInWater() == DesyncStatus.TRUE
                && !context.isSneaking()
                && context.getRiptideLevel() == 0
                && VelocityTransformer.jumpsInLiquid(player, context)
                && !player.checkManager.getSimulationProcessor().isPredictingReportedMove();
    }

    @Override
    public boolean skipsContext(CultPlayer player, SimulationContext context, PredictionResult lastResult) {
        return context.getVehicle() != null
                || beforeCollision != pullsBeforeCollision(player, context)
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
        // A stacked pickup is evaluated in each concrete world. Player#travel applies either the
        // entire pull or none according to the sample in that world. It cannot interpolate the two.
        if (beforeCollision || context.getWorldData().isSwimming()
                && !context.getWorldData().isSwimMayHaveEnded()
                && player.compensatedWorld.stackedSwimSample(context.getStart())) {
            double pulledY = SneakEdgeBackoff.swimPull(player, context, start.y);
            return start.withXYZOrSelf(start.x, pulledY, start.z, "AquaticSwim");
        }
        if (context.getWorldData().getInWater() == DesyncStatus.FALSE) {
            // Entity#updateSwimming starts a swim on the last tick's eye while the client sprints.
            if (start.getAttackSlows() > 0) return start;
            double pulledY = SneakEdgeBackoff.swimPull(player, context, start.y);
            return Math.abs(end.y - pulledY) < Math.abs(end.y - start.y)
                    ? start.withXYZOrSelf(start.x, pulledY, start.z, "AquaticSwim")
                    : start;
        }

        // Player#travel cannot pull a column exit toward an upward look through a dry sample without jump.
        if (lastContext != null
                && lastContext.getJavaBubbleHops() != null
                && (lastContext.isBlockedColumnExit()
                        || lastContext.carriesColumnHop(context, start.carriedStart()))) {
            if (!context.getWorldData().isSwimming()) return start;
            double pulledY = SneakEdgeBackoff.swimPull(player, context, start.y);
            if (context.getWorldData().isSwimMayHaveEnded()
                    && Math.abs(end.y - start.y) < Math.abs(end.y - pulledY))
                return start;
            return start.withXYZOrSelf(start.x, pulledY, start.z, "AquaticSwim");
        }

        double lookYAmount =
                ReachUtils.getLook(player, player.xRot, player.yRot).getY();

        double upwardsSwimReducer = lookYAmount < -0.2 ? 0.085 : 0.06;

        double yChange = ((lookYAmount - start.y) * upwardsSwimReducer);
        double bestY = CultMath.clamp(end.y, start.y, start.y + yChange);

        return start.withXYZOrSelf(start.x, bestY, start.z, "AquaticSwim");
    }
}
