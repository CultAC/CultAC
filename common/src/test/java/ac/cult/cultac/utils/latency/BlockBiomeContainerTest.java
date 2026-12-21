package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.network.packet.SectionSnapshot;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedChunk;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedSection;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.Arrays;
import java.util.List;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/**
 * LevelChunkSection's biome container from 26.4, built by hand from Strategy#createForBiomes and PalettedContainer#read:
 * a cell per block ((y &lt;&lt; 4 | z) &lt;&lt; 4 | x), no palette at 0 bits, a linear palette at 1 to 4 bits and a hashed one at
 * 5 to 8, each at its own width, the registry's width beyond, and ceil(4096 / (64 / bits)) words.
 */
class BlockBiomeContainerTest {
    private static final int REGISTRY = 70;
    private static final int SENTINEL = 0x5A;

    /** The biome of the cell at {@code index} in a container of {@code entries} values. */
    private static int pattern(int index, int entries) {
        int x = index & 15, z = index >> 4 & 15, y = index >> 8;
        return (x * 7 + z * 3 + y * 5) % entries;
    }

    @Test
    void aSingleValueContainerHasNoWords() {
        ByteBuf wire = Unpooled.buffer();
        wire.writeByte(0);
        Wire.writeVarInt(wire, 41);
        wire.writeByte(SENTINEL);
        var section = PalettedSection.readBiomes(wire, ProtocolVersion.V26_4, REGISTRY);
        assertEquals(SENTINEL, wire.readUnsignedByte());
        assertEquals(4096, section.size());
        assertEquals(41, section.singleValue());
        for (int cell = 0; cell < 4096; cell++) assertEquals(41, section.get(cell));
    }

    @Test
    void localPalettesKeepTheirOwnWidthFromOneToEightBits() {
        for (int bits = 1; bits <= 8; bits++) {
            int entries = Math.min(1 << bits, REGISTRY);
            ByteBuf wire = Unpooled.buffer();
            wire.writeByte(bits);
            Wire.writeVarInt(wire, entries);
            // Palette entry i is registry ID REGISTRY - 1 - i.
            for (int i = 0; i < entries; i++) Wire.writeVarInt(wire, REGISTRY - 1 - i);
            int words = words(wire, bits, entries);
            assertEquals(new int[] {0, 64, 128, 196, 256, 342, 410, 456, 512}[bits], words, bits + " bits");
            wire.writeByte(SENTINEL);

            var section = PalettedSection.readBiomes(wire, ProtocolVersion.V26_4, REGISTRY);
            assertEquals(SENTINEL, wire.readUnsignedByte(), bits + " bits");
            assertEquals(4096, section.size());
            for (int cell = 0; cell < 4096; cell++)
                assertEquals(REGISTRY - 1 - pattern(cell, entries), section.get(cell), bits + " bits, cell " + cell);
        }
    }

    @Test
    void widerEntriesAreRegistryIdsAtTheRegistrysWidth() {
        // Any width past eight bits selects the global palette, stored at ceil(log2(70)) = 7 bits.
        for (int wireBits : new int[] {9, 15, 31}) {
            ByteBuf wire = Unpooled.buffer();
            wire.writeByte(wireBits);
            assertEquals(456, words(wire, 7, REGISTRY));
            wire.writeByte(SENTINEL);
            var section = PalettedSection.readBiomes(wire, ProtocolVersion.V26_4, REGISTRY);
            assertEquals(SENTINEL, wire.readUnsignedByte());
            for (int cell = 0; cell < 4096; cell++) assertEquals(pattern(cell, REGISTRY), section.get(cell));
        }
    }

    @Test
    void aSectionReadsItsCountsBlocksAndBlockBiomes() {
        ByteBuf wire = Unpooled.buffer();
        wire.writeShort(0).writeShort(0); // Non-empty block and fluid counts.
        wire.writeByte(0);
        Wire.writeVarInt(wire, 0); // Blocks: every state air.
        wire.writeByte(2);
        Wire.writeVarInt(wire, 3);
        for (int id : new int[] {4, 9, 11}) Wire.writeVarInt(wire, id);
        words(wire, 2, 3);
        wire.writeByte(SENTINEL);

        IntUnaryOperator identity = IntUnaryOperator.identity();
        var snapshot =
                SectionSnapshot.read(wire, ProtocolVersion.V26_4, 100, 100, REGISTRY, REGISTRY, identity, identity);
        assertEquals(SENTINEL, wire.readUnsignedByte());
        assertEquals(-1, snapshot.uniformBiome());
        int[] biomes = snapshot.biomeValues();
        assertEquals(4096, biomes.length);
        for (int cell = 0; cell < 4096; cell++) assertEquals(new int[] {4, 9, 11}[pattern(cell, 3)], biomes[cell]);
        assertArrayEquals(biomes, snapshot.copyBiomes());

        // chunks_biomes carries the biome containers alone.
        wire.clear().writeByte(0);
        Wire.writeVarInt(wire, 6);
        var uniform = SectionSnapshot.readBiomes(wire, ProtocolVersion.V26_4, REGISTRY, REGISTRY, identity);
        assertEquals(0, wire.readableBytes());
        assertEquals(6, uniform.uniformBiome());
        assertSame(CachedChunk.uniformBiomes(6, 4096), uniform.biomeValues());
    }

