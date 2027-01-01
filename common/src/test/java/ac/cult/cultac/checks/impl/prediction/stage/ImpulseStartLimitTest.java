package ac.cult.cultac.checks.impl.prediction.stage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Impulses with several possible sources do not multiply a tick's starts without end. */
class ImpulseStartLimitTest {
    private static final List<Vec3> IMPULSES = List.of(new Vec3(0.25, 0.25, 0), new Vec3(-0.5, 0.25, 0.125));

    @Test
    void fewStartsKeepEveryImpulseApart() {
        List<PredVector> starts = List.of(new PredVector(Vec3.ZERO));
        for (int i = 0; i < 7; i++) starts = MovementModifiers.withImpulses(starts, IMPULSES, null, "impulse");

        assertEquals(128, starts.size());
        for (PredVector start : starts) assertEquals(null, start.getVelocityRange());
    }

    @Test
    void manyImpulsesBecomeRanges() {
        List<PredVector> starts = List.of(new PredVector(Vec3.ZERO));
        for (int i = 0; i < 40; i++) starts = MovementModifiers.withImpulses(starts, IMPULSES, null, "impulse");

        assertEquals(128, starts.size());
        double minX = 0, maxX = 0, maxZ = 0;
        for (PredVector start : starts) {
            SimpleCollisionBox range = start.getVelocityRange();
            minX = Math.min(minX, start.x + range.minX);
            maxX = Math.max(maxX, start.x + range.maxX);
            maxZ = Math.max(maxZ, start.z + range.maxZ);
            assertEquals(10, start.y);
        }
        assertEquals(-20, minX);
        assertEquals(10, maxX);
        assertEquals(5, maxZ);
    }

    @Test
    void aSourcesOwnRangeStaysInTheSum() {
        List<PredVector> starts = List.of(new PredVector(Vec3.ZERO));
        var own = new SimpleCollisionBox(-0.0625, 0, 0, 0.0625, 0, 0);
        for (int i = 0; i < 8; i++) starts = MovementModifiers.withImpulses(starts, IMPULSES, own, "impulse");

        double minX = 0;
        for (PredVector start : starts) minX = Math.min(minX, start.x + start.getVelocityRange().minX);
        assertEquals(128, starts.size());
        assertEquals(-4.5, minX);
    }
}
