package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedChunk;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedSection;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

class PalettedBiomeSectionParityTest {
    private static final int REGISTRY = 70;

    @Test
    void palettedBiomesMatchExpandedArraysAcrossUniform64And4096Sections() {
        SectionStore.clear();
        var random = new SplittableRandom(0xB10E5L);
        for (ProtocolVersion version : List.of(ProtocolVersion.V1_21_4, ProtocolVersion.V26_3, ProtocolVersion.V26_4)) {
            int cells = PalettedSection.biomeCells(version);
            int maxLocal = version.atLeast(ProtocolVersion.V26_4) ? 8 : 3;
            int sectionCount = 6;
            PalettedSection[] paletted = new PalettedSection[sectionCount];
            int[][] expanded = new int[sectionCount][];
            for (int s = 0; s < sectionCount; s++) {
                byte[] wire = switch (s) {
                    case 0 -> singleWire(version, random.nextInt(REGISTRY));
                    case 1 -> localWire(version, 1, 2, random);
                    case 2 -> localWire(version, Math.min(2, maxLocal), 3, random);
                    case 3 -> localWire(version, maxLocal, Math.min(1 << maxLocal, REGISTRY), random);
                    case 4 -> globalWire(version, random);
                    default -> localWire(version, Math.min(3, maxLocal), 5, random);
                };
                ByteBuf refBuf = Unpooled.wrappedBuffer(wire);
                ByteBuf sharedBuf = Unpooled.wrappedBuffer(wire);
                try {
                    PalettedSection ref = PalettedSection.readBiomes(refBuf, version, REGISTRY);
                    expanded[s] = ref.values();
                    paletted[s] = PalettedSection.readSharedBiomes(
                            sharedBuf, version, REGISTRY, IntUnaryOperator.identity(), REGISTRY);
                    assertEquals(refBuf.readerIndex(), sharedBuf.readerIndex());
                } finally {
                    refBuf.release();
                    sharedBuf.release();
                }
            }
            var expectedChunk = new CachedChunk(new CachedSection[sectionCount], 0, List.of(), expanded);
            var actualChunk = CachedChunk.received(new CachedSection[sectionCount], 0, List.of(), paletted);
            assertEquals(expectedChunk.holdsBlockBiomes(), actualChunk.holdsBlockBiomes());
            assertEquals(cells == 4096, actualChunk.holdsBlockBiomes());

            for (int section : new int[] {-5, -1, 0, 1, 2, 3, 4, 5, 6, 99}) {
                for (int qy = 0; qy < 4; qy++) {
                    for (int qz = 0; qz < 4; qz++) {
                        for (int qx = 0; qx < 4; qx++) {
                            assertEquals(
                                    expectedChunk.biomeAt(section, qx, qy, qz),
                                    actualChunk.biomeAt(section, qx, qy, qz),
                                    version + " s=" + section);
                        }
                    }
                }
            }
            if (cells == 4096) {
                for (int section = 0; section < sectionCount; section++) {
                    for (int y = 0; y < 16; y++) {
                        for (int z = 0; z < 16; z++) {
                            for (int x = 0; x < 16; x++) {
                                assertEquals(
                                        expectedChunk.blockBiomeAt(section, x, y, z),
                                        actualChunk.blockBiomeAt(section, x, y, z),
                                        "s=" + section);
                            }
                        }
                    }
                }
                assertThrows(ArrayIndexOutOfBoundsException.class, () -> actualChunk.blockBiomeAt(-1, 0, 0, 0));
                assertThrows(
                        ArrayIndexOutOfBoundsException.class, () -> actualChunk.blockBiomeAt(sectionCount, 0, 0, 0));
            }
        }
    }

