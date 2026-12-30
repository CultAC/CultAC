package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.protocol.value.BlockPos;
import org.junit.jupiter.api.Test;

class ClientOnlyBlocksRangeTest {
    @Test
    void aHeldPositionIsFoundOnlyInsideTheRange() {
        ClientOnlyBlocks blocks = new ClientOnlyBlocks();
        blocks.hold(BlockPos.asLong(-19, 76, -27), 1, 49, false, null);

        assertTrue(blocks.holdsWithin(-20, 75, -28, -18, 77, -26));
        assertTrue(blocks.holdsWithin(-19, 76, -27, -19, 76, -27));
        assertFalse(blocks.holdsWithin(-18, 75, -28, -17, 77, -26));
        assertFalse(blocks.holdsWithin(-20, 77, -28, -18, 78, -26));
        assertFalse(blocks.holdsWithin(-20, 75, -26, -18, 77, -25));
    }

    @Test
    void negativeHeightsUnpackSigned() {
        ClientOnlyBlocks blocks = new ClientOnlyBlocks();
        blocks.hold(BlockPos.asLong(1000, -60, 2000), 1, 1, false, null);

        assertTrue(blocks.holdsWithin(999, -61, 1999, 1001, -59, 2001));
        assertFalse(blocks.holdsWithin(999, 59, 1999, 1001, 61, 2001));
    }
}
