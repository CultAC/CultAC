package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.utils.latency.CompensatedWorld.CachedSection;
import io.netty.buffer.Unpooled;
import java.util.Arrays;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

/** Packed sections hold exactly the words they were made from, and a write to one reaches no other section. */
class PackedCellsTest {
    private final SplittableRandom random = new SplittableRandom(0x9ACCEDL);
    private final byte[] codeScratch = new byte[PackedCells.SCRATCH_CODES];
    private final long[] wordScratch = new long[PackedCells.SCRATCH_WORDS];

    @Test
    void everyCellAndEveryWordComesBack() {
        int[] packedByWidth = new int[9];
        for (int round = 0; round < 4000; round++) {
            int bits = 4 + random.nextInt(5);
            int[] codes = layout(round % 5, 1 << bits);
            long[] words = words(codes, bits);
            dirtyScratch();
            long[] packed = PackedCells.pack(words, bits, codeScratch, wordScratch);
            if (packed == null) continue;
            packedByWidth[bits]++;
            assertTrue(packed.length * 4 <= words.length * 3);
            for (int i = 0; i < 4096; i++) assertEquals(codes[i], PackedCells.code(packed, bits, i));
            long[] back = new long[PackedCells.SCRATCH_WORDS];
            dirtyScratch();
            Arrays.fill(back, -1);
            PackedCells.unpack(packed, bits, back, codeScratch);
            assertArrayEquals(words, Arrays.copyOf(back, words.length));
            dirtyScratch();
            assertArrayEquals(packed, PackedCells.pack(words, bits, codeScratch, wordScratch));
            assertEquals(Arrays.stream(codes).allMatch(code -> code == codes[0]), PackedCells.uniform(packed));
        }
        for (int bits = 4; bits <= 8; bits++) assertTrue(packedByWidth[bits] > 50, bits + " bits");
    }

    @Test
    void noiseAndStrayBitsStayAsTheyAre() {
        int[] noise = new int[4096];
        for (int i = 0; i < noise.length; i++) noise[i] = random.nextInt(16);
        assertNull(PackedCells.pack(words(noise, 4), 4, codeScratch, wordScratch));
        for (int bits : new int[] {5, 6, 7}) {
            long[] words = words(new int[4096], bits);
            assertNotNull(PackedCells.pack(words, bits, codeScratch, wordScratch));
            words[3] |= 1L << 63;
            assertNull(PackedCells.pack(words, bits, codeScratch, wordScratch));
        }
    }

    @Test
    void aPackedSectionReadsHashesAndEncodesAsItsPlainTwin() {
        for (int round = 0; round < 300; round++) {
            var plain = section(layout(round % 4, 2 + random.nextInt(60)));
            var packed = plain.copy();
            packed.pack();
            assertSame(plain, packed);
            var copy = packed.copy();
            var view = packed.copyOnWrite();
            for (int write = 0; write < 40; write++) {
                int index = random.nextInt(4096), state = random.nextInt(900);
                assertEquals(plain.getAndSet(index, state), packed.getAndSet(index, state));
            }
            assertSame(plain, packed);
            assertSame(copy, view);
            packed.pack();
            assertSame(plain, packed);
        }
    }

    @Test
    void playersSharingAPackedSectionSeeOnlyTheirOwnWrites() {
        var pool = SectionPool.forChunk("test:packed", 3, 1, 4);
        int[] codes = layout(1, 9);
        var first = pool.internRetained(new CachedSection(section(codes)));
        var second = pool.internRetained(new CachedSection(section(codes)));
        org.junit.jupiter.api.Assertions.assertSame(first, second);
        var own = second.mutableCopy();
        pool.releaseSectionReference(second);
        int before = first.getStateId(77);
        own.setStateId(77, before + 1);
        assertEquals(before, first.getStateId(77));
        assertEquals(before + 1, own.getStateId(77));
        assertTrue(pool.detachForSingleReferenceMutation(first));
        first.setStateId(78, before + 2);
        assertEquals(before + 2, first.getStateId(78));
        assertEquals(0, pool.nonUniformPoolSize());
    }

    private static void assertSame(PalettedSection expected, PalettedSection actual) {
        assertArrayEquals(expected.values(), actual.values());
        assertEquals(expected.contentHash(), actual.contentHash());
        assertEquals(expected.isUniform(), actual.isUniform());
        assertEquals(expected.wireFingerprint(), actual.wireFingerprint());
        assertTrue(expected.sameContents(actual) && actual.sameContents(expected));
        var left = Unpooled.buffer();
        var right = Unpooled.buffer();
        expected.write(left);
        actual.write(right);
        assertEquals(left, right);
        assertEquals(left.readableBytes(), actual.writtenBytes());
        byte[] bytes = new byte[actual.writtenBytes()];
        assertEquals(bytes.length, actual.write(bytes, 0));
        assertEquals(left, Unpooled.wrappedBuffer(bytes));
        assertEquals(
                PalettedSection.MATCHED,
                actual.skipIfEncodes(
                        right,
                        false,
                        PalettedSection.BLOCK_STATES,
                        java.util.function.IntUnaryOperator.identity(),
                        PalettedSection.BLOCK_STATES,
                        PalettedSection.NO_WORD_COPY));
        long[] weights = new long[PalettedSection.BLOCK_STATES];
        for (int i = 0; i < weights.length; i++) weights[i] = i % 7;
        assertEquals(expected.weightSumWithin(weights), actual.weightSumWithin(weights));
    }

    private static PalettedSection section(int[] states) {
        var section = PalettedSection.blocks();
        for (int i = 0; i < states.length; i++) section.getAndSet(i, states[i] + 1);
        return PalettedSection.readBlocks(written(section));
    }

    private static io.netty.buffer.ByteBuf written(PalettedSection section) {
        var out = Unpooled.buffer();
        section.write(out);
        return out;
    }

    /** Layers, hills, single blocks in one material, mixed cubes, or one code alone. */
    private int[] layout(int kind, int limit) {
        int[] codes = new int[4096];
        int base = random.nextInt(limit), other = random.nextInt(limit);
        for (int i = 0; i < codes.length; i++) {
            int x = i & 15, z = i >> 4 & 15, y = i >> 8;
            codes[i] = switch (kind) {
                case 0 -> y < 5 ? base : y < 7 ? other : 0;
                case 1 -> y < 6 + (x * 3 + z) / 12 ? base : random.nextInt(40) == 0 ? random.nextInt(limit) : other;
                case 2 -> random.nextInt(60) == 0 ? random.nextInt(limit) : base;
                case 3 -> (x >> 2) + (z >> 2) + (y >> 2) == 3 ? random.nextInt(limit) : base;
                default -> base;
            };
        }
        return codes;
    }

    private static long[] words(int[] codes, int bits) {
        int perWord = 64 / bits;
        long[] words = new long[(4096 + perWord - 1) / perWord];
        for (int i = 0; i < 4096; i++) words[i / perWord] |= (long) codes[i] << i % perWord * bits;
        return words;
    }

    private void dirtyScratch() {
        for (int i = 0; i < wordScratch.length; i++) wordScratch[i] = random.nextLong();
        random.nextBytes(codeScratch);
    }
}
