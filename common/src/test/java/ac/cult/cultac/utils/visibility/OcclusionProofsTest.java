package ac.cult.cultac.utils.visibility;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Random;
import org.junit.jupiter.api.Test;

class OcclusionProofsTest {
    @Test
    void filteredPlanesRetainExactSignsAtAndAroundAnIntersection() {
        var random = new Random(0x51a9);
        for (int i = 0; i < 300; i++) {
            var a = ExactFraction.of(random.nextDouble() * 40 - 20);
            var b = ExactFraction.of(random.nextDouble() * 40 - 20);
            var point = new ConvexRegion.Point(
                    ExactFraction.of(random.nextDouble() * 30_000_000).divide(ExactFraction.of(3)),
                    ExactFraction.of(random.nextDouble() * 30_000_000).divide(ExactFraction.of(7)));
            var constant = a.multiply(point.x()).add(b.multiply(point.y())).negate();
            for (double shift : new double[] {-Math.scalb(1.0, -45), 0, Math.scalb(1.0, -45)}) {
                var plane = new ConvexRegion.HalfPlane(a, b, constant.add(ExactFraction.of(shift)), false);
                assertEquals(Double.compare(shift, 0), plane.signum(point));
                assertEquals(plane.value(point).signum(), plane.signum(point));
            }
        }
    }
}
