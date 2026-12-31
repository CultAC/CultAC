package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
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
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

class JavaBubbleColumnHopTest {
    private enum Layout {
        WATER,
        GEYSER,
        WADING_GEYSER,
        UP,
        DOUBLE,
        DOWN,
        SHIFTED_WATER,
        SHIFTED_WALL,
        NO_WALL,
        LEVEL_LOOK,
        CRAMPED,
        WADING,
        JUMP
    }

    private static final int TOP = FLOOR_Y + 3;
    private static final double HOP = 0.3F;
    private static final double RISE = 0.63;
    private static final double SURFACE = 0.1;







    // The swimmer glides west along the south wall and ends its first move .001 short of the west wall. The
    // second move passes over the south wall while the west wall cuts the glide. The third leaves the water.

    @Test
    void aHigherRiseFlags() throws Exception {
    }






    // Swimming west along a south wall, the left face moves from 1.20 to 1.06. Both fluid
    // samples have their full neighborhood. Only the probe (min X .934) searches chunk -1.

    @Test
    void theProbeMustClearTheNextWall() throws Exception {
    }

    @Test
    void lookingUpWithoutSwimmingCannotReplaceTheBlockedHop() throws Exception {
        assertRejected(slide(HOP + 0.06, HOP, Roof.TRAPDOORS, -60, false), "VerticalOffset");
    }

    private enum Roof { TRAPDOORS, COLUMN_ONLY, STONE }

    // Slide east along the south wall. The low pose is forced without sprint. Under trapdoors the
    // first Y segment overlaps the column by .005, then X leaves it. Probe tops 1.735 and 2.003
    // straddle the lid at 1 + 13/16 above the water block base. Under stone the second Y segment
    // still touches the column, then X leaves it. Probe tops 1.795 and 2.085 straddle the roof at 2.
    private static PredictionResult slide(double rise, Double next, Roof roof, float pitch, boolean jump)
            throws Exception {
        boolean surface = roof == Roof.STONE;
        ClientVersion version = surface ? ClientVersion.V_26_2 : ClientVersion.V_1_21_11;
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.water(new BlockPos(-2, FLOOR_Y, -2), new BlockPos(3, TOP, 0));
            var world = f.player.compensatedWorld;
            int bubble = BlockProps.DRAG.with(BlockIds.BUBBLE_COLUMN.defaultState(), false);
            world.updateBlock(new BlockPos(0, TOP, 0), bubble);
            var registry = DataTables.defaults().registry();
            int lid = registry.with(registry.block("minecraft:oak_trapdoor").defaultState(), "half", "top");
            for (int x = 0; x <= 2; x++) {
                if (surface) world.updateBlock(new BlockPos(x, TOP + 2, 0), BlockIds.STONE.defaultState());
                else if (x == 0 || roof == Roof.TRAPDOORS) world.updateBlock(new BlockPos(x, TOP + 1, 0), lid);
                for (int y = TOP; y <= TOP + 1; y++) {
                    world.updateBlock(new BlockPos(x, y, 1), BlockIds.STONE.defaultState());
                }
            }
            for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff(0);
            Vec3 start = new Vec3(surface ? 1.095 : 1.295, TOP + (surface ? 0.72 : 0.62), 1 - (double) 0.3F);
            double dy = surface ? -0.15 : -0.1;
            double dx = 0.15;
            f.player.pose = Pose.SWIMMING;
            f.place(start, new Vec3(dx, dy, 0));
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
            Vec3 at = start.add(dx, dy, 0);
            check(move(f, at, true, 15));
            Vec3 afterHop = at.add(dx * 0.8F, rise, 0);
            PredictionResult result = move(f, afterHop, true, 15);
            if (next == null) return result;
            check(result);
            if (jump) f.input(new ServerboundPlayerInput(true, false, false, false, true, false, false));
            return move(f, afterHop.add(dx * 0.8F * 0.8F, next, 0), true, pitch);
        }
    }

    private static void check(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }


    private static PredictionResult move(JavaTickFixture f, Vec3 to, boolean wall, float pitch) {
        return move(f, to, wall, 0, pitch);
    }

    private static PredictionResult move(JavaTickFixture f, Vec3 to, boolean wall, float yaw, float pitch) {
        var packet = new ServerboundMovePlayer(to.x, to.y, to.z, yaw, pitch, false, wall, true, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }
}
