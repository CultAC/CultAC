package ac.cult.cultac.utils.anticheat.update;

import ac.cult.cultac.checks.impl.prediction.PredictionCommit;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.utils.math.Vec3;
import lombok.Getter;

@Getter
public class PredictionComplete {
    private PredictionResult predictionResult;
    private PositionUpdate positionUpdate;
    private PredictionCommit preparedCommit;
    /** Where a client tick that sent no position travelled the client, or null. */
    private Vec3 withheldPosition;

    public PredictionComplete(PositionUpdate update) {
        this.positionUpdate = update;
    }

    public PredictionComplete(PredictionResult result) {
        this.predictionResult = result;
    }

    public PredictionComplete(PredictionResult result, PredictionCommit preparedCommit) {
        this.predictionResult = result;
        this.preparedCommit = preparedCommit;
    }

    public PredictionComplete(PredictionResult result, PredictionCommit preparedCommit, Vec3 withheldPosition) {
        this(result, preparedCommit);
        this.withheldPosition = withheldPosition;
    }

    public boolean isTeleport() {
        return predictionResult == null || predictionResult.isTeleport();
    }

    public boolean isExempt() {
        return predictionResult != null && predictionResult.isExempt();
    }
}
