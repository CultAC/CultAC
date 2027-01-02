package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import ac.cult.cultac.utils.latency.CompensatedWorld.CachedSection;
import org.junit.jupiter.api.Test;

/** Players who hold the same column hold its arrays once, until one of them changes it or all have left it. */
class SharedColumnTest {
    private static final String WORLD = "test:shared-column";

    @Test
    void equalHeightsAreOneArrayAndAWriteStaysWithItsPlayer() {
        SectionPoolRegistry.retainChunk(WORLD, 1, 2, 24);
        SectionPoolRegistry.retainChunk(WORLD, 1, 2, 24);
        long[] sent = heights(70);
        long[] first = SectionPoolRegistry.sharedHeights(WORLD, 1, 2, sent);
        long[] second = SectionPoolRegistry.sharedHeights(WORLD, 1, 2, heights(70));
        assertSame(first, second);
        assertNotSame(first, SectionPoolRegistry.sharedHeights(WORLD, 1, 2, heights(71)));

        var one = new MotionHeightmap(384);
        var two = new MotionHeightmap(384);
        one.share(first);
        two.share(first);
        assertEquals(70, one.get(5));
        one.update(5, 90, 1, index -> 0, state -> state == 1);
        assertEquals(91, one.get(5));
        assertEquals(70, two.get(5));
        assertArrayEquals(heights(70), first);

        SectionPoolRegistry.releaseChunk(WORLD, 1, 2, 24);
        SectionPoolRegistry.releaseChunk(WORLD, 1, 2, 24);
        long[] later = heights(71);
        assertSame(later, SectionPoolRegistry.sharedHeights(WORLD, 1, 2, later));
        assertEquals(
                0,
                SectionPoolRegistry.dimensionStats().stream()
                        .filter(stats -> stats.dimension().equals(WORLD))
                        .count());
    }

    @Test
    void onlyTheVerySameSectionsShareAnArray() {
        SectionPoolRegistry.retainChunk(WORLD, 3, 4, 2);
        var stone = section(1);
        var other = section(1);
        var held = SectionPoolRegistry.sharedSections(WORLD, 3, 4, new CachedSection[] {stone, null});
        assertSame(held, SectionPoolRegistry.sharedSections(WORLD, 3, 4, new CachedSection[] {stone, null}));
        var different = new CachedSection[] {other, null};
        assertSame(different, SectionPoolRegistry.sharedSections(WORLD, 3, 4, different));
        assertSame(stone, held[0]);
        SectionPoolRegistry.releaseChunk(WORLD, 3, 4, 2);
    }

    @Test
    void anUnsentHeightMapIsZeroEverywhere() {
        var map = new MotionHeightmap(384);
        for (int column = 0; column < 256; column++) assertEquals(0, map.get(column));
        map.update(9, 4, 1, index -> 0, state -> state == 1);
        assertEquals(5, map.get(9));
        assertEquals(0, map.get(8));
    }

    private static CachedSection section(int state) {
        var states = PalettedSection.blocks();
        states.getAndSet(0, state);
        return new CachedSection(states);
    }

    /** Nine bits a column, seven a word, as a client sends a world of 384 blocks. */
    private static long[] heights(int height) {
        long[] words = new long[37];
        for (int i = 0; i < 256; i++) words[i / 7] |= (long) height << i % 7 * 9;
        return words;
    }
}
