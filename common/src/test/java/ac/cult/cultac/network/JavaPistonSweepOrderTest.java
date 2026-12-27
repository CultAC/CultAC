package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaPistonSlimeLaunchTest.blockEvent;
import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.data.PistonData;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class JavaPistonSweepOrderTest {
    private static final double HALF_WIDTH = 0.6F / 2;
    private static final Vec3 START = new Vec3(0.4, FLOOR_Y, 0.4);

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void stoneShovesPlayerIntoLaterSlimeSweep(int eastHash) throws Exception {
        // PistonMovingBlockEntity#moveCollidedEntities puts the trailing face 0.01 past each
        // half-block sweep. Only after the east shove does maxX exceed the slime's x=1.
        // The slime sets Z velocity to 1 before the next travel, which lands on the floor.
        double shoved = 0.5 + 0.01 + HALF_WIDTH;
        Vec3 launched = new Vec3(shoved, FLOOR_Y, shoved + 1);
        var result = move(eastHash, true, launched);
        assertTrue(exact(result), describe(result));
        assertRejected(move(eastHash, true, launched.add(0, 0, 0.04)), "Strafe");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void earlierSlimeStopsTheStoneShoveWithoutLaunching(int eastHash) throws Exception {
        // In the other packet order the slime misses, then its half-extended shape clips
        // the east shove. Level#tickBlockEntities never ticks the slime a second time.
        Vec3 stopped = new Vec3(1 - HALF_WIDTH, FLOOR_Y, START.z);
        var result = move(eastHash, false, stopped);
        assertTrue(exact(result), describe(result));
        assertRejected(move(eastHash, false, stopped.add(0, 0, 1)), "Speed");
    }

    private static PredictionResult move(int eastHash, boolean eastFirst, Vec3 end) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11)) {
            var world = f.player.compensatedWorld;
            var west = new BlockPos(-2, FLOOR_Y, 0);
            var north = new BlockPos(1, FLOOR_Y + 1, -2);
            var registry = DataTables.defaults().registry();
            int east = registry.with(BlockIds.PISTON.defaultState(), "facing", "east");
            int south = registry.with(BlockIds.PISTON.defaultState(), "facing", "south");
            world.updateBlock(west, east);
            world.updateBlock(new BlockPos(-1, FLOOR_Y, 0), BlockIds.STONE.defaultState());
            world.updateBlock(north, south);
            world.updateBlock(new BlockPos(1, FLOOR_Y + 1, -1), BlockIds.SLIME_BLOCK.defaultState());
            for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff(0);
            f.place(START, new Vec3(0, JavaTickFixture.RESTING_Y, 0));
            var rest = f.tick(START, true);
            assertTrue(exact(rest), describe(rest));

            if (eastFirst) extend(f, west, Direction.EAST, east, eastHash);
            extend(f, north, Direction.SOUTH, south, 1 - eastHash);
            if (!eastFirst) extend(f, west, Direction.EAST, east, eastHash);
            assertEquals(2, world.pistons.activePistons().size());
            f.tickEnd();
            return f.tick(end, true);
        }
    }

    // Replace only the newly inserted entry, giving it a deterministic hash bucket
    // without changing the packet order or relying on JVM identity hashes.
    private static void extend(JavaTickFixture f, BlockPos base, Direction direction, int state, int hash) {
        blockEvent(f, base, 0, direction.get3DDataValue(), state);
        var active = f.player.compensatedWorld.pistons.activePistons();
        var data = active.stream().filter(p -> p.direction == direction).findFirst().orElseThrow();
        active.remove(data);
        active.add(new PistonData(
                data.direction,
                data.movingPositions,
                data.boxes,
                data.retractingSourceFixBoxes,
                data.lastTransactionSent,
                data.isPush,
                data.hasSlimeBlock,
                data.shouldCaptureMovementOnClientTickEnd()) {
            @Override
            public int hashCode() {
                return hash;
            }
        });
    }
}