    @Test
    void replaceBiomesPreservesAtomicityCopiesMutableSectionsAndValidatesCodes() {
        SectionStore.clear();
        var random = new SplittableRandom(0x4701L);
        byte[] validWire = localWire(ProtocolVersion.V26_4, 2, 4, random);
        byte[] invalidLocalWire = invalidLocalWire(ProtocolVersion.V26_4, 2, 3);
        byte[] invalidGlobalWire = invalidGlobalWire(ProtocolVersion.V26_4);

        PalettedSection mutable = PalettedSection.readBiomes(
                Unpooled.wrappedBuffer(validWire), ProtocolVersion.V26_4, REGISTRY);
        int originalCell0 = mutable.get(0);
        int replacement = (originalCell0 + 1) % REGISTRY;
        var chunk = new CachedChunk(new CachedSection[2], 0);
        assertThrows(IllegalStateException.class, () -> chunk.biomeAt(0, 0, 0, 0));
        assertThrows(IllegalStateException.class, () -> chunk.blockBiomeAt(0, 0, 0, 0));

        PalettedSection single = PalettedSection.readSharedBiomes(
                Unpooled.wrappedBuffer(singleWire(ProtocolVersion.V26_4, 12)), REGISTRY);
        chunk.replaceBiomes(new PalettedSection[] {mutable, single});
        mutable.getAndSet(0, replacement);
        assertEquals(originalCell0, chunk.blockBiomeAt(0, 0, 0, 0));
        assertEquals(12, chunk.blockBiomeAt(1, 15, 15, 15));

        SectionStore.clear();
        PalettedSection invalidLocal = PalettedSection.readSharedBiomes(
                Unpooled.wrappedBuffer(invalidLocalWire), REGISTRY);
        assertEquals(0, SectionStore.biomeSize());
        var localError = assertThrows(
                IllegalStateException.class, () -> chunk.replaceBiomes(new PalettedSection[] {invalidLocal, single}));
        assertEquals("Missing section palette entry 3", localError.getMessage());
        assertEquals(originalCell0, chunk.blockBiomeAt(0, 0, 0, 0));

        PalettedSection invalidGlobal = PalettedSection.readSharedBiomes(
                Unpooled.wrappedBuffer(invalidGlobalWire), REGISTRY);
        var globalError = assertThrows(
                IllegalStateException.class, () -> chunk.replaceBiomes(new PalettedSection[] {invalidGlobal, single}));
        assertEquals("Missing section registry ID " + REGISTRY, globalError.getMessage());
        assertEquals(originalCell0, chunk.blockBiomeAt(0, 0, 0, 0));

        assertThrows(
                IllegalArgumentException.class,
                () -> chunk.replaceBiomes(new PalettedSection[] {single}));
        PalettedSection noise = PalettedSection.readSharedBiomes(
                Unpooled.wrappedBuffer(singleWire(ProtocolVersion.V26_3, 5)),
                ProtocolVersion.V26_3,
                REGISTRY,
                IntUnaryOperator.identity(),
                REGISTRY);
        var sizeError = assertThrows(
                IllegalArgumentException.class, () -> chunk.replaceBiomes(new PalettedSection[] {single, noise}));
        assertEquals("Biome section must contain 4096 values", sizeError.getMessage());

        chunk.replaceBiomes((PalettedSection[]) null);
        assertFalse(chunk.holdsBlockBiomes());
        assertThrows(IllegalStateException.class, () -> chunk.biomeAt(0, 0, 0, 0));
    }

