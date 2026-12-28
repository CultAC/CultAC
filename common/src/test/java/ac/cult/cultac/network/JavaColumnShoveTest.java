package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaPistonSlimeLaunchTest.blockEvent;
import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaMovementEngine;
import ac.cult.cultac.checks.impl.prediction.stage.MovementModifiers;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class JavaColumnShoveTest {
    private static final int TOP = FLOOR_Y + 3;
    private static final double FACE = 1 - (double) 0.3F;
    private static final double HOP = 0.3F + 0.1;

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_26_2", "V_26_3"})
    void aLidClippingHorizontalDriftKeepsTheColumnHop(ClientVersion version) throws Exception {
        var result = lid(version, HOP);
        check(result);
        assertTrue(result.getInitialStartingVel().hasReason(MovementModifiers.FLUID_HOP_REASON));
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_26_2", "V_26_3"})
    void aClippedDriftDoesNotAllowAnUnreportedJump(ClientVersion version) throws Exception {
        assertRejected(lid(version, HOP + 0.01), "VerticalOffset");
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_26_2", "V_26_3"})
    void aNonSwimmerCannotPullTheHopDownWithALevelLook(ClientVersion version) throws Exception {
        assertRejected(lid(version, HOP - 0.01), "VerticalOffset");
    }

    /**
     * Drift west while rising in a column. The fourth travel clips south, its hop clears the water,
     * and the surface adds 0.1. The lid sweeps X from 0.3 to 0.4, catches the west face at 0.36048
     * and pushes east into stone. Only X is zeroed. From 26.3 this shove precedes sendPosition.
     */
    private static PredictionResult lid(ClientVersion version, double rise) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.water(new BlockPos(-2, FLOOR_Y, -2), new BlockPos(2, TOP, 0));
            var world = f.player.compensatedWorld;
            int bubble = BlockProps.DRAG.with(BlockIds.BUBBLE_COLUMN.defaultState(), false);
            world.updateBlock(new BlockPos(0, TOP, 0), bubble);
            world.updateBlock(new BlockPos(1, TOP, 0), BlockIds.STONE.defaultState());
            for (int y = TOP; y <= TOP + 2; y++)
                world.updateBlock(new BlockPos(0, y, 1), BlockIds.STONE.defaultState());
            var registry = DataTables.defaults().registry();
            var box = new BlockPos(-1, TOP, 0);
            int state = registry.with(registry.block("minecraft:shulker_box").defaultState(), "facing", "east");
            world.updateBlock(box, state);
            for (int i = 0; i < 3; i++) world.removeInvalidPistonLikeStuff(0);
            double dx = -0.01;
            double dy = 0;
            var pos = new Vec3(0.69, TOP + 0.25, FACE);
            f.place(pos, new Vec3(dx, dy, 0));
            blockEvent(f, box, 1, 1, state);
            for (int i = 0; i < 3; i++) {
                pos = pos.add(dx, dy, 0);
                check(move(f, pos, false));
                dx *= 0.8F;
                dy = dy * 0.8F - 0.005 + 0.1;
            }
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
            var travel = pos.add(dx, dy, 0);
            var shoved = new Vec3(FACE, travel.y, FACE);
            boolean sendsAfterShove = version.isNewerThanOrEquals(ClientVersion.V_26_3);
            var hop = move(f, sendsAfterShove ? shoved : travel, true);
            check(hop);
            assertNotNull(hop.getJavaBubbleHops());
            assertFalse(hop.getJavaBubbleHops().isEmpty());
            var carried = f.player.checkManager.getSimulationProcessor().getValidPlayerStartingVels();
            assertTrue(carried.containsAll(hop.getJavaBubbleHops()));
            var next = move(f, shoved.add(0, rise, 0), true);
            var shove = sendsAfterShove
                    ? JavaMovementEngine.shulkerBoxShoveAfterTravel(hop)
                    : next.getSimulationContext().getWorldData().getPistonPushes().getShulkerBoxShoveResult();
            assertNotNull(shove);
            assertTrue(shove.zeroX());
            assertTrue(shove.movement().x > 0);
            if (rise == HOP) assertTrue(next.followsColumnHop(hop));
            return next;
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
