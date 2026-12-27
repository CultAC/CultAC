package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.worldreader.BasePacketWorldReader;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundForgetLevelChunk;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class JavaBubbleColumnHopTest {
    private enum Layout {
        WATER,
        UP,
        DOUBLE,
        DOWN,
        SHIFTED_WATER,
        SHIFTED_WALL,
        NO_WALL,
        LEVEL_LOOK,
        WADING,
        JUMP
    }

    private static final int TOP = FLOOR_Y + 3;
    private static final double HOP = 0.3F;
    private static final double RISE = 0.63;
    private static final double SURFACE = 0.1;

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void surfacePushFollowsTheHopUnderTheRoof(ClientVersion version) throws Exception {
        check(exit(version, Layout.UP, RISE, HOP + SURFACE));
    }

    @Test
    void aHigherRiseFlags() throws Exception {
        assertRejected(exit(ClientVersion.V_26_3, Layout.UP, RISE, HOP + SURFACE + 0.01), "VerticalOffset");
    }

    @Test
    void theYAndXSegmentsVisitEachColumnOnlyOnce() throws Exception {
        check(exit(ClientVersion.V_26_3, Layout.DOUBLE, RISE, HOP + 2 * SURFACE));
    }

    @Test
    void ordinaryWaterLeavesTheHopAlone() throws Exception {
        check(exit(ClientVersion.V_26_3, Layout.WATER, RISE, HOP));
    }

    @Test
    void aWetProbeLeavesTheDraggedRise() throws Exception {
        double rise = 0.12;
        check(exit(ClientVersion.V_26_3, Layout.UP, rise, rise * 0.8F + SURFACE));
        assertRejected(exit(ClientVersion.V_26_3, Layout.UP, rise, HOP), "VerticalOffset");
        assertRejected(exit(ClientVersion.V_26_3, Layout.UP, rise, HOP + SURFACE), "VerticalOffset");
    }

    @Test
    void theDescendingColumnSubtractsFromTheHop() throws Exception {
        check(exit(ClientVersion.V_26_2, Layout.DOWN, RISE, HOP - 0.03));
    }

    @Test
    void aLevelLookPullsThePushedHopTowardZero() throws Exception {
        double pushed = HOP + SURFACE;
        check(exit(ClientVersion.V_26_4, Layout.LEVEL_LOOK, RISE, pushed - pushed * 0.06));
    }

    @Test
    void theProbeMovesHorizontallyWithTheDraggedVelocity() throws Exception {
        // The end box stops short of x=1. Only the shifted probe reaches the water beside it.
        assertRejected(exit(ClientVersion.V_26_3, Layout.SHIFTED_WATER, RISE, HOP + SURFACE), "VerticalOffset");
    }

    @Test
    void anUnloadedNeighborDoesNotBlockTheShiftedProbe() throws Exception {
        double pushed = HOP + SURFACE;
        check(chunkEdge(false, pushed));
        assertRejected(chunkEdge(false, pushed + 0.01), "VerticalOffset");
        assertRejected(chunkEdge(false, RISE * 0.8F + SURFACE), "VerticalOffset");
        check(chunkEdge(true, RISE * 0.8F + SURFACE));
        assertRejected(chunkEdge(true, pushed), "VerticalOffset");
    }

    // Swimming west along a south wall, the left face moves from 1.20 to 1.06. Both fluid
    // samples have their full neighborhood. Only the probe (min X .934) searches chunk -1.
    private static PredictionResult chunkEdge(boolean wet, double next) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_3)) {
            var world = f.player.compensatedWorld;
            f.water(new BlockPos(0, FLOOR_Y, -2), new BlockPos(3, TOP, 0));
            world.updateBlock(
                    new BlockPos(1, TOP, 0), BlockProps.DRAG.with(BlockIds.BUBBLE_COLUMN.defaultState(), false));
            if (wet) world.updateBlock(new BlockPos(0, TOP + 1, 0), BlockIds.WATER.defaultState());
            for (int y = TOP; y <= TOP + 2; y++)
                world.updateBlock(new BlockPos(1, y, 1), BlockIds.STONE.defaultState());
            for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff(0);

            var forget = new ClientboundForgetLevelChunk(-1, 0);
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.FORGET_LEVEL_CHUNK, forget, false);
            new BasePacketWorldReader().onForgetLevelChunk(event, f.player, forget);
            event.tasksAfter().forEach(Runnable::run);
            assertTrue(world.isChunkLoaded(-1, 0));
            f.pongThrough(f.player.lastTransactionSent.get());
            assertFalse(world.isChunkLoaded(-1, 0));

            double dx = -0.14;
            Vec3 start = new Vec3(1.5, TOP + 0.2, 1 - (double) 0.3F);
            f.player.pose = Pose.SWIMMING;
            f.place(start, new Vec3(dx, RISE, 0));
            f.player.swimState.onClientTick(true, false, false);
            f.player.isSprinting = true;
            f.player.sprintState.onClientTick(true);
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, true));
            Vec3 at = start.add(dx, RISE, 0);
            check(move(f, at, true, -75));
            return move(f, at.add(dx * 0.9F, next, 0), true, -74.85F);
        }
    }

    @Test
    void swimmingWithoutAWallDoesNotHop() throws Exception {
        assertRejected(exit(ClientVersion.V_26_3, Layout.NO_WALL, RISE, HOP + SURFACE), "VerticalOffset");
    }

    @Test
    void theProbeMustClearTheNextWall() throws Exception {
        assertRejected(exit(ClientVersion.V_26_3, Layout.SHIFTED_WALL, RISE, HOP + SURFACE), "VerticalOffset");
    }

    @Test
    void wadingIntoTheWallStopsHoppingFromTwentySixFour() throws Exception {
        check(exit(ClientVersion.V_26_3, Layout.WADING, RISE, HOP + SURFACE));
        assertRejected(exit(ClientVersion.V_26_4, Layout.WADING, RISE, HOP + SURFACE), "VerticalOffset");
        check(exit(ClientVersion.V_26_4, Layout.WADING, RISE, RISE * 0.8F - 0.005 + SURFACE));
    }

    @Test
    void pressingJumpOnTheNextTickAddsOnlyTheLiquidJump() throws Exception {
        double jumped = HOP + SURFACE + 0.04F;
        check(exit(ClientVersion.V_1_21_11, Layout.JUMP, RISE, jumped));
        assertRejected(exit(ClientVersion.V_1_21_11, Layout.JUMP, RISE, jumped + 0.01), "VerticalOffset");
    }

    @Test
    void descendingOutOfACoveredColumnHopsBeforeItsLastPush() throws Exception {
        check(coveredExit(HOP + 0.06, null));
        assertRejected(coveredExit(HOP + 0.07, null), "VerticalOffset");
        assertRejected(coveredExit(HOP, null), "VerticalOffset");
    }

    @Test
    void theNextProbeHitsTheLidOverPlainWater() throws Exception {
        double pushed = HOP + 0.06;
        check(coveredExit(pushed, pushed * 0.8F - 0.005));
        assertRejected(coveredExit(pushed, pushed * 0.8F - 0.005 + 0.01), "VerticalOffset");
        assertRejected(coveredExit(pushed, HOP), "VerticalOffset");
        check(slide(pushed, HOP, Roof.COLUMN_ONLY, 15, false));
        check(slide(pushed, pushed * 0.8F - 0.005 + 0.04F, Roof.TRAPDOORS, 15, true));
    }

    @Test
    void lookingUpWithoutSwimmingCannotReplaceTheBlockedHop() throws Exception {
        assertRejected(slide(HOP + 0.06, HOP, Roof.TRAPDOORS, -60, false), "VerticalOffset");
    }

    @Test
    void aSurfaceColumnPushesOnBothSidesOfTheHop() throws Exception {
        double pushed = HOP + SURFACE;
        double dragged = pushed * 0.8F - 0.005 + SURFACE;
        check(surfaceExit(pushed, dragged));
        assertRejected(surfaceExit(pushed + 0.01, null), "VerticalOffset");
        assertRejected(surfaceExit(pushed, dragged + 0.01), "VerticalOffset");
        assertRejected(surfaceExit(pushed, pushed), "VerticalOffset");
    }

    private enum Roof { TRAPDOORS, COLUMN_ONLY, STONE }

    private static PredictionResult surfaceExit(double rise, Double next) throws Exception {
        return slide(rise, next, Roof.STONE, 15, false);
    }

    private static PredictionResult coveredExit(double rise, Double next) throws Exception {
        return slide(rise, next, Roof.TRAPDOORS, 15, false);
    }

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
            assertNotNull(result.getJavaBubbleHops());
            assertEquals(roof != Roof.COLUMN_ONLY, result.getJavaBubbleHops().isEmpty());
            if (jump) f.input(new ServerboundPlayerInput(true, false, false, false, true, false, false));
            return move(f, afterHop.add(dx * 0.8F * 0.8F, next, 0), true, pitch);
        }
    }

    private static void check(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }

    /**
     * Swim into the south wall. The upward look samples air at feet + 0.9 on both moves. The shifted swim box
     * starts at TOP + 0.2 + rise * 0.8F + 0.6F, dry for the full rise, wet for the shorter one. A standing
     * box would hit the roof. With two columns the swimmer also glides sideways along the wall.
     */
    private static PredictionResult exit(ClientVersion version, Layout layout, double rise, double next)
            throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.water(new BlockPos(-2, FLOOR_Y, -2), new BlockPos(3, TOP, 0));
            int bubble = BlockProps.DRAG.with(BlockIds.BUBBLE_COLUMN.defaultState(), layout == Layout.DOWN);
            int columns = layout == Layout.WATER ? 0 : layout == Layout.DOUBLE ? 2 : 1;
            if (layout == Layout.SHIFTED_WALL)
                f.player.compensatedWorld.updateBlock(new BlockPos(1, TOP + 1, 0), BlockIds.STONE.defaultState());
            if (layout == Layout.SHIFTED_WATER)
                f.player.compensatedWorld.updateBlock(new BlockPos(1, TOP + 1, 0), BlockIds.WATER.defaultState());
            for (int x = 0; x < 2; x++) {
                for (int y = FLOOR_Y; y < TOP + 3; y++) {
                    if (layout != Layout.NO_WALL)
                        f.player.compensatedWorld.updateBlock(new BlockPos(x, y, 1), BlockIds.STONE.defaultState());
                    if (x < columns && y <= TOP) f.player.compensatedWorld.updateBlock(new BlockPos(x, y, 0), bubble);
                }
                if (layout != Layout.WADING && layout != Layout.JUMP)
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, TOP + 3, 0), BlockIds.STONE.defaultState());
            }
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            double dx = switch (layout) {
                case SHIFTED_WATER, SHIFTED_WALL -> 0.14;
                case DOUBLE -> 0.1;
                default -> 0;
            };
            Vec3 start = new Vec3(columns == 2 ? 0.9 : 0.5, TOP + 0.2, 1 - (double) 0.3F);
            boolean swimming = layout != Layout.WADING && layout != Layout.JUMP;
            if (swimming) f.player.pose = Pose.SWIMMING;
            f.place(start, new Vec3(dx, rise, 0));
            f.player.swimState.onClientTick(swimming, false, false);
            f.player.isSprinting = swimming;
            f.player.sprintState.onClientTick(swimming);
            boolean wall = layout != Layout.NO_WALL;
            f.input(new ServerboundPlayerInput(wall, false, false, false, false, false, swimming));
            Vec3 at = start.add(dx, rise, 0);
            check(move(f, at, wall, -75));
            if (layout == Layout.JUMP)
                f.input(new ServerboundPlayerInput(true, false, false, false, true, false, false));
            double nextX = layout == Layout.SHIFTED_WALL ? 1 - (double) 0.3F - at.x : dx * 0.9F;
            return move(f, at.add(nextX, next, 0), wall, layout == Layout.LEVEL_LOOK ? 0 : -75);
        }
    }

    private static PredictionResult move(JavaTickFixture f, Vec3 to, boolean wall, float pitch) {
        var packet = new ServerboundMovePlayer(to.x, to.y, to.z, 0, pitch, false, wall, true, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
        return f.player.checkManager.getSimulationProcessor().getLastPrediction();
    }
}
