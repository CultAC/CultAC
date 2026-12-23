package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.breaking.PositionBreakB;
import ac.cult.cultac.checks.impl.visibility.BreakVisibility;
import ac.cult.cultac.network.ServerUseLimitTest.Session;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * MultiPlayerGameMode#startDestroyBlock sends ABORT for the old block and START for the new one with one face. The
 * client sends that START whether or not a check then cancels it.
 */
class RejectedStartFaceTest {
    private static final int STONE = DataTables.defaults()
            .registry()
            .block("minecraft:stone")
            .defaultState();
    private static final BlockPos FIRST = new BlockPos(2, FLOOR_Y + 1, 0);
    private static final BlockPos BESIDE = FIRST.relative(Direction.SOUTH);
    /** Behind {@link #BESIDE}, whose west face no ray from the player's eyes reaches. */
    private static final BlockPos HIDDEN = BESIDE.relative(Direction.EAST);

    @Test
    void theAbortAfterARejectedStartOfTheSameFaceIsQuiet() throws Exception {
        try (var s = digging()) {
            s.dig(FIRST, Direction.WEST, PlayerAction.ABORT_DESTROY_BLOCK);
            s.dig(HIDDEN, Direction.WEST);
            assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
            assertEquals(1, s.f.player.cancelledPackets.get(), "the START is cancelled");

            s.endTick();
            s.dig(HIDDEN, Direction.NORTH, PlayerAction.ABORT_DESTROY_BLOCK);
            s.dig(FIRST, Direction.NORTH);
            assertFalse(s.flags.containsKey("PositionBreakB"), s.flags.toString());
        }
    }

    @Test
    void aRejectedStartOfAnotherFaceThanItsAbortFlags() throws Exception {
        try (var s = digging()) {
            s.dig(FIRST, Direction.NORTH, PlayerAction.ABORT_DESTROY_BLOCK);
            s.dig(HIDDEN, Direction.WEST);
            assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), s.flags.toString());
            assertEquals(1, s.f.player.cancelledPackets.get(), "the START is cancelled");
            assertEquals(1, s.flags.getOrDefault("PositionBreakB", 0), s.flags.toString());
        }
    }

    @Test
    void anAbortOfAFaceWithNoStartAfterItFlagsAtTheNextDig() throws Exception {
        try (var s = digging()) {
            s.dig(FIRST, Direction.WEST, PlayerAction.ABORT_DESTROY_BLOCK);
            s.endTick();
            s.dig(BESIDE, Direction.NORTH, PlayerAction.ABORT_DESTROY_BLOCK);
            assertEquals(1, s.flags.getOrDefault("PositionBreakB", 0), s.flags.toString());
        }
    }

    /** A START on {@link #FIRST} the client has not finished. */
    private static Session digging() throws Exception {
        var s = Session.withBreakChecks(40);
        s.f.player.checkManager.getCheck(PositionBreakB.class).setEnabled(true);
        s.f.player.checkManager.getCheck(BreakVisibility.class).setEnabled(true);
        for (BlockPos pos : new BlockPos[] {FIRST, BESIDE, HIDDEN}) s.f.player.compensatedWorld.updateBlock(pos, STONE);
        for (int tick = 0; tick < 3; tick++) s.f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        s.readsTeleports = true;
        s.move(new Vec3(0.5, FLOOR_Y, 0.5), true);
        s.endTick();
        s.settle();
        s.dig(FIRST, Direction.WEST);
        s.endTick();
        s.flags.clear();
        s.f.player.cancelledPackets.set(0);
        return s;
    }
}
