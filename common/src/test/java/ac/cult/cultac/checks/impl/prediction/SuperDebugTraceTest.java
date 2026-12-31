package ac.cult.cultac.checks.impl.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.utils.math.Vec3;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

/** A trace written into a reused builder reads as one written into a fresh builder. */
class SuperDebugTraceTest {
    @Test
    void aReusedBuilderTracesAsAFreshOne() {
        var random = new SplittableRandom(11);
        var reused = new StringBuilder(256);
        for (int i = 0; i < 2000; i++) {
            int kind = i % 4;
            boolean teleport = kind == 3;
            Vec3 predicted = teleport || kind == 2 ? null : vector(random, i);
            Vec3 actual = predicted == null ? null : vector(random, i + 1);
            double x = value(random, i), y = value(random, i + 2), z = value(random, i + 3);
            float xRot = (float) value(random, i), yRot = (float) value(random, i + 1);
            boolean ground = random.nextBoolean(), exempt = random.nextBoolean();
            String fresh = SuperDebug.trace(
                    new StringBuilder(192), predicted, actual, x, y, z, xRot, yRot, ground, exempt, teleport);
            reused.setLength(0);
            assertEquals(
                    fresh,
                    SuperDebug.trace(reused, predicted, actual, x, y, z, xRot, yRot, ground, exempt, teleport));
        }
    }

    private static Vec3 vector(SplittableRandom random, int i) {
        return new Vec3(value(random, i), value(random, i + 1), value(random, i + 2));
    }

    /** Short and long printed values, so a trace is shorter or longer than the one before it. */
    private static double value(SplittableRandom random, int i) {
        return switch (i % 3) {
            case 0 -> random.nextInt(-3, 3);
            case 1 -> random.nextDouble(-1e7, 1e7);
            default -> random.nextDouble() * 1e-9;
        };
    }
}
