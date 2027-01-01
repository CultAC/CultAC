package ac.cult.cultac.checks.impl.prediction.pipeline.java;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionCommit;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A commit carries a limited number of states, and past it every velocity stays possible in a range. */
class JavaCommitLimitTest {
    private static final Vec3 COBWEB = new Vec3(0.25, 0.05F, 0.25);

    @Test
    void aCommitWithinTheLimitStaysAsItIs() {
        var commit = commit(states(JavaMovementEngine.MAX_STATES, null));

        assertSame(commit, JavaMovementEngine.bounded(commit));
    }

    @Test
    void aCommitPastTheLimitCarriesOneRangePerClass() {
        var states = states(400, null);
        states.addAll(states(300, COBWEB));

        var carry = assertInstanceOf(
                JavaPredictionCarry.class,
                JavaMovementEngine.bounded(commit(states)).carry());

        assertEquals(2, carry.states().size());
        assertEquals(null, carry.states().get(0).stuckSpeed());
        assertEquals(COBWEB, carry.states().get(1).stuckSpeed());
        for (var state : carry.states()) assertSpans(state.velocity(), 400);
    }

    @Test
    void aCommitOfVelocitiesAlonePastTheLimitCarriesTheirRange() {
        var velocities = new LinkedHashSet<Vec3>();
        for (var state : states(300, null)) velocities.add(state.velocity());

        var bounded = JavaMovementEngine.bounded(
                new PredictionCommit(new JavaPredictionCarry(null, 1.5), velocities));

        assertEquals(1, bounded.startingVelocities().size());
        assertSpans(bounded.startingVelocities().iterator().next(), 300);
        assertEquals(List.of(), ((JavaPredictionCarry) bounded.carry()).states());
    }

    private static void assertSpans(Vec3 velocity, int count) {
        var range = assertInstanceOf(PredVector.class, velocity).getVelocityRange();
        assertEquals(speed(0), velocity.x + range.minX, 1.0E-12);
        assertEquals(speed(count - 1), velocity.x + range.maxX, 1.0E-12);
    }

    private static PredictionCommit commit(List<JavaPredictionCarry.State> states) {
        var velocities = new LinkedHashSet<Vec3>();
        for (var state : states) velocities.add(state.velocity());
        return new PredictionCommit(new JavaPredictionCarry(null, 0, states), velocities);
    }

    private static List<JavaPredictionCarry.State> states(int count, Vec3 stuckSpeed) {
        var states = new ArrayList<JavaPredictionCarry.State>();
        for (int i = 0; i < count; i++)
            states.add(new JavaPredictionCarry.State(new Vec3(speed(i), 0, 0), 0, stuckSpeed));
        return states;
    }

    private static double speed(int state) {
        return 0.05 + state * 0.0005;
    }
}
