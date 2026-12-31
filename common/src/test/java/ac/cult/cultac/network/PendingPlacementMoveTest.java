package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.network.ClientOnlyBlockPositionTest.Client;
import ac.cult.cultac.network.ServerUseLimitTest.Session;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A movement beside a placement the server has not answered is made in one of two levels: the one with the block
 * MultiPlayerGameMode#useItemOn predicted, or the one where the client's own prediction changed nothing.
 */
class PendingPlacementMoveTest {
    private static final float WEST = 90F;
    private static final int STONE = state("stone");
    private static final ServerboundPlayerInput BACK =
            new ServerboundPlayerInput(false, true, false, false, false, false, false);
    /** The box ends 0.01 short of the block east of it. */
    private static final Vec3 BESIDE = new Vec3(0.69, FLOOR_Y, 0.5);

    private static final BlockPos AHEAD = new BlockPos(1, FLOOR_Y - 1, 0);

    @Test
    void aMoveNeitherLevelHoldsIsFlagged() throws Exception {
        try (var s = new Session(6, BESIDE, WEST, 90F)) {
            unanswered(s);

            s.move(new Vec3(BESIDE.x, BESIDE.y + 0.6, BESIDE.z), false);
            s.endTick();

            assertFalse(s.flags.isEmpty(), "a rise without a jump beside the placement");
            assertEquals(BESIDE.y, s.highest);
            assertEquals(STONE, s.world(AHEAD.above()));
        }
    }

    @Test
    void aWalkThroughABlockTheClientDidNotPredictIsReturnedWithoutAFlag() throws Exception {
        try (var s = new Session(6, BESIDE, WEST, 90F)) {
            var client = unanswered(s);

            s.f.input(BACK);
            client.step(WEST, true);

            assertTrue(s.flags.isEmpty(), s.flags.toString());
            assertTrue(s.f.player.getSetbackTeleportUtil().isPendingSetback(), "the client is resynced");
            assertEquals(BESIDE.x, s.furthestEast, "the server does not receive the step");
            assertEquals(STONE, s.world(AHEAD.above()));
        }
    }

    /** A client at {@link #BESIDE} with a placement on {@link #AHEAD} the server has yet to answer. */
    private static Client unanswered(Session s) {
        s.answerLate = 40;
        var client = new Client(s, BESIDE);
        s.move(BESIDE, true);
        s.endTick();
        s.settle();
        client.place(AHEAD, Direction.UP);
        s.endTick();
        assertEquals(STONE, s.world(AHEAD.above()));
        assertTrue(s.flags.isEmpty(), s.flags.toString());
        return client;
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }
}
