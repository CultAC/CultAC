package ac.cult.cultac.utils.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import org.junit.jupiter.api.Test;

class ReachInterpolationInPlaceTest {
    private static final SimpleCollisionBox START = new SimpleCollisionBox(0, 0, 0, 1, 1, 1);
    private static final SimpleCollisionBox TARGET = new SimpleCollisionBox(3, 3, 3, 4, 4, 4);

    /** Entity#refreshDimensions resizes each position a pending second transaction leaves possible around its feet. */
    @Test
    void resizeKeepsEveryPossibleStartingPosition() {
        ReachInterpolationData data = new ReachInterpolationData(START);
        data.updatePossibleStartingLocation(new SimpleCollisionBox(2, 0, 0, 3, 1, 1));
        data.resize(3.0F, 2.0F);
        assertBoxEquals(new SimpleCollisionBox(-1, 0, -1, 4, 2, 2), data.getPossibleMovementLocationCombined());
    }

    /** A baby start under the adult target it grew into, then a scale drop: the start never shrinks below the size. */
    @Test
    void aShrinkPastAStartSmallerThanTheTargetKeepsTheStartAtTheNewSize() throws Exception {
        ReachInterpolationData data = new ReachInterpolationData(new SimpleCollisionBox(-0.3, 0, -0.3, 0.3, 1.95, 0.3));
        set(data, "startingLocation", new SimpleCollisionBox(1.85, 0, -0.15, 2.15, 0.975, 0.15));
        data.resize(0.06F, 0.195F);
        var field = ReachInterpolationData.class.getDeclaredField("startingLocation");
        field.setAccessible(true);
        SimpleCollisionBox start = (SimpleCollisionBox) field.get(data);
        assertEquals(2.0, (start.minX + start.maxX) / 2.0, 1e-9);
        assertEquals(0.0, (start.minZ + start.maxZ) / 2.0, 1e-9);
        assertEquals(0.0, start.minY);
        assertTrue(start.maxX - start.minX >= 0.06F - 1e-9, "start X " + start.minX + ".." + start.maxX);
        assertTrue(start.maxZ - start.minZ >= 0.06F - 1e-9, "start Z " + start.minZ + ".." + start.maxZ);
        assertTrue(start.maxY - start.minY >= 0.195F - 1e-9, "start Y " + start.minY + ".." + start.maxY);
    }

    private static ReachInterpolationData data(int steps, int low, int high) throws Exception {
        ReachInterpolationData data = new ReachInterpolationData(START);
        set(data, "targetLocation", TARGET.copy());
        set(data, "interpolationSteps", steps);
        set(data, "interpolationStepsLowBound", low);
        set(data, "interpolationStepsHighBound", high);
        return data;
    }

    private static void set(ReachInterpolationData data, String name, Object value) throws Exception {
        var field = ReachInterpolationData.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(data, value);
    }

    private static void assertBoxEquals(SimpleCollisionBox expected, SimpleCollisionBox actual) {
        assertEquals(expected.minX, actual.minX);
        assertEquals(expected.minY, actual.minY);
        assertEquals(expected.minZ, actual.minZ);
        assertEquals(expected.maxX, actual.maxX);
        assertEquals(expected.maxY, actual.maxY);
        assertEquals(expected.maxZ, actual.maxZ);
        assertEquals(expected.isFullBlock(), actual.isFullBlock());
    }
}
