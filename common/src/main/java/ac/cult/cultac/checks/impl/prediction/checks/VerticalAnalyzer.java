package ac.cult.cultac.checks.impl.prediction.checks;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.InvalidStep;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VerticalOffset;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.NumFormatter;
import ac.cult.cultac.utils.math.Vec3;

// Entity#collide uses collision-derived step heights, not a continuous range.
public class VerticalAnalyzer implements EngineCheck {
    /** The blocks a move may differ from the prediction vertically. */
    public static final double ALLOWED_OFFSET = 0.001D;

    private static final VanillaStepProof VANILLA_STEP_PROOF = new VanillaStepProof();

    public void handleResult(CultPlayer player, PredictionResult result, PredictionResult lastResult) {
        if (result.getSimulationContext().getVehicle() != null) {
            return;
        }

        Vec3 target = result.getTarget();
        Vec3 closest = result.getAcceptedClosestToTarget();

        if (VANILLA_STEP_PROOF.isInvalidStep(player, result, lastResult)) {
            final InvalidStep invalidStep = player.checkManager.getInvalidStep();
            result.addFlag(invalidStep, () -> "", 1);
        }

        if (result.getSimulationContext().usesFallFlyingMovement()
                && !result.getSimulationContext().getWorldData().mustBeInLiquid()) {
            return;
        }

        // Calculate offset between valid and target vertically, accounting for collisions
        double offset = closest.y - target.y;
        double absOffset = Math.abs(offset);
        if (absOffset > ALLOWED_OFFSET) {
            final VerticalOffset verticalOffset = player.checkManager.getVerticalOffset();
            result.addFlag(verticalOffset, () -> NumFormatter.formatNumberStandard(offset), absOffset);
        }
    }
}
