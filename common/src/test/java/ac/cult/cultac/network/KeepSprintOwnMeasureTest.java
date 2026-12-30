package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.SprintingAttacker.TARGET;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** KeepSprint judges the missing slowdown of a sprint hit alone; a flag of another check in the tick changes nothing. */
class KeepSprintOwnMeasureTest {
    private static final Vec3 RISE = new Vec3(0.0D, 0.05D, 0.0D);

    @Test
    void aTakenSlowdownBesideAWrongFallDoesNotFlag() throws Exception {
        try (var s = new SprintingAttacker(false)) {
            s.attack(TARGET);
            PredictionResult r = s.shiftedMove(0.6D, RISE);
            assertEquals(1, r.getSimulationContext().getMinAttackSlow(), describe(r));
            assertTrue(r.hasEffectiveFlags(), describe(r));
            assertEquals(0.0D, s.keepSprint(), describe(r));
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = {-0.3D, 0.3D})
    void aTakenSlowdownBesideAPushToTheSideDoesNotFlag(double push) throws Exception {
        try (var s = new SprintingAttacker(false)) {
            s.attack(TARGET);
            PredictionResult r = s.shiftedMove(0.6D, new Vec3(push, 0.0D, 0.0D));
            assertEquals(1, r.getSimulationContext().getMinAttackSlow(), describe(r));
            assertTrue(r.hasEffectiveFlags(), describe(r));
            assertEquals(0.0D, s.keepSprint(), describe(r));
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = {1.0D, 0.9D, 0.8D, 0.7D})
    void aMissingSlowdownBesideAWrongFallStillFlags(double damping) throws Exception {
        try (var s = new SprintingAttacker(false)) {
            s.attack(TARGET);
            PredictionResult r = s.shiftedMove(damping, RISE);
            assertTrue(s.keepSprint() > 0, describe(r));
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = {1.0D, 0.9D, 0.8D, 0.7D})
    void aMissingSlowdownAloneFlags(double damping) throws Exception {
        try (var s = new SprintingAttacker(false)) {
            s.attack(TARGET);
            PredictionResult r = s.move(damping);
            assertTrue(s.keepSprint() > 0, describe(r));
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = {1.0D, 0.9D, 0.8D, 0.7D})
    void aMissingSlowdownOnTheGroundFlags(double damping) throws Exception {
        try (var s = new SprintingAttacker(false, true)) {
            s.attack(TARGET);
            PredictionResult r = s.move(damping);
            assertEquals(1, r.getSimulationContext().getMinAttackSlow(), describe(r));
            assertTrue(s.keepSprint() > 0, describe(r));
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = {-0.05D, 0.0D, 0.05D})
    void aTakenSlowdownOnTheGroundBesideAPushToTheSideDoesNotFlag(double push) throws Exception {
        try (var s = new SprintingAttacker(false, true)) {
            s.attack(TARGET);
            PredictionResult r = s.shiftedMove(0.6D, new Vec3(push, 0.0D, 0.0D));
            assertEquals(push != 0.0D, r.hasEffectiveFlags(), describe(r));
            assertEquals(0.0D, s.keepSprint(), describe(r));
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = {1.0D, 0.9D, 0.8D, 0.7D})
    void twoHitsThatEachKeepPartOfTheirSlowdownFlag(double damping) throws Exception {
        try (var s = new SprintingAttacker(true)) {
            s.attack(TARGET);
            s.attack(TARGET);
            PredictionResult r = s.move(damping * damping);
            assertEquals(2, r.getSimulationContext().getMinAttackSlow(), describe(r));
            assertTrue(s.keepSprint() > 0, describe(r));
        }
    }
}
