package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.RESTING_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class JavaPistonFallTest {
    /** In 26.3 the fall precedes the second half of the extension. The head only shoves west. */
    @ParameterizedTest
    @ValueSource(doubles = {1, 0.5, 0.05F, 0})
    void aSidewaysShoveLeavesTheFallWhole(double fraction) throws Exception {
        fall(FLOOR_Y + 3, FLOOR_Y + 3, RESTING_Y * fraction, fraction != 1);
    }

    @ParameterizedTest
    @ValueSource(doubles = {0.02, 0.04})
    void aRealFloorStillStopsTheFallBeforeTheShove(double gap) throws Exception {
        fall(FLOOR_Y + gap, FLOOR_Y + 1, -gap, false);
    }

    private static void fall(double y, int pistonY, double dy, boolean shortened) throws Exception {
        try (var f = new JavaTickFixture(); var ignored = JavaTickFixture.observeOnly()) {
            var registry = DataTables.defaults().registry();
            int piston = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "west");
            var base = new BlockPos(4, pistonY, 0);
            f.player.compensatedWorld.updateBlock(base, piston);
            Vec3 start = new Vec3(3.5, y, 0.5);
            f.place(start, Vec3.ZERO);
            JavaPistonSlimeLaunchTest.blockEvent(f, base, 0, Direction.WEST.get3DDataValue(), piston);
            // The head reaches 3.5 and then 3.0, leaving .01 between it and the player's east face.
            Vec3 first = start.add(-(0.3F + 0.01), 0, 0);
            var initial = f.tick(first, false);
            assertTrue(exact(initial), describe(initial));
            var result = f.tick(first.add(-0.5, dy, 0), false);
            assertEquals(-0.5, result.getPositionOnlyDelta().x, 1e-10);
            if (shortened) {
                assertRejected(result, "VerticalOffset");
                assertEquals(dy - RESTING_Y, result.getOffset(), 1e-10);
            } else {
                assertTrue(exact(result), describe(result));
            }
        }
    }
}
