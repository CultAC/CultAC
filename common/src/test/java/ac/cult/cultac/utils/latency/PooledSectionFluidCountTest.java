package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.network.packet.SectionSnapshot;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedSection;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.LinkedHashMap;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/**
 * A chunk section from a wire without a fluid count (before 26.1) carries the fluid count of its contents, as the
 * client that scans every cell's FluidState sees them, even when the pool shares its storage with a section whose
 * received count differs; a 26.1+ section keeps the count its wire carried, as LevelChunkSection#read keeps it.
 */
class PooledSectionFluidCountTest {
    private static final int STATES = DataTables.defaults().registry().stateCount();
    private static final int BIOMES = 64;
    private static final int STONE = BlockIds.STONE.defaultState();
    private static final int WATER = BlockIds.WATER.defaultState();
    /** A sea floor section: stone below y 8, still water from y 8 to 14, air at y 15. */
    private static final int[] SEA = sea();
    private static final int NON_EMPTY = 15 * 256;
    private static final int FLUIDS = 7 * 256;

    @Test
    void anOlderSectionTakesTheFluidCountOfThePooledContentsNotTheirReceivedCount() {
        var pool = new SectionPool();
        var received = receivedFromModel(pool, 0);
        assertFalse(received.hasFluid(), "the 26.x section keeps the server's count");

        var older = read(ProtocolVersion.V1_21_11, -1, pool);
        assertEquals(FLUIDS, older.knownFluidCount());
        var section = CachedSection.received(older.takeBlocks(), older.nonEmptyBlockCount(), older.knownFluidCount());
        assertTrue(section.hasFluid());
        assertEquals(FLUIDS, section.fluidCount());
        assertEquals(1, pool.nonUniformPoolSize());
    }

    @Test
    void anOlderSectionTakesTheContentCountOverAReceivedCountAboveIt() {
        var pool = new SectionPool();
        receivedFromModel(pool, FLUIDS + 100);
        assertEquals(FLUIDS, read(ProtocolVersion.V1_21_11, -1, pool).knownFluidCount());
    }

    @Test
    void aModelSectionKeepsTheCountItsWireCarriedWhateverThePoolHolds() {
        var pool = new SectionPool();
        var older = read(ProtocolVersion.V1_21_11, -1, null);
        pool.internRetained(
                CachedSection.received(older.takeBlocks(), older.nonEmptyBlockCount(), older.knownFluidCount()));
        for (int wire : new int[] {0, 7, FLUIDS}) {
            for (var version : new ProtocolVersion[] {ProtocolVersion.V26_1, ProtocolVersion.V26_3}) {
                var snapshot = read(version, wire, pool);
                assertEquals(wire, snapshot.knownFluidCount(), version + " wire " + wire);
                var section = CachedSection.received(
                        snapshot.takeBlocks(), snapshot.nonEmptyBlockCount(), snapshot.knownFluidCount());
                assertEquals(wire, section.fluidCount(), version + " wire " + wire);
            }
        }
    }

    @Test
    void anOlderSectionWithoutAPooledMatchCountsItsContents() {
        var older = read(ProtocolVersion.V1_21_11, -1, new SectionPool());
        assertEquals(-1, older.knownFluidCount());
        var section = CachedSection.received(older.takeBlocks(), older.nonEmptyBlockCount(), older.knownFluidCount());
        assertEquals(FLUIDS, section.fluidCount());
    }

    @Test
    void sectionsWithEqualContentsAndDifferentFluidCountsInternApart() {
        var pool = new SectionPool();
        var model = receivedFromModel(pool, 0);
        var older = read(ProtocolVersion.V1_21_11, -1, pool);
        var counted = pool.internRetained(
                CachedSection.received(older.takeBlocks(), older.nonEmptyBlockCount(), older.knownFluidCount()));
        assertNotSame(model, counted);
        assertEquals(FLUIDS, counted.fluidCount());
        assertEquals(0, model.fluidCount());
        assertEquals(2, pool.nonUniformPoolSize());

        var again = read(ProtocolVersion.V1_21_11, -1, pool);
        assertEquals(FLUIDS, again.knownFluidCount());
        assertSame(
                counted,
                pool.internRetained(CachedSection.received(
                        again.takeBlocks(), again.nonEmptyBlockCount(), again.knownFluidCount())));
        var modelAgain = read(ProtocolVersion.V26_3, 0, pool);
        assertSame(
                model,
                pool.internRetained(CachedSection.received(
                        modelAgain.takeBlocks(), modelAgain.nonEmptyBlockCount(), modelAgain.knownFluidCount())));
        assertEquals(2, pool.nonUniformPoolSize());
    }

    @Test
    void writesKeepTheContentCountOfTheSectionTheyChange() {
        var older = read(ProtocolVersion.V1_21_11, -1, null);
        var written = CachedSection.received(older.takeBlocks(), older.nonEmptyBlockCount(), older.knownFluidCount())
                .mutableCopy();
        written.setStateId(index(0, 14, 0), STONE);
        written.setStateId(index(1, 15, 1), WATER);
        written.setStateId(index(2, 15, 2), WATER);
        assertEquals(FLUIDS + 1, written.fluidCount());
        assertOlderReadCounts(written, FLUIDS + 1);

        var model = receivedFromModel(new SectionPool(), 3).mutableCopy();
        model.setStateId(index(0, 14, 0), STONE);
        assertEquals(2, model.fluidCount(), "a 26.x section counts its writes from the received count");
        assertOlderReadCounts(model, FLUIDS - 1);
    }

