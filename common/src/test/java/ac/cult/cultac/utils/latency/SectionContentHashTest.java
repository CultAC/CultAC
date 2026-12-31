package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedSection;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

/** A section's content hash is the one {@link Arrays#hashCode(long[])} of its words gives, so pools intern alike. */
class SectionContentHashTest {
    private static final int BIOMES = 70;

    @Test
    void wordsHashIsArraysHashCode() {
        var random = new SplittableRandom(0xC0DEL);
        for (int length = 0; length <= 1100; length++) {
            long[] words = new long[length];
            for (int i = 0; i < length; i++) words[i] = random.nextLong();
            assertEquals(Arrays.hashCode(words), PalettedSection.wordsHash(words), "length " + length);
        }
    }

    @Test
    void realisticSectionsHashAsBeforeAndInternToOneInstancePerContents() throws Exception {
        var random = new SplittableRandom(0x5EC7L);
        var blocks = new ArrayList<PalettedSection>();
        blocks.add(PalettedSection.blocks());
        for (int i = 0; i < 400; i++) blocks.add(blockSection(random));
        // Copies hold equal contents in storage of their own.
        for (int i = 0, count = blocks.size(); i < count; i += 3)
            blocks.add(blocks.get(i).copy());
        var biomes = new ArrayList<PalettedSection>();
        for (int i = 0; i < 100; i++) biomes.add(biomeSection(random));

        Field words = PalettedSection.class.getDeclaredField("words");
        words.setAccessible(true);
        for (var section : blocks) {
            long[] held = (long[]) words.get(section);
            assertEquals(Arrays.hashCode(held), PalettedSection.wordsHash(held));
        }
        for (var section : biomes) {
            long[] held = (long[]) words.get(section);
            assertEquals(Arrays.hashCode(held), PalettedSection.wordsHash(held));
        }

        var pool = SectionPool.forChunk("test:content-hash", 0, 0, 0);
        var canonical = new ArrayList<CachedSection>();
        int nonUniform = 0;
        for (var states : blocks) {
            if (states.isUniform()) continue;
            var section = new CachedSection(states);
            if (section.isEmpty()) continue;
            nonUniform++;
            var interned = pool.internRetained(section);
            CachedSection expected = firstWithContents(canonical, section);
            if (expected == null) {
                assertSame(section, interned);
                canonical.add(section);
            } else {
                assertSame(expected, interned);
            }
        }
        assertEquals(canonical.size(), pool.nonUniformPoolSize());
        assertTrue(nonUniform > canonical.size(), "no section repeats contents");
        assertTrue(canonical.size() > 100, "too few distinct sections: " + canonical.size());
    }

    private static CachedSection firstWithContents(List<CachedSection> canonical, CachedSection section) {
        for (var held : canonical) {
            if (held.isEmpty() == section.isEmpty()
                    && held.fluidCount() == section.fluidCount()
                    && held.states().sameContents(section.states())) return held;
        }
        return null;
    }

    /** Block sections from one to several hundred palette entries, each a few writes or a full fill. */
    private static PalettedSection blockSection(SplittableRandom random) {
        var section = PalettedSection.readBlocks(Unpooled.wrappedBuffer(new byte[] {0, 0}))
                .owned();
        int entries = 1 + random.nextInt(random.nextBoolean() ? 3 : 300);
        int writes = random.nextInt(4) == 0 ? 4096 : 1 + random.nextInt(8);
        for (int i = 0; i < writes; i++) {
            section.getAndSet(writes == 4096 ? i : random.nextInt(4096), 1 + random.nextInt(entries));
        }
        return section;
    }

    private static PalettedSection biomeSection(SplittableRandom random) {
        ByteBuf wire = Unpooled.buffer();
        wire.writeByte(0);
        Wire.writeVarInt(wire, random.nextInt(BIOMES));
        var section =
                PalettedSection.readBiomes(wire, ProtocolVersion.V26_4, BIOMES).owned();
        int entries = 1 + random.nextInt(BIOMES);
        for (int i = 0, writes = random.nextInt(200); i < writes; i++) {
            section.getAndSet(random.nextInt(section.size()), random.nextInt(entries));
        }
        return section;
    }
}
