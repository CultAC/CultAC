package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedChunk;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedSection;
import org.junit.jupiter.api.Test;

/**
 * A received section whose count is 0 while it holds blocks keeps its contents through the pool when its client reads an
 * empty section as air and shows the contents again on the next block write (LevelChunk#getBlockState, from 1.21.11).
 */
class SectionPoolEmptyContentsTest {
    private static final int STONE = BlockIds.STONE.defaultState();

    @Test
    void anEmptySectionHoldingBlocksKeepsItsContents() {
        var pool = new SectionPool();
        var interned = pool.internRetained(emptyWithStone(), true);

        assertNotSame(SectionPool.canonicalAir(), interned);
        assertTrue(interned.isEmpty());
        assertEquals(STONE, interned.getStateId(CachedChunk.index(3, 4, 5)));
        assertSame(interned, pool.internRetained(emptyWithStone(), true));
    }

    @Test
    void anEmptySectionHoldingBlocksIsAirWithoutKeptContents() {
        assertSame(SectionPool.canonicalAir(), new SectionPool().internRetained(emptyWithStone(), false));
    }

    @Test
    void anEmptyAirSectionIsTheCanonicalAirSection() {
        var air = CachedSection.received(PalettedSection.blocks(), 0, -1);
        assertSame(SectionPool.canonicalAir(), new SectionPool().internRetained(air, true));
    }

    @Test
    void anEmptiedSectionWhosePaletteStillNamesABlockIsTheCanonicalAirSection() {
        PalettedSection states = PalettedSection.blocks();
        states.getAndSet(CachedChunk.index(0, 0, 0), STONE);
        states.getAndSet(CachedChunk.index(3, 4, 5), STONE);
        states.getAndSet(CachedChunk.index(0, 0, 0), 0);
        states.getAndSet(CachedChunk.index(3, 4, 5), 0);
        var emptied = CachedSection.received(states, 0, -1);
        assertTrue(emptied.maybeHas(state -> state == STONE), "the palette keeps the block");

        assertSame(SectionPool.canonicalAir(), new SectionPool().internRetained(emptied, true));
    }

    private static CachedSection emptyWithStone() {
        PalettedSection states = PalettedSection.blocks();
        states.getAndSet(CachedChunk.index(0, 0, 0), STONE);
        states.getAndSet(CachedChunk.index(3, 4, 5), STONE);
        return CachedSection.received(states, 0, -1);
    }
}
