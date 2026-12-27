package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaPistonSlimeLaunchTest.blockEvent;
import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

class JavaPistonColumnWallTest {
    private static final int TOP = FLOOR_Y + 3;
    private static final double HALF = 0.3F;
    private static final double RISE = 0.25 * 0.8F - 0.005 + 0.1;
    private static final double DRIFT = RISE * 0.8F - 0.005 + 0.1;
    private static final double HOP = 0.3F + 0.1;

    @Test
    void clipsSouthBeforeThePistonShovesEast() throws Exception {
        check(exit(true, 1, HOP));
    }

    @Test
    void clipsNorthBeforeThePistonShovesEast() throws Exception {
        check(exit(true, -1, HOP));
    }

    @Test
    void wallWithoutPiston() throws Exception {
        check(exit(false, 1, HOP));
    }

    @Test
    void pistonWithoutWallCannotCauseAHop() throws Exception {
        check(exit(true, 0, DRIFT));
        assertRejected(exit(true, 0, HOP), "VerticalOffset");
        assertRejected(exit(true, 0, DRIFT - 0.01), "VerticalOffset");
    }

    @Test
    void cannotChangeTheRiseAfterTheShove() throws Exception {
        assertRejected(exit(true, 1, HOP + 0.01), "VerticalOffset");
        assertRejected(exit(true, 1, HOP - 0.01), "VerticalOffset");
        assertRejected(exit(true, 1, 0), "VerticalOffset");
    }

    @Test
    void actualCeilingStillStopsTheRiseAfterTheShove() throws Exception {
        double head = -0.07 + 0.25 + RISE + 1.8F;
        check(exit(true, 0, 2.5 - head, true));
    }

    private static PredictionResult exit(boolean extend, int side, double height) throws Exception {
        return exit(extend, side, height, false);
    }

    // In 26.2 LocalPlayer sends position before block entities tick. The half-extended head ends at
    // x=.5, behind the player throughout travel. Only the second pass reaches the player.
    private static PredictionResult exit(boolean extend, int side, double height, boolean ceiling) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_2)) {
            f.water(new BlockPos(-2, FLOOR_Y, -2), new BlockPos(0, TOP, 0));
            var world = f.player.compensatedWorld;
            int bubble = BlockProps.DRAG.with(BlockIds.BUBBLE_COLUMN.defaultState(), false);
            world.updateBlock(new BlockPos(0, TOP, 0), bubble);
            world.updateBlock(new BlockPos(1, TOP - 1, 0), BlockIds.SOUL_SAND.defaultState());
            if (side != 0) {
                for (int y = TOP; y <= TOP + 2; y++)
                    world.updateBlock(new BlockPos(0, y, side), BlockIds.STONE.defaultState());
            }
            var registry = DataTables.defaults().registry();
            if (ceiling) {
                int slab = registry.with(registry.block("minecraft:stone_slab").defaultState(), "type", "top");
                world.updateBlock(new BlockPos(1, TOP + 2, 0), slab);
            }
            var piston = new BlockPos(-1, TOP + 2, 0);
            int state = registry.with(registry.block("minecraft:piston").defaultState(), "facing", "east");
            world.updateBlock(piston, state);
            for (int i = 0; i < 3; i++) world.removeInvalidPistonLikeStuff(0);
            double dx = 0.05;
            var start = new Vec3(0.84, TOP - 0.07, side < 0 ? HALF + 0.01 : 1 - HALF - 0.01);
            f.place(start, new Vec3(dx, 0.25, 0));
            if (extend) blockEvent(f, piston, 0, Direction.EAST.get3DDataValue(), state);
            var at = start.add(dx, 0.25, 0);
            check(move(f, at, false));

            // Water input attempts 0.98F * 0.02F. At a wall, the shifted box clears the surface
            // (bottom TOP + .18 + RISE * .8F - .005 + .6F) before the column adds .1.
            f.input(new ServerboundPlayerInput(side >= 0, side < 0, false, false, false, false, false));
            double dz = side == 0 ? (double) 0.98F * 0.02F : side * 0.01;
            var travel = at.add(dx * 0.8F, RISE, dz);
            var result = move(f, travel, side != 0);
            check(result);
            var z = result.getCollideAxisData().getZ();
            assertEquals(side, z.getSide());
            if (side == 0) {
                assertNull(result.getJavaBubbleHops());
            } else {
                assertEquals(dz, z.getResult(), 1.0E-12);
                assertTrue(result.getJavaBubbleHops() != null && !result.getJavaBubbleHops().isEmpty());
            }

            // The shove ends .01 past the head, outside the column and over soul sand.
            f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
            double factor = extend ? 0.4F : 1;
            double x = (extend ? 1.01 + HALF : travel.x) + dx * 0.8F * 0.8F * factor;
            double nextZ = side == 0 ? dz * 0.8F * factor : 0;
            return move(f, new Vec3(x, travel.y + height, travel.z + nextZ), false);
        }
    }

    private static void check(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }

    private static PredictionResult move(JavaTickFixture f, Vec3 to, boolean wall) {
        var packet = new ServerboundMovePlayer(to.x, to.y, to.z, 0, 0, false, wall, true, false);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }
}
