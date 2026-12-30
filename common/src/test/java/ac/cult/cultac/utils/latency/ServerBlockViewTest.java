package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.protocol.value.BlockPos;
import org.junit.jupiter.api.Test;

class ServerBlockViewTest {
    private static final long POS = BlockPos.asLong(17, 64, -3);

    @Test
    void manySentChunksKeepUpdatesOfOtherColumnsAndLaterOnes() {
        var view = new ServerBlockView();
        long other = BlockPos.asLong(15, 64, -3);
        view.sent(POS, 5);
        view.sent(other, 6);
        view.columnSent(1, -1);
        view.sent(POS, 7);
        for (int chunkX = 100; chunkX < 400; chunkX++) view.columnSent(chunkX, 0);
        assertEquals(7, view.sentState(POS));
        assertEquals(6, view.sentState(other));
        view.columnSent(1, -1);
        for (int chunkX = 100; chunkX < 400; chunkX++) view.columnSent(chunkX, 1);
        assertEquals(ServerBlockView.UNKNOWN, view.sentState(POS));
        assertEquals(6, view.sentState(other));
    }

    @Test
    void handlesZeroPositionNegativeCoordsAndLargeBursts() {
        var view = new ServerBlockView();
        long origin = BlockPos.asLong(0, 0, 0);
        long neg = BlockPos.asLong(-17, -64, -33);
        long originId = view.sent(origin, 11);
        long negId = view.sent(neg, 22);
        assertEquals(11, view.sentState(origin));
        assertEquals(originId, view.sentId(origin));
        assertEquals(22, view.sentState(neg));
        assertEquals(negId, view.sentId(neg));

        view.columnSent(-2, -3); // covers (-17 >> 4 = -2, -33 >> 4 = -3)
        assertEquals(ServerBlockView.UNKNOWN, view.sentState(neg));
        assertEquals(0L, view.sentId(neg));
        assertEquals(11, view.sentState(origin));

        view.applied(origin, originId);
        view.applied(neg, negId);
        assertEquals(ServerBlockView.UNKNOWN, view.sentState(origin));

        // Burst past MAX_RETAINED_CAPACITY and drain cleanly across multiple cycles
        int burst = 700;
        view.ensureCapacity(burst);
        long base = view.lastIssuedId();
        for (int i = 0; i < burst; i++) {
            long p = BlockPos.asLong(i - 350, (i & 63) - 32, (i * 7) - 1000);
            assertEquals(base + i + 1, view.sent(p, i + 100));
        }
        for (int i = 0; i < burst; i++) {
            long p = BlockPos.asLong(i - 350, (i & 63) - 32, (i * 7) - 1000);
            assertEquals(i + 100, view.sentState(p));
        }
        for (int i = 0; i < burst; i++) {
            long p = BlockPos.asLong(i - 350, (i & 63) - 32, (i * 7) - 1000);
            view.applied(p, base + i + 1);
        }
        for (int i = 0; i < burst; i++) {
            long p = BlockPos.asLong(i - 350, (i & 63) - 32, (i * 7) - 1000);
            assertEquals(ServerBlockView.UNKNOWN, view.sentState(p));
        }
    }
}
