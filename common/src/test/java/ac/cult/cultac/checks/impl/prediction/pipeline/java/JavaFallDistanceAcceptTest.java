package ac.cult.cultac.checks.impl.prediction.pipeline.java;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

class JavaFallDistanceAcceptTest {
    private static final Vec3 PREDICTED = new Vec3(0.1, -0.0784, 0.0);
    private static final Vec3 CLIENT = new Vec3(0.1, -0.3766, 0.0);

    @Test
    void aFlaggedTickCommitsThePrediction() {
        assertEquals(PREDICTED, JavaFallDistance.movement(result(true, false), CLIENT));
    }

    @Test
    void aMoveAcceptedInPlaceOfASetbackCommitsTheClientsMove() {
        assertEquals(CLIENT, JavaFallDistance.movement(result(true, true), CLIENT));
    }

    @Test
    void anUnflaggedTickCommitsTheClientsMove() {
        assertEquals(CLIENT, JavaFallDistance.movement(result(false, false), CLIENT));
    }

    private static PredictionResult result(boolean flagged, boolean accepted) {
        PredictionResult result = mock(PredictionResult.class);
        SimulationContext context = mock(SimulationContext.class);
        when(context.getLastStuckSpeed()).thenReturn(new Vec3(1, 1, 1));
        when(result.getSimulationContext()).thenReturn(context);
        when(result.hasEffectiveFlags()).thenReturn(flagged);
        when(result.isAcceptedInPlaceOfSetback()).thenReturn(accepted);
        when(result.getLegacyLikePredictionVector()).thenReturn(PREDICTED);
        return result;
    }
}
