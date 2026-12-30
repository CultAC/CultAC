package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.visibility.BreakVisibility;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Minecraft#tick picks once and handleKeybinds then digs, so every dig of a tick is judged with the blocks from before
 * its first one. The client ran a tick whose end a timer rejects, and the next one picks the blocks it left.
 */
class RejectedTickSelectionTest {
    /** Breaks at once in an empty hand. */
    private static final BlockPos FRONT = new BlockPos(1, FLOOR_Y + 1, 0);

    private static final BlockPos BEHIND = FRONT.relative(Direction.EAST);
    private static final int SLIME =
            DataTables.defaults().registry().block("minecraft:slime_block").defaultState();

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aTickAfterARejectedOnePicksThroughTheBlockItBroke(ClientVersion version) throws Exception {
        try (var t = new Digs(version)) {
            t.dig(FRONT);
            t.f.rejectedTickEnd(t.f::tickEnd);
            t.dig(BEHIND);
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void aTickAfterAnAcceptedOnePicksThroughTheBlockItBroke() throws Exception {
        try (var t = new Digs(ClientVersion.V_26_3)) {
            t.dig(FRONT);
            t.f.tickEnd();
            t.dig(BEHIND);
            assertEquals(0, t.check.getViolations());
        }
    }

    @Test
    void theSameTickDoesNotPickThroughTheBlockItBroke() throws Exception {
        try (var t = new Digs(ClientVersion.V_26_3)) {
            t.dig(FRONT);
            t.dig(BEHIND);
            assertEquals(1, t.check.getViolations());
        }
    }

    @Test
    void aTickAfterARejectedOneDoesNotPickThroughABlockThatStands() throws Exception {
        try (var t = new Digs(ClientVersion.V_26_3)) {
            t.f.player.compensatedWorld.updateBlock(FRONT, BlockIds.STONE.defaultState());
            t.dig(FRONT);
            t.f.rejectedTickEnd(t.f::tickEnd);
            t.dig(BEHIND);
            assertEquals(1, t.check.getViolations());
        }
    }

    private static final class Digs implements AutoCloseable {
        final JavaTickFixture f;
        final Check check;

        Digs(ClientVersion version) throws Exception {
            f = new JavaTickFixture(ProtocolVersion.MODEL, version);
            f.player.checkManager.allChecks.values().forEach(other -> other.setEnabled(false));
            check = f.player.checkManager.getCheck(BreakVisibility.class);
            check.setEnabled(true);
            f.player.compensatedWorld.updateBlock(FRONT, SLIME);
            f.player.compensatedWorld.updateBlock(BEHIND, BlockIds.STONE.defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            f.place(new Vec3(0.5, FLOOR_Y, 0.5), Vec3.ZERO);
            f.tickEnd();
        }

        void dig(BlockPos position) {
            var packet =
                    new ServerboundPlayerAction(PlayerAction.START_DESTROY_BLOCK, position, Direction.WEST, 0);
            f.player.checkManager.dispatchEarlyReceive(f.event(ServerboundPackets.PLAYER_ACTION, packet));
            f.dig(PlayerAction.START_DESTROY_BLOCK, position, Direction.WEST);
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }
}
