package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import org.junit.jupiter.api.Test;

/**
 * SimulationProcessor#powderSnowInReach's CompensatedWorld#containsBlock answers as the getBlockStateIdAt scan of every
 * cell did, selection snapshot included, while skipping sections and columns that cannot hold the block.
 */
class JavaPowderSnowReachScanTest {
    @Test
    void aHugeBoxVisitsOnlyTheStoredColumns() throws Exception {
        try (var f = new JavaTickFixture()) {
            CompensatedWorld blocks = f.player.compensatedWorld;
            int max = Integer.MAX_VALUE, min = Integer.MIN_VALUE;
            long start = System.nanoTime();
            assertFalse(blocks.containsBlock(min, min, min, max, max, max, BlockIds.POWDER_SNOW));
            blocks.updateBlock(new BlockPos(5, 70, -9), BlockIds.POWDER_SNOW.defaultState());
            assertTrue(blocks.containsBlock(min, min, min, max, max, max, BlockIds.POWDER_SNOW));
            // A cell-by-cell scan of this box never ends: its int loop wraps.
            assertTrue(System.nanoTime() - start < 1_000_000_000L);
        }
    }

}