    @Test
    void sectionStoreSharesImmutableBiomesHandlesCollisionsAndIsThreadSafe() throws Exception {
        SectionStore.clear();
        var random = new SplittableRandom(0x5702BL);
        byte[] firstWire = localWire(ProtocolVersion.V26_4, 2, 4, random);
        byte[] secondWire = firstWire.clone();
        secondWire[secondWire.length - 1] ^= 0x01;

        long hitsBefore = SectionStore.biomeHitCounter.sum();
        PalettedSection first = PalettedSection.readSharedBiomes(Unpooled.wrappedBuffer(firstWire), REGISTRY);
        PalettedSection firstAgain = PalettedSection.readSharedBiomes(Unpooled.wrappedBuffer(firstWire), REGISTRY);
        assertSame(first, firstAgain);
        assertTrue(SectionStore.biomeHitCounter.sum() > hitsBefore);
        assertTrue(SectionStore.biomeSize() > 0);
        assertThrows(IllegalStateException.class, () -> first.getAndSet(0, 1));

        // Force a fingerprint collision with a distinct section and confirm exact comparison rejects it.
        long fp = SectionStore.biomeFingerprint(Unpooled.wrappedBuffer(firstWire), 4096, 8, false);
        PalettedSection secondRead =
                PalettedSection.readBiomes(Unpooled.wrappedBuffer(secondWire), ProtocolVersion.V26_4, REGISTRY);
        SectionStore.offerBiome(fp, secondRead);
        PalettedSection checked = PalettedSection.readSharedBiomes(Unpooled.wrappedBuffer(firstWire), REGISTRY);
        assertSame(first, checked);
        assertNotSame(secondRead, checked);

        var pool = new ArrayList<byte[]>();
        var expected = new ArrayList<int[]>();
        for (int i = 0; i < 16; i++) {
            int bits = 1 + (i % 4);
            byte[] wire = localWire(ProtocolVersion.V26_4, bits, Math.min(1 << bits, 2 + (i % 3)), random);
            pool.add(wire);
            expected.add(PalettedSection.readBiomes(Unpooled.wrappedBuffer(wire), ProtocolVersion.V26_4, REGISTRY)
                    .values());
        }
        int threads = 4;
        var barrier = new CyclicBarrier(threads);
        var failure = new AtomicReference<Throwable>();
        var workers = new ArrayList<Thread>();
        for (int t = 0; t < threads; t++) {
            long seed = random.nextLong();
            var worker = new Thread(() -> {
                var own = new SplittableRandom(seed);
                try {
                    barrier.await();
                    for (int round = 0; round < 2000; round++) {
                        int pick = own.nextInt(pool.size());
                        PalettedSection section = PalettedSection.readSharedBiomes(
                                Unpooled.wrappedBuffer(pool.get(pick)), REGISTRY);
                        section.validateCodes();
                        int[] ref = expected.get(pick);
                        assertEquals(ref[0], section.get(0));
                        assertEquals(ref[2047], section.get(2047));
                        assertEquals(ref[4095], section.get(4095));
                    }
                } catch (Throwable thrown) {
                    failure.compareAndSet(null, thrown);
                }
            });
            workers.add(worker);
            worker.start();
        }
        for (var worker : workers) worker.join();
        if (failure.get() != null) throw new AssertionError(failure.get());

        SectionStore.clear();
        assertEquals(0, SectionStore.biomeSize());
    }

    @Test
    void hot264NonUniformDecodeSharesPalettedSectionsWithoutRetainingExpandedArrays() throws Exception {
        SectionStore.clear();
        var random = new SplittableRandom(0xA110CL);
        int sectionCount = 24;
        byte[][] wires = new byte[sectionCount][];
        for (int i = 0; i < sectionCount; i++) {
            wires[i] = localWire(ProtocolVersion.V26_4, 2, 4, random);
        }

        PalettedSection[] first = new PalettedSection[sectionCount];
        for (int i = 0; i < sectionCount; i++) {
            first[i] = PalettedSection.readSharedBiomes(Unpooled.wrappedBuffer(wires[i]), REGISTRY);
            first[i].validateCodes();
        }
        var firstChunk = CachedChunk.received(new CachedSection[sectionCount], 1, List.of(), first);

        long biomeHitsBefore = SectionStore.biomeHitCounter.sum();
        long valueLookupsBefore = SectionStore.valueLookupCounter.sum();
        PalettedSection[] second = new PalettedSection[sectionCount];
        for (int i = 0; i < sectionCount; i++) {
            second[i] = PalettedSection.readSharedBiomes(Unpooled.wrappedBuffer(wires[i]), REGISTRY);
            second[i].validateCodes();
            assertSame(first[i], second[i]);
        }
        var secondChunk = CachedChunk.received(new CachedSection[sectionCount], 2, List.of(), second);
        assertEquals(sectionCount, SectionStore.biomeHitCounter.sum() - biomeHitsBefore);
        assertEquals(valueLookupsBefore, SectionStore.valueLookupCounter.sum());

        Field biomesField = CachedChunk.class.getDeclaredField("biomes");
        biomesField.setAccessible(true);
        Field biomeSectionsField = CachedChunk.class.getDeclaredField("biomeSections");
        biomeSectionsField.setAccessible(true);
        assertNull(biomesField.get(firstChunk));
        assertNull(biomesField.get(secondChunk));
        assertSame(second, biomeSectionsField.get(secondChunk));

        int[][] expanded = new int[sectionCount][];
        for (int i = 0; i < sectionCount; i++) expanded[i] = CachedChunk.uniformBiomes(3, 4096);
        secondChunk.replaceBiomes(expanded);
        assertNull(biomeSectionsField.get(secondChunk));
        assertEquals(3, secondChunk.blockBiomeAt(0, 7, 11, 13));

        secondChunk.replaceBiomes(first);
        assertNull(biomesField.get(secondChunk));
        assertEquals(first[0].get((11 << 8) | (13 << 4) | 7), secondChunk.blockBiomeAt(0, 7, 11, 13));
    }

