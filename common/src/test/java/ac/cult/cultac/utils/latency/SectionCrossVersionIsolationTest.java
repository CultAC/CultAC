package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.network.packet.SectionSnapshot;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedSection;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/**
 * Verifies cross-version section fingerprinting, full-pool matching past 8 candidates, canonical air snapshot reuse,
 * and strict mutation isolation so a pooled array is never mutated while reachable by another player.
 */
class SectionCrossVersionIsolationTest {
    private static final int STATES = DataTables.defaults().registry().stateCount();
    private static final int SOURCE = 30_000;
    private static final AtomicInteger DIMS = new AtomicInteger();

    @Test
    void crossVersionClientsShareViaSectionStoreAndIsolateMutations() throws Exception {
        SectionStore.clear();
        var random = new SplittableRandom(0xC2055L);
        int offset1214 = 317;
        int offset1215 = 1291;
        IntUnaryOperator map1214 = id -> (id - offset1214 + STATES) % STATES;
        IntUnaryOperator map1215 = id -> (id - offset1215 + STATES) % STATES;

        // Build a 4-bit local section with 4 distinct states (valid as wireBits=2 or wireBits=4).
        int[] modelPalette = {0, 1, 10, 42};
        long[] words = new long[256];
        for (int i = 0; i < words.length; i++) words[i] = random.nextLong() & 0x3333_3333_3333_3333L;

        byte[] wire1214Bits2 = encodeLocal(2, true, modelPalette, id -> (id + offset1214) % SOURCE, words);
        byte[] wire1215Bits4 = encodeLocal(4, false, modelPalette, id -> (id + offset1215) % SOURCE, words);
        byte[] wire263Model = encodeLocal(4, false, modelPalette, IntUnaryOperator.identity(), words);

        long fp1214 = SectionStore.fingerprint(Unpooled.wrappedBuffer(wire1214Bits2), true, SOURCE, map1214, STATES);
        long fp1215 = SectionStore.fingerprint(Unpooled.wrappedBuffer(wire1215Bits4), false, SOURCE, map1215, STATES);
        long fp263 = SectionStore.fingerprint(Unpooled.wrappedBuffer(wire263Model), false);
        assertNotEquals(SectionStore.NOT_STORED, fp263);
        assertEquals(fp263, fp1214, "1.21.4 length-prefixed wireBits=2 matches 26.3 model fingerprint");
        assertEquals(fp263, fp1215, "1.21.5 remapped wire matches 26.3 model fingerprint");

        long hitsBefore = SectionStore.hitCounter.sum();
        var playerA = PalettedSection.readBlocks(
                Unpooled.wrappedBuffer(wire1214Bits2), ProtocolVersion.V1_21_4, SOURCE, map1214, STATES, null);
        assertEquals(fp263, playerA.wireFingerprint());
        assertEquals(hitsBefore, SectionStore.hitCounter.sum(), "first read stores the entry");

        var playerB = PalettedSection.readBlocks(
                Unpooled.wrappedBuffer(wire1215Bits4), ProtocolVersion.V1_21_5, SOURCE, map1215, STATES, null);
        assertEquals(hitsBefore + 1, SectionStore.hitCounter.sum(), "1.21.5 hits 1.21.4 stored entry");

        var playerC = PalettedSection.readBlocks(Unpooled.wrappedBuffer(wire263Model), (SectionPool) null);
        assertEquals(hitsBefore + 2, SectionStore.hitCounter.sum(), "26.3 hits 1.21.4 stored entry");

        int[] original = values(playerC);
        assertArrayEquals(original, values(playerA));
        assertArrayEquals(original, values(playerB));
        assertSame(wordsOf(playerA), wordsOf(playerB), "shared backing words before write");
        assertSame(wordsOf(playerA), wordsOf(playerC), "shared backing words before write");

        // Intern Player A's section into a pool with refcount=1, then detach for exclusive mutation.
        String dim = "test:cross-" + DIMS.incrementAndGet();
        SectionPoolRegistry.retainChunk(dim, 0, 0, 1);
        try {
            var cachedA = new CachedSection(playerA);
            var internedA = SectionPool.forChunk(dim, 0, 0, 0).internRetained(cachedA);
            assertSame(cachedA, internedA);
            assertTrue(
                    SectionPoolRegistry.tryMakeExclusiveForMutation(dim, 0, 0, 0, internedA),
                    "single-reference section detaches for exclusive mutation");

            // Mutate Player A's detached section (including adding new states past initial palette).
            for (int i = 0; i < 64; i++) internedA.setStateId(i * 13, 100 + i);

            assertNotSame(wordsOf(internedA.states()), wordsOf(playerB), "mutation must clone backing words");
            assertNotSame(paletteOf(internedA.states()), paletteOf(playerB), "mutation must clone backing palette");
            assertArrayEquals(original, values(playerB), "Player B untouched after Player A mutates");
            assertArrayEquals(original, values(playerC), "Player C untouched after Player A mutates");

            // A fresh read from SectionStore still yields the exact unmutated contents.
            var playerD = PalettedSection.readBlocks(Unpooled.wrappedBuffer(wire263Model), (SectionPool) null);
            assertArrayEquals(original, values(playerD), "SectionStore entry untouched after Player A mutates");
        } finally {
            SectionPoolRegistry.releaseChunk(dim, 0, 0, 1);
        }
    }

