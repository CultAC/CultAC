package ac.cult.cultac.utils.nmsutil;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.Box;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.engine.shapes.Shapes;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.VoxelShapeCollisionBox;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class ClientShapeBoxesTest {
    @Test
    void directCachedComparisonRetainsOrderedNormalizedComparison() {
        var registry = DataTables.defaults().registry();
        var random = new Random(1680527);
        for (int i = 0; i < 10_000; i++) {
            var first = registry.shapes().collision(random.nextInt(registry.stateCount()));
            var second = registry.shapes().collision(random.nextInt(registry.stateCount()));
            assertEquals(
                    ClientShapeBoxes.comparison(first).matches(second),
                    ClientShapeBoxes.sameCachedShape(first, second));
        }
    }

    @Test
    void comparisonsPreserveNormalizationOrderAndValidateAfterMismatch() {
        var shape = Shapes.create(-0.0, 0, 0, 0.3, 0.5, 0.7);
        assertTrue(ClientShapeBoxes.comparison(shape).matches(shape.move(-0.0, -0.0, -0.0)));
        assertFalse(ClientShapeBoxes.comparison(shape).matches(shape.move(1, 0, 0)));
        assertFalse(ClientShapeBoxes.comparison(Shapes.empty()).matches(shape));
        assertFalse(ClientShapeBoxes.comparison(shape).matches(Shapes.empty()));
        var infinite =
                Shapes.fromBoxes(List.of(new Box(0, 0, 0, 1, 1, 1), new Box(2, 0, 0, Double.POSITIVE_INFINITY, 1, 1)));
        assertThrows(
                IllegalArgumentException.class,
                () -> ClientShapeBoxes.comparison(Shapes.empty())
                        .matches(infinite.move(Double.NEGATIVE_INFINITY, 0, 0)));
    }

    @Test
    void scalarOverlapMatchesMaterializedPartsAtTouchingAndEpsilonBoundaries() {
        var shape = Shapes.fromBoxes(List.of(new Box(-0.0, 0, 0, .3, .5, .7), new Box(.6, .2, .1, 1, 1, 1)));
        var voxel = new VoxelShapeCollisionBox(shape).offset(.1, -.25, .3);
        var parts = new ArrayList<SimpleCollisionBox>();
        voxel.downCast(parts);
        for (double x : new double[] {0, .1, .4, Math.nextDown(.4), .4 - 1e-7, .4 + 1e-7, .7, 1.1}) {
            var query = SimpleCollisionBox.between(x, -.25, .3, x + .1, .25, 1);
            assertEquals(
                    parts.stream().anyMatch(part -> part.isCollided(query)),
                    new VoxelShapeCollisionBox(shape).offset(.1, -.25, .3).isCollided(query));
            assertEquals(
                    parts.stream().anyMatch(part -> part.isIntersected(query)),
                    new VoxelShapeCollisionBox(shape).offset(.1, -.25, .3).isIntersected(query));
        }
    }
}