    /** The noise cells of earlier wires: 64 of them, local to three bits, where four bits are already global. */
    @Test
    void earlierWiresKeepTheirNoiseCells() {
        for (ProtocolVersion version : List.of(ProtocolVersion.V1_21_11, ProtocolVersion.V26_3)) {
            ByteBuf wire = Unpooled.buffer();
            wire.writeByte(3);
            Wire.writeVarInt(wire, 5);
            for (int i = 0; i < 5; i++) Wire.writeVarInt(wire, 10 + i);
            long[] words = new long[4]; // 21 cells a word.
            for (int cell = 0; cell < 64; cell++) words[cell / 21] |= (long) (cell % 5) << cell % 21 * 3;
            for (long word : words) wire.writeLong(word);
            wire.writeByte(SENTINEL);
            var section = PalettedSection.readBiomes(wire, version, REGISTRY);
            assertEquals(SENTINEL, wire.readUnsignedByte(), version.name());
            assertEquals(64, section.size());
            for (int cell = 0; cell < 64; cell++) assertEquals(10 + cell % 5, section.get(cell));

            // Four bits: no palette, the registry's seven bits, nine cells a word.
            wire.clear().writeByte(4);
            words = new long[8];
            for (int cell = 0; cell < 64; cell++) words[cell / 9] |= (long) (cell + 1) << cell % 9 * 7;
            for (long word : words) wire.writeLong(word);
            section = PalettedSection.readBiomes(wire, version, REGISTRY);
            assertEquals(0, wire.readableBytes(), version.name());
            for (int cell = 0; cell < 64; cell++) assertEquals(cell + 1, section.get(cell));
        }
    }

    @Test
    void aColumnHoldsACellPerBlockOrNoiseCells() {
        var sections = new CachedSection[2];
        int[] mixed = new int[4096];
        for (int cell = 0; cell < 4096; cell++) mixed[cell] = pattern(cell, 9);
        int[] flat = new int[4096];
        Arrays.fill(flat, 12);
        var chunk = new CachedChunk(sections, 0, List.of(), new int[][] {mixed, flat});
        assertTrue(chunk.holdsBlockBiomes());
        mixed[0] = 99; // The column keeps its own copy.
        for (int y = 0; y < 16; y++)
            for (int z = 0; z < 16; z++)
                for (int x = 0; x < 16; x++) {
                    assertEquals(pattern(y << 8 | z << 4 | x, 9), chunk.blockBiomeAt(0, x, y, z));
                    assertEquals(12, chunk.blockBiomeAt(1, x, y, z));
                }
        // A client before 26.4 reads quart cells: of a per-block section, the block at each cell's low corner.
        for (int quartY = 0; quartY < 4; quartY++)
            for (int quartZ = 0; quartZ < 4; quartZ++)
                for (int quartX = 0; quartX < 4; quartX++)
                    assertEquals(
                            chunk.blockBiomeAt(0, quartX << 2, quartY << 2, quartZ << 2),
                            chunk.biomeAt(0, quartX, quartY, quartZ));
        assertSame(CachedChunk.uniformBiomes(12, 4096), CachedChunk.uniformBiomes(12, 4096));
        assertNotSame(CachedChunk.uniformBiomes(12), CachedChunk.uniformBiomes(12, 4096));
        assertEquals(64, CachedChunk.uniformBiomes(12).length);

        var noise = new CachedChunk(sections, 0, List.of(), new int[2][64]);
        assertEquals(false, noise.holdsBlockBiomes());
        assertEquals(false, new CachedChunk(sections, 0).holdsBlockBiomes());
        var mismatch = assertThrows(
                IllegalArgumentException.class,
                () -> new CachedChunk(sections, 0, List.of(), new int[][] {new int[4096], new int[64]}));
        assertEquals("Biome section must contain 4096 values", mismatch.getMessage());
    }

    /** Writes the packed words of the 4096 pattern cells at {@code bits} each; the number of words. */
    private static int words(ByteBuf wire, int bits, int entries) {
        int perWord = 64 / bits, count = (4096 + perWord - 1) / perWord;
        long[] words = new long[count];
        for (int cell = 0; cell < 4096; cell++)
            words[cell / perWord] |= (long) pattern(cell, entries) << cell % perWord * bits;
        for (long word : words) wire.writeLong(word);
        return count;
    }
}