    @Test
    void sectionPoolMatchesBeyondEightCandidatesAndIsolatesMutations() throws Exception {
        SectionStore.clear();
        var random = new SplittableRandom(0xBEEF16L);
        var pool = new SectionPool();
        int count = 16;
        var wires = new ArrayList<byte[]>(count);
        var pooledSections = new ArrayList<CachedSection>(count);
        int offset1214 = 511;
        IntUnaryOperator map1214 = id -> (id - offset1214 + STATES) % STATES;

        for (int i = 0; i < count; i++) {
            int[] palette = {0, 1 + i, 50 + i, 120 + i};
            long[] words = new long[256];
            for (int w = 0; w < words.length; w++) words[w] = random.nextLong() & 0x3333_3333_3333_3333L;
            byte[] modelWire = encodeLocal(4, false, palette, IntUnaryOperator.identity(), words);
            wires.add(modelWire);
            var section = new CachedSection(PalettedSection.readBlocks(Unpooled.wrappedBuffer(modelWire)));
            pooledSections.add(pool.internRetained(section));
        }
        assertEquals(count, pool.nonUniformPoolSize());

        // Candidate #14 (index 13, past old WIRE_CANDIDATES = 8 limit).
        int targetIndex = 13;
        byte[] targetModelWire = wires.get(targetIndex);
        var targetSection = pooledSections.get(targetIndex);
        int[] expected = values(targetSection.states());

        long hitsBefore = SectionPool.wireHitCounter.sum();
        long candsBefore = SectionPool.wireCandidateCounter.sum();
        var hit263 = PalettedSection.readBlocks(Unpooled.wrappedBuffer(targetModelWire), pool);
        assertEquals(hitsBefore + 1, SectionPool.wireHitCounter.sum(), "candidate #14 hits pool");
        assertEquals(candsBefore + 1, SectionPool.wireCandidateCounter.sum(), "fingerprint filters out other 15");
        assertSame(wordsOf(targetSection.states()), wordsOf(hit263));

        // Also hit candidate #14 from a 1.21.4 remapped client wire.
        int[] palette14 = {0, 1 + targetIndex, 50 + targetIndex, 120 + targetIndex};
        long[] words14 = wordsOf(targetSection.states()).clone();
        byte[] wire1214 = encodeLocal(4, true, palette14, id -> (id + offset1214) % SOURCE, words14);
        var hit1214 = PalettedSection.readBlocks(
                Unpooled.wrappedBuffer(wire1214), ProtocolVersion.V1_21_4, SOURCE, map1214, STATES, pool);
        assertEquals(hitsBefore + 2, SectionPool.wireHitCounter.sum(), "1.21.4 client hits candidate #14");
        assertSame(wordsOf(targetSection.states()), wordsOf(hit1214));

        // Mutating hit263 must never touch hit1214 or the pooled section.
        hit263.getAndSet(0, 777);
        hit263.getAndSet(4095, 888);
        assertNotSame(wordsOf(hit263), wordsOf(hit1214));
        assertNotSame(wordsOf(hit263), wordsOf(targetSection.states()));
        assertArrayEquals(expected, values(hit1214));
        assertArrayEquals(expected, values(targetSection.states()));

        // Detaching and mutating the pooled section itself invalidates its cached wire fingerprint and isolates hit1214.
        assertTrue(pool.detachForSingleReferenceMutation(targetSection));
        targetSection.setStateId(17, 999);
        assertNotSame(wordsOf(targetSection.states()), wordsOf(hit1214));
        assertArrayEquals(expected, values(hit1214));
        pool.internRetained(targetSection);

        // Old wire must no longer match the mutated section in the pool.
        long hitsAfterMutate = SectionPool.wireHitCounter.sum();
        var afterMutate = PalettedSection.readBlocks(Unpooled.wrappedBuffer(targetModelWire), pool);
        assertEquals(hitsAfterMutate, SectionPool.wireHitCounter.sum(), "old wire no longer hits mutated pool entry");
        assertArrayEquals(expected, values(afterMutate));
    }

