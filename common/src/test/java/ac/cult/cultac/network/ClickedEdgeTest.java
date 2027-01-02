package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.visibility.BreakVisibility;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.visibility.ClientVisibilityProcessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * AABB#clip accepts a hit up to 1.0E-7 past the edge of a face. A player as far from the plane of a block's west face as
 * from the block that covers this face looks along the bisector: the ray passes the cover's edge and meets the face's.
 */
class ClickedEdgeTest {
    private static final Vec3 AT = new Vec3(0.699999988079071, FLOOR_Y, 1.300000011920929);
    private static final BlockPos BEHIND = new BlockPos(1, FLOOR_Y + 1, 0);

    @ParameterizedTest
    @CsvSource({"-135, 0", "-134, 1"})
    void aDigAtTheEdgeIsJudgedByTheLookItWasMadeWith(float yaw, int flags) throws Exception {
        try (var f = wall()) {
            var check = f.player.checkManager.getCheck(BreakVisibility.class);
            check.setEnabled(true);
            var dig = new ServerboundPlayerAction(PlayerAction.START_DESTROY_BLOCK, BEHIND, Direction.WEST, 1);
            var event = f.event(ServerboundPackets.PLAYER_ACTION, dig);
            check.onDig(event, f.player, dig);
            assertFalse(event.isCancelled());
            f.dig(PlayerAction.START_DESTROY_BLOCK, BEHIND, Direction.WEST);
            f.player.xRot = f.player.lastTickXRot = yaw;
            f.player.yRot = f.player.lastTickYRot = 0;
            f.tick(AT, true);
            assertEquals(flags, check.violations);
        }
    }

    @Test
    void aFaceWithNoEdgeInSightStaysHidden() throws Exception {
        try (var f = wall()) {
            var visibility = f.player.checkManager.getListener(ClientVisibilityProcessor.class);
            assertTrue(visibility.blockFaceHidden(BEHIND, Direction.WEST));
            assertTrue(visibility.edgeVisible(BEHIND, Direction.WEST));
            var deeper = BEHIND.relative(Direction.NORTH);
            assertTrue(visibility.blockFaceHidden(deeper, Direction.WEST));
            assertFalse(visibility.edgeVisible(deeper, Direction.WEST));
        }
    }

    @ParameterizedTest
    @CsvSource({"1.0, false", "0.999, true"})
    void aUseSaysWhetherItHitTheEdge(double z, boolean hidden) throws Exception {
        try (var f = wall()) {
            var visibility = f.player.checkManager.getListener(ClientVisibilityProcessor.class);
            var use = new ServerboundUseItemOn(
                    Hand.MAIN_HAND, BEHIND, Direction.WEST, new Vec3d(0, .62F, (float) z), false, false, 1);
            assertEquals(hidden, visibility.placeHidden(use));
        }
    }

    private static JavaTickFixture wall() throws Exception {
        var f = new JavaTickFixture();
        int stone = DataTables.defaults().registry().block("minecraft:stone").defaultState();
        f.place(AT, Vec3.ZERO);
        for (int x = 0; x <= 1; x++)
            for (int y = FLOOR_Y; y <= FLOOR_Y + 1; y++)
                for (int z = -1; z <= 0; z++) f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), stone);
        return f;
    }
}