    @Test
    void bucketsInAnOlderSectionCountFromItsContentsAndNeverBelowThem() {
        var pool = new SectionPool();
        receivedFromModel(pool, 0);
        var older = read(ProtocolVersion.V1_21_11, -1, pool);
        var section = CachedSection.received(older.takeBlocks(), older.nonEmptyBlockCount(), older.knownFluidCount())
                .mutableCopy();
        section.setStateId(index(4, 9, 4), BlockIds.AIR.defaultState());
        assertEquals(FLUIDS - 1, section.fluidCount());
        section.setStateId(index(4, 9, 4), WATER);
        assertEquals(FLUIDS, section.fluidCount());
        for (int i = 0; i < 4096; i++) if (SEA[i] == WATER) section.setStateId(i, BlockIds.AIR.defaultState());
        assertEquals(0, section.fluidCount());
        assertFalse(section.hasFluid());
        section.setStateId(index(4, 9, 4), WATER);
        assertTrue(section.hasFluid());
    }

    @Test
    void bucketsInAModelSectionCountFromItsReceivedCountAsItsClientDoes() {
        var model = receivedFromModel(new SectionPool(), 0).mutableCopy();
        model.setStateId(index(4, 9, 4), BlockIds.AIR.defaultState());
        assertEquals(-1, model.fluidCount(), "LevelChunkSection#setBlockState decrements the received count");
        model.setStateId(index(4, 9, 4), WATER);
        model.setStateId(index(5, 15, 5), WATER);
        assertEquals(1, model.fluidCount());
        assertTrue(model.hasFluid());
        assertOlderReadCounts(model, FLUIDS + 1);
    }

    /** An older read of {@code section}'s contents against a pool holding only it carries {@code expected}. */
    private static void assertOlderReadCounts(CachedSection section, int expected) {
        var pool = new SectionPool();
        pool.internRetained(section);
        assertEquals(1, pool.nonUniformPoolSize());
        var snapshot = SectionSnapshot.read(
                wire(ProtocolVersion.V1_21_11, -1, contents(section)),
                ProtocolVersion.V1_21_11,
                STATES,
                STATES,
                BIOMES,
                BIOMES,
                id -> id,
                id -> id,
                pool);
        assertEquals(expected, snapshot.knownFluidCount());
    }

    /** The 26.3 sea section with {@code fluids} as its received count, interned into {@code pool}. */
    private static CachedSection receivedFromModel(SectionPool pool, int fluids) {
        var snapshot = read(ProtocolVersion.V26_3, fluids, null);
        var section = pool.internRetained(CachedSection.received(
                snapshot.takeBlocks(), snapshot.nonEmptyBlockCount(), snapshot.knownFluidCount()));
        assertEquals(fluids, section.fluidCount());
        assertEquals(1, pool.nonUniformPoolSize());
        return section;
    }

    private static SectionSnapshot read(ProtocolVersion version, int fluids, SectionPool pool) {
        IntUnaryOperator identity = id -> id;
        return SectionSnapshot.read(
                wire(version, fluids, SEA), version, STATES, STATES, BIOMES, BIOMES, identity, identity, pool);
    }

    private static ByteBuf wire(ProtocolVersion version, int fluids, int[] states) {
        int nonEmpty = 0;
        for (int state : states) if (state != BlockIds.AIR.defaultState()) nonEmpty++;
        ByteBuf output = Unpooled.buffer();
        output.writeShort(nonEmpty);
        if (version.atLeast(ProtocolVersion.V26_1)) output.writeShort(fluids);
        container(output, states);
        output.writeByte(0);
        Wire.writeVarInt(output, 0);
        return output;
    }

    private static int[] contents(CachedSection section) {
        int[] states = new int[4096];
        for (int i = 0; i < states.length; i++) states[i] = section.getStateId(i);
        return states;
    }

    private static int[] sea() {
        int[] states = new int[4096];
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++)
                    states[index(x, y, z)] = y < 8 ? STONE : y < 15 ? WATER : BlockIds.AIR.defaultState();
            }
        }
        return states;
    }

    private static int index(int x, int y, int z) {
        return (y << 8) | (z << 4) | x;
    }

    /** A block container as a vanilla server writes it: first-seen palette at the minimal width of at least 4. */
    private static void container(ByteBuf out, int[] values) {
        var palette = new LinkedHashMap<Integer, Integer>();
        for (int value : values) palette.putIfAbsent(value, palette.size());
        int bits = Math.max(4, 32 - Integer.numberOfLeadingZeros(palette.size() - 1));
        out.writeByte(bits);
        Wire.writeVarInt(out, palette.size());
        for (int value : palette.keySet()) Wire.writeVarInt(out, value);
        int perWord = 64 / bits;
        long[] words = new long[(values.length + perWord - 1) / perWord];
        for (int i = 0; i < values.length; i++) words[i / perWord] |= (long) palette.get(values[i]) << (i % perWord * bits);
        for (long word : words) out.writeLong(word);
    }
}