    @Test
    void canonicalAirSnapshotsAreReusedAndNeverCorrupted() {
        IntUnaryOperator id = IntUnaryOperator.identity();
        byte[] airPre261 = airSectionWire(ProtocolVersion.V1_21_5, 0, 0, 5);
        byte[] air261 = airSectionWire(ProtocolVersion.V26_1, 0, 0, 5);
        byte[] air264 = airSectionWire(ProtocolVersion.V26_4, 0, 0, 5);
        byte[] nonEmptyAir = airSectionWire(ProtocolVersion.V26_1, 1, 0, 5);

        var pre1 = SectionSnapshot.read(
                Unpooled.wrappedBuffer(airPre261), ProtocolVersion.V1_21_5, STATES, STATES, 64, 64, id, id, null);
        var pre2 = SectionSnapshot.read(
                Unpooled.wrappedBuffer(airPre261), ProtocolVersion.V1_21_5, STATES, STATES, 64, 64, id, id, null);
        assertSame(pre1, pre2, "identical pre-26.1 canonical air snapshots share instance");
        assertEquals(-1, pre1.knownFluidCount());

        var v261a = SectionSnapshot.read(
                Unpooled.wrappedBuffer(air261), ProtocolVersion.V26_1, STATES, STATES, 64, 64, id, id, null);
        var v261b = SectionSnapshot.read(
                Unpooled.wrappedBuffer(air261), ProtocolVersion.V26_1, STATES, STATES, 64, 64, id, id, null);
        assertSame(v261a, v261b, "identical 26.1 canonical air snapshots share instance");
        assertNotSame(pre1, v261a, "knownFluidCount -1 vs 0 must not collide");
        assertEquals(0, v261a.knownFluidCount());

        var v264a = SectionSnapshot.read(
                Unpooled.wrappedBuffer(air264), ProtocolVersion.V26_4, STATES, STATES, 64, 64, id, id, null);
        var v264b = SectionSnapshot.read(
                Unpooled.wrappedBuffer(air264), ProtocolVersion.V26_4, STATES, STATES, 64, 64, id, id, null);
        assertSame(v264a, v264b, "identical 26.4 canonical air snapshots share instance");
        assertNotSame(v261a, v264a, "64-cell vs 4096-cell biome layouts must not collide");

        var nonEmpty = SectionSnapshot.read(
                Unpooled.wrappedBuffer(nonEmptyAir), ProtocolVersion.V26_1, STATES, STATES, 64, 64, id, id, null);
        assertNotSame(v261a, nonEmpty);
        assertEquals(1, nonEmpty.nonEmptyBlockCount());

        // copyBlocks() returns an independent mutable copy; takeBlocks() returns immutable canonical air.
        var taken = v261a.takeBlocks();
        assertTrue(taken.isCanonical());
        var mutable = v261a.copyBlocks();
        assertFalse(mutable.isCanonical());
        mutable.getAndSet(0, 1);
        assertEquals(0, v261a.takeBlocks().get(0));
        assertNotNull(v261a.biomeSection());
    }

    private static byte[] encodeLocal(
            int wireBits, boolean lengthPrefixed, int[] modelPalette, IntUnaryOperator toWire, long[] words) {
        ByteBuf out = Unpooled.buffer();
        try {
            out.writeByte(wireBits);
            Wire.writeVarInt(out, modelPalette.length);
            for (int state : modelPalette) Wire.writeVarInt(out, toWire.applyAsInt(state));
            if (lengthPrefixed) Wire.writeVarInt(out, words.length);
            for (long w : words) out.writeLong(w);
            return ByteBufUtil.getBytes(out);
        } finally {
            out.release();
        }
    }

    private static byte[] airSectionWire(ProtocolVersion version, int nonEmpty, int fluids, int biomeId) {
        ByteBuf out = Unpooled.buffer();
        try {
            out.writeShort(nonEmpty);
            if (version.atLeast(ProtocolVersion.V26_1)) out.writeShort(fluids);
            out.writeByte(0);
            Wire.writeVarInt(out, 0);
            if (!version.atLeast(ProtocolVersion.V1_21_5)) Wire.writeVarInt(out, 0);
            out.writeByte(0);
            Wire.writeVarInt(out, biomeId);
            if (!version.atLeast(ProtocolVersion.V1_21_5)) Wire.writeVarInt(out, 0);
            return ByteBufUtil.getBytes(out);
        } finally {
            out.release();
        }
    }

    private static int[] values(PalettedSection section) {
        int[] out = new int[section.size()];
        for (int i = 0; i < out.length; i++) out[i] = section.get(i);
        return out;
    }

    private static long[] wordsOf(PalettedSection section) throws Exception {
        Field f = PalettedSection.class.getDeclaredField("words");
        f.setAccessible(true);
        return (long[]) f.get(section);
    }

    private static int[] paletteOf(PalettedSection section) throws Exception {
        Field f = PalettedSection.class.getDeclaredField("palette");
        f.setAccessible(true);
        return (int[]) f.get(section);
    }
}
