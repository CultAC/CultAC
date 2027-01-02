package ac.cult.cultac.checks.impl.prediction.checks;

import ac.cult.blocksim.data.FluidTags;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.ElytraPseudo;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ElytraTransform;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.FluidPush;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.NumFormatter;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.ClientFluidQueries;
import java.util.List;

public class ElytraCheck implements EngineCheck {
    private static final double MAX_OFFSET = 0.001D;

    @Override
    public void handleResult(CultPlayer player, PredictionResult result, PredictionResult lastResult) {
        if (result.getSimulationContext().getVehicle() != null) {
            return;
        }
        if (!result.getSimulationContext().usesFallFlyingMovement()
                || result.getSimulationContext().getWorldData().mustBeInLiquid()) {
            return;
        }

        Vec3 closest = result.getAcceptedClosestToTarget();
        double offset = closest.distanceTo(result.getTarget());

        // TODO: Make configurable threshold
        if (offset <= MAX_OFFSET) return;
        if (swims(player, result, closest)) {
            result.setGliderSwam(true);
        } else {
            final ElytraPseudo elytraPseudo = player.checkManager.getListener(ElytraPseudo.class);
            result.addFlag(elytraPseudo, () -> NumFormatter.formatNumberStandard(offset), offset);
        }
    }

    /**
     * Whether a glider whose box may touch liquid moved as LivingEntity#travelInFluid moves it: by the velocity it
     * started from, the input of its keys and the current, without the glide.
     */
    private static boolean swims(CultPlayer player, PredictionResult result, Vec3 closest) {
        SimulationContext context = result.getSimulationContext();
        Vec3 target = result.getTarget();
        if (!context.getWorldData().maybeInLiquid()
                || !mayTouchLiquid(player, context.getFromActualPose())
                || Math.abs(closest.y - target.y) > MAX_OFFSET
                || result.getValidMovements() == null) return false;
        PredVector accepted = result.getValidMovements().getClosestTrace().position();
        List<Vec3> inputs =
                ReportedKeyInput.glidingLiquidTravelInputs(player, context, result.getInitialStartingVel());
        if (inputs == null) return false;
        Vec3 start = accepted.vectorBeforeFirstReason(ElytraTransform.REASON);
        FluidPush.Current current = accepted.firstInLineage(FluidPush.Current.class);
        double reach = MAX_OFFSET + (current == null ? 0.0D : current.radius());
        for (Vec3 input : inputs) {
            if (Math.hypot(start.x + input.x - target.x, start.z + input.z - target.z) <= reach) return true;
        }
        return false;
    }

    private static boolean mayTouchLiquid(CultPlayer player, SimpleCollisionBox body) {
        return player.compensatedWorld.hasRecentClientFluidChanges(body)
                || ClientFluidQueries.depth(player, body, FluidTags.WATER) > 0.0D
                || ClientFluidQueries.depth(player, body, FluidTags.LAVA) > 0.0D;
    }
}
