package ac.cult.cultac.utils.nmsutil;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.engine.EntityCollisionContext;
import java.util.Objects;
import org.junit.jupiter.api.Test;

class EntityCollisionContextReuseTest {
    private static EntityCollisionContext fresh(double bottom, boolean descending, String heldItem) {
        return new EntityCollisionContext(bottom, descending, 0, false, false, heldItem, false, false, false);
    }

    @Test
    void everyContextEqualsTheOneItsInputsBuild() {
        var geometry = new ClientBlockGeometry(null);
        double[] bottoms = {64.0, 64.0, 63.5, -0.0, 0.0, Double.NaN, Double.NaN, 64.0};
        boolean[] descending = {false, false, false, true, true, false, false, true};
        String[] items = {
            "minecraft:air", "minecraft:air", "minecraft:air", "minecraft:scaffolding", "minecraft:scaffolding", null,
            null, "minecraft:air"
        };
        EntityCollisionContext previous = null;
        for (int i = 0; i < bottoms.length; i++) {
            var context = geometry.entityContext(bottoms[i], descending[i], items[i]);
            var expected = fresh(bottoms[i], descending[i], items[i]);
            assertEquals(expected, context);
            assertEquals(Double.doubleToRawLongBits(bottoms[i]), Double.doubleToRawLongBits(context.bottom()));
            if (i > 0) {
                boolean same = Double.doubleToRawLongBits(bottoms[i]) == Double.doubleToRawLongBits(bottoms[i - 1])
                        && descending[i] == descending[i - 1]
                        && Objects.equals(items[i], items[i - 1]);
                assertEquals(same, context == previous);
            }
            previous = context;
        }
    }

    @Test
    void anEqualHeldItemKeyReusesTheContext() {
        var geometry = new ClientBlockGeometry(null);
        var first = geometry.entityContext(70.0, false, new String("minecraft:stone"));
        assertSame(first, geometry.entityContext(70.0, false, new String("minecraft:stone")));
        assertTrue(geometry.entityContext(70.0, false, "minecraft:stone").isHoldingItem("minecraft:stone"));
    }
}
