package ac.cult.cultac.checks.impl.prediction.stage.uncertainty;

import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.math.Vec3;

public class PointThreeTesting implements UncertaintyHandler {
    @Override
    public boolean skipsContext(CultPlayer player, SimulationContext context, PredictionResult lastResult) {
        return !applies(player, context);
    }

    /** A probe of a move whose position the client sent has no threshold to end within. */
    private static boolean applies(CultPlayer player, SimulationContext context) {
        return context.isTestingPointThree()
                && !player.checkManager.getSimulationProcessor().probesSentPosition();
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
        // We are testing 0.03 stuff, expand by 0.03
        if (applies(player, context)) {
            double threshold = player.getMovementThreshold();
            threshold *= Math.max(context.getTargetScalarHoriz(), context.getTargetScalarVert());
            start = UncertaintyHelper.handleSpherical(start, end, threshold);
        }
        return start;
    }

    /**
     * Coordinate {@code axis} (0 x, 1 y, 2 z) of {@link #handleUncertainty}'s result for a start at {@code x},
     * {@code y}, {@code z} and an end at the end coordinates.
     */
    double coordinate(
            CultPlayer player,
            SimulationContext context,
            double x,
            double y,
            double z,
            double endX,
            double endY,
            double endZ,
            int axis) {
        if (applies(player, context)) {
            double threshold = player.getMovementThreshold();
            threshold *= Math.max(context.getTargetScalarHoriz(), context.getTargetScalarVert());
            return UncertaintyHelper.sphericalCoordinate(x, y, z, endX, endY, endZ, threshold, axis);
        }
        return axis == 0 ? x : axis == 1 ? y : z;
    }
}
