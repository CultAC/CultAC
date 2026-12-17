package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.Box;
import java.lang.management.ManagementFactory;
import org.junit.jupiter.api.Test;

class ClientItemPositionsTest {
    private static final Box AT_ORIGIN = new Box(0, 0, 0, 1, 2, 1);

    @Test
    void aLevelDropRemovesOnlyTheItemsSentBeforeIt() {
        var items = new ClientItemPositions();
        items.addSent(1, .5, 0, .5);
        items.handled(1);
        items.levelDropSent();
        items.addSent(2, 100, 0, 100);
        assertTrue(items.mayIntersect(AT_ORIGIN), "The client holds the old level until it handles the drop");
        items.levelDropHandled();
        assertFalse(items.mayIntersect(AT_ORIGIN));
        assertTrue(items.mayIntersect(new Box(100, 0, 100, 101, 1, 101)));
    }

    @Test
    void anUnprovenMoveKeepsEverySentPosition() {
        var items = new ClientItemPositions();
        items.addSent(1, .5, 0, .5);
        items.handled(1);
        items.moveSent(1, 100, 0, 100, false);
        items.moveSent(1, 200, 0, 200, false);
        assertTrue(items.mayIntersect(AT_ORIGIN));
        assertTrue(items.mayIntersect(new Box(100, 0, 100, 101, 1, 101)));
    }

    @Test
    void movingAHeldItemAllocatesNothing() {
        var items = new ClientItemPositions();
        items.addSent(1, .5, 0, .5);
        items.handled(1);
        var threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long thread = Thread.currentThread().threadId();
        for (int warm = 0; warm < 3; warm++) {
            long before = threads.getThreadAllocatedBytes(thread);
            for (int i = 0; i < 10_000; i++) {
                items.moveSent(1, i, 0, i, true);
                items.handled(1);
            }
            long allocated = threads.getThreadAllocatedBytes(thread) - before;
            if (warm == 2) assertEquals(0, allocated, "Item moves and their proofs allocate nothing");
        }
    }
}