    private static byte[] singleWire(ProtocolVersion version, int biomeId) {
        ByteBuf out = Unpooled.buffer();
        try {
            out.writeByte(0);
            Wire.writeVarInt(out, biomeId);
            if (!version.atLeast(ProtocolVersion.V1_21_5)) Wire.writeVarInt(out, 0);
            return ByteBufUtil.getBytes(out);
        } finally {
            out.release();
        }
    }

    private static byte[] localWire(ProtocolVersion version, int bits, int entries, SplittableRandom random) {
        int cells = PalettedSection.biomeCells(version);
        ByteBuf out = Unpooled.buffer();
        try {
            out.writeByte(bits);
            Wire.writeVarInt(out, entries);
            for (int i = 0; i < entries; i++) Wire.writeVarInt(out, (i * 7 + random.nextInt(REGISTRY)) % REGISTRY);
            int perWord = 64 / bits;
            int words = (cells + perWord - 1) / perWord;
            if (!version.atLeast(ProtocolVersion.V1_21_5)) Wire.writeVarInt(out, words);
            for (int w = 0, index = 0; w < words; w++) {
                long packed = 0;
                for (int slot = 0; slot < perWord && index < cells; slot++, index++) {
                    packed |= (long) random.nextInt(entries) << (slot * bits);
                }
                out.writeLong(packed);
            }
            return ByteBufUtil.getBytes(out);
        } finally {
            out.release();
        }
    }

    private static byte[] globalWire(ProtocolVersion version, SplittableRandom random) {
        int cells = PalettedSection.biomeCells(version);
        int bits = 32 - Integer.numberOfLeadingZeros(REGISTRY - 1);
        int wireBits = version.atLeast(ProtocolVersion.V26_4) ? 9 : 6;
        ByteBuf out = Unpooled.buffer();
        try {
            out.writeByte(wireBits);
            int perWord = 64 / bits;
            int words = (cells + perWord - 1) / perWord;
            if (!version.atLeast(ProtocolVersion.V1_21_5)) Wire.writeVarInt(out, words);
            for (int w = 0, index = 0; w < words; w++) {
                long packed = 0;
                for (int slot = 0; slot < perWord && index < cells; slot++, index++) {
                    packed |= (long) random.nextInt(REGISTRY) << (slot * bits);
                }
                out.writeLong(packed);
            }
            return ByteBufUtil.getBytes(out);
        } finally {
            out.release();
        }
    }

    private static byte[] invalidLocalWire(ProtocolVersion version, int bits, int entries) {
        int cells = PalettedSection.biomeCells(version);
        ByteBuf out = Unpooled.buffer();
        try {
            out.writeByte(bits);
            Wire.writeVarInt(out, entries);
            for (int i = 0; i < entries; i++) Wire.writeVarInt(out, i);
            int perWord = 64 / bits;
            int words = (cells + perWord - 1) / perWord;
            for (int w = 0; w < words; w++) {
                long packed = w == words - 1 ? (long) entries : 0L;
                out.writeLong(packed);
            }
            return ByteBufUtil.getBytes(out);
        } finally {
            out.release();
        }
    }

    private static byte[] invalidGlobalWire(ProtocolVersion version) {
        int cells = PalettedSection.biomeCells(version);
        int bits = 32 - Integer.numberOfLeadingZeros(REGISTRY - 1);
        ByteBuf out = Unpooled.buffer();
        try {
            out.writeByte(9);
            int perWord = 64 / bits;
            int words = (cells + perWord - 1) / perWord;
            for (int w = 0; w < words; w++) {
                long packed = w == 1 ? (long) REGISTRY : 0L;
                out.writeLong(packed);
            }
            return ByteBufUtil.getBytes(out);
        } finally {
            out.release();
        }
    }
}
