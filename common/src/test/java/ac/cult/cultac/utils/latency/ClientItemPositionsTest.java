package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.Box;
import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import org.junit.jupiter.api.Test;

class ClientItemPositionsTest {
    private static final Box AT_ORIGIN = new Box(0, 0, 0, 1, 2, 1);
    private static final Box FAR = new Box(1000, 0, 1000, 1001, 2, 1001);

    @Test
    void aLevelDropRemovesOnlyTheItemsSentBeforeIt() {
        var items = new ClientItemPositions();
        items.addSent(1, .5, 0, .5);
        items.handled(1);
        rest(items, 1, .5, 0, .5);
        items.levelDropSent();
        items.addSent(2, 100, 0, 100);
        items.handled(2);
        rest(items, 2, 100, 0, 100);
        assertTrue(items.mayIntersect(AT_ORIGIN), "The client holds the old level until it handles the drop");
        items.levelDropHandled();
        assertFalse(items.mayIntersect(AT_ORIGIN));
        assertTrue(items.mayIntersect(new Box(100, 0, 100, 101, 1, 101)));
    }

    @Test
    void anItemMayBeAnywhereUntilAHandledMoveShowsItStillOnTheGround() {
        var items = new ClientItemPositions();
        items.addSent(1, .5, 0, .5);
        items.handled(1);
        assertTrue(items.mayIntersect(FAR), "A spawned item carries its spawn velocity");
        items.moveSent(1, .5, 0, .5, false);
        items.handled(1);
        assertTrue(items.mayIntersect(FAR), "An item in the air falls");
        items.moveSent(1, 2.5, 0, .5, true);
        items.handled(1);
        assertTrue(items.mayIntersect(FAR), "An item that moved on the ground may still slide");
        items.moveSent(1, 2.5, 0, .5, true);
        assertTrue(items.mayIntersect(FAR), "The client has not handled the move that shows it at rest");
        items.handled(1);
        assertFalse(items.mayIntersect(FAR));
        assertTrue(items.mayIntersect(AT_ORIGIN), "An item at rest may still drift");
    }

    @Test
    void aVelocityOrAMountSetsAnItemAtRestMoving() {
        var items = new ClientItemPositions();
        items.addSent(1, .5, 0, .5);
        items.handled(1);
        rest(items, 1, .5, 0, .5);
        items.motionSent(1, 0, 0, 0);
        assertFalse(items.mayIntersect(FAR), "A zero velocity keeps an item at rest");
        items.motionSent(1, 0, 0.3, 0);
        assertTrue(items.mayIntersect(FAR));
        rest(items, 1, .5, 0, .5);
        items.movingSent(1);
        assertTrue(items.mayIntersect(FAR), "The client carries a riding item with its vehicle");
        items.moveSent(1, .5, 0, .5, true);
        items.motionSent(1, 0.2, 0, 0);
        items.handled(1);
        assertTrue(items.mayIntersect(FAR), "A velocity sent after the rest sets it moving again");
        rest(items, 1, .5, 0, .5);
        assertFalse(items.mayIntersect(FAR));
    }

    @Test
    void aPredictedChangeOfTheBlockUnderARestingItemSetsItMovingUntilANewRest() {
        var items = new ClientItemPositions();
        items.addSent(1, .5, 1, .5);
        items.handled(1);
        rest(items, 1, .5, 1, .5);
        items.addSent(2, 5.5, 1, .5);
        items.handled(2);
        rest(items, 2, 5.5, 1, .5);
        items.predictedBlockChange(0, -1, 0);
        items.predictedBlockChange(5, 3, 0);
        items.predictedBlockChange(1, 0, 0);
        assertFalse(items.mayIntersect(FAR), "Neither item rests on or above a changed block");
        // A rest the server sent before it knew of the change: the client handles it after, over the hole.
        items.moveSent(1, .5, 1, .5, true);
        items.predictedBlockChange(0, 0, 0);
        assertTrue(items.mayIntersect(FAR));
        items.handled(1);
        assertTrue(items.mayIntersect(FAR), "The rest sent before the change shows nothing after it");
        rest(items, 1, .5, 1, .5);
        assertFalse(items.mayIntersect(FAR), "A rejected break leaves the item where a new rest shows it");
    }

    @Test
    void aMovingItemCountsUntilItsRemovalIsHandled() {
        var items = new ClientItemPositions();
        items.addSent(1, .5, 0, .5);
        items.handled(1);
        items.removeSent(1);
        assertTrue(items.mayIntersect(FAR));
        items.handled(1);
        assertFalse(items.mayIntersect(FAR));
        assertFalse(items.mayIntersect(AT_ORIGIN));
    }

    @Test
    void movingAHeldItemAllocatesNothing() {
        var items = new ClientItemPositions();
        items.addSent(1, .5, 0, .5);
        items.handled(1);
        var threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        long thread = Thread.currentThread().threadId();
        for (int warm = 0; warm < 3; warm++) {
            long before = threads.getThreadAllocatedBytes(thread);
            for (int i = 0; i < 10_000; i++) {
                items.moveSent(1, i, 0, i, true);
                items.handled(1);
                items.motionSent(1, i, 0, 0);
            }
            long allocated = threads.getThreadAllocatedBytes(thread) - before;
            if (warm == 2) assertEquals(0, allocated, "Item moves and their proofs allocate nothing");
        }
    }

    private static void rest(ClientItemPositions items, int id, double x, double y, double z) {
        items.moveSent(id, x, y, z, true);
        items.handled(id);
    }
}
