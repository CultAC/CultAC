package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * A block container read through the section store reads exactly as a full read of the same container on the same
 * connection, on any input; entries are never written, and a write to a section sharing an entry's storage reaches no
 * other section.
 */
class SectionStoreTest {
    private static final int STATES = DataTables.defaults().registry().stateCount();
    private static final int SOURCE = 30_000;
    private static final ProtocolVersion[] VERSIONS = {
        ProtocolVersion.V1_21_4,
        ProtocolVersion.V1_21_5,
        ProtocolVersion.V26_1,
        ProtocolVersion.V26_3,
        ProtocolVersion.V26_4
    };

    @Test
    void aStoredReadMatchesTheFullReadOnEveryInput() {
        SectionStore.clear();
        var random = new SplittableRandom(0x5702EL);
        int shared = 0, missed = 0, failed = 0;
        var offered = new ArrayList<byte[]>();
        for (int round = 0; round < 640; round++) {
            if (round % 64 == 0) {
                SectionStore.clear();
                offered.clear();
            }
            var version = VERSIONS[random.nextInt(VERSIONS.length)];
            int target = round % 17 == 0 ? 2 + random.nextInt(300) : STATES - random.nextInt(50);
            int offset = random.nextInt(SOURCE), failing = round % 7 == 0 ? random.nextInt(SOURCE) : -1;
            IntUnaryOperator mapper = id -> {
                if (id == failing) throw new IllegalStateException("Unmapped " + id);
                return id % 4999 == 0 ? target + id % 3 : (id + offset) % target;
            };
            byte[] storedWire = round % 4 == 3 && !offered.isEmpty()
                    ? offered.get(random.nextInt(offered.size()))
                    : section(random, version, round % 9 == 0);
            offer(storedWire, version, mapper, target);
            offered.add(storedWire);
            byte[] wire = variant(random, storedWire, version, round);
            var entriesBefore = held();
            List<ByteBuf> fulls = buffers(wire), storeds = buffers(wire);
            for (int kind = 0; kind < fulls.size(); kind++) {
                ByteBuf full = fulls.get(kind), input = storeds.get(kind);
                try {
                    long hits = SectionStore.hitCounter.sum();
                    String expected = outcome(() -> PalettedSection.readBlocks(full, version, SOURCE, mapper, target));
                    String actual =
                            outcome(() -> PalettedSection.readBlocks(input, version, SOURCE, mapper, target, null));
                    assertEquals(expected, actual, "round " + round);
                    assertEquals(full.readerIndex(), input.readerIndex(), "round " + round);
                    if (SectionStore.hitCounter.sum() > hits) shared++;
                    else if (expected.startsWith("java.") || expected.startsWith("ac.")) failed++;
                    else missed++;
                } finally {
                    full.release();
                    input.release();
                }
            }
            assertUnchanged(entriesBefore);
        }
        assertTrue(shared > 250, "shared " + shared);
        assertTrue(missed > 150, "missed " + missed);
        assertTrue(failed > 40, "failed " + failed);
    }

    @Test
    void writesToSectionsSharingAnEntryReachNoOtherSection() {
        SectionStore.clear();
        var random = new SplittableRandom(0x1501L);
        for (int round = 0; round < 60; round++) {
            byte[] wire = local(random, 4 + random.nextInt(5));
            int[] original = values(PalettedSection.readBlocks(Unpooled.wrappedBuffer(wire)));
            var owner = PalettedSection.readBlocks(Unpooled.wrappedBuffer(wire), (SectionPool) null);
            var second = PalettedSection.readBlocks(Unpooled.wrappedBuffer(wire), (SectionPool) null);
            var third = PalettedSection.readCanonicalBlocks(
                    Unpooled.wrappedBuffer(wire), null, new SectionPool.ReadCounts());
            var sections = List.of(owner, second, third);
            var references = new ArrayList<int[]>();
            for (int i = 0; i < 3; i++) references.add(original.clone());
            var entries = held();
            int writer = random.nextInt(3);
            int writes = round % 5 == 0 ? 4096 : 1 + random.nextInt(round % 2 == 0 ? 3 : 400);
            for (int i = 0; i < writes; i++) {
                int index = round % 5 == 0 ? i : random.nextInt(4096);
                int state = random.nextInt(8) == 0 ? random.nextInt(STATES) : original[random.nextInt(4096)];
                assertEquals(references.get(writer)[index], sections.get(writer).getAndSet(index, state));
                references.get(writer)[index] = state;
            }
            for (int i = 0; i < 3; i++) assertArrayEquals(references.get(i), values(sections.get(i)), "round " + round);
            assertUnchanged(entries);
            var later = PalettedSection.readBlocks(Unpooled.wrappedBuffer(wire), (SectionPool) null);
            assertArrayEquals(original, values(later), "round " + round);
        }
    }

    @Test
    void aStoredSectionRefusesEveryWrite() {
        SectionStore.clear();
        byte[] wire = local(new SplittableRandom(7), 5);
        PalettedSection.readBlocks(Unpooled.wrappedBuffer(wire), (SectionPool) null);
        var stored = entries().getFirst().section();
        assertThrows(IllegalStateException.class, () -> stored.getAndSet(0, 1));
        assertThrows(IllegalStateException.class, stored::copyOnWrite);
        assertThrows(IllegalStateException.class, stored::copyOnWriteFromPool);
        assertNull(stored.storeTwin());
        var view = stored.storeView();
        assertNotSame(stored, view);
        assertEquals(outcome(() -> PalettedSection.readBlocks(Unpooled.wrappedBuffer(wire))), outcome(() -> view));
    }

    @Test
    void onlyLocalMultiEntryBlockContainersAreStored() {
        SectionStore.clear();
        var random = new SplittableRandom(0x0FFEL);
        byte[] single = {0, 1};
        byte[] global = global(random);
        for (byte[] wire : List.of(single, global)) {
            long offers = SectionStore.offerCounter.sum();
            assertEquals(SectionStore.NOT_STORED, SectionStore.fingerprint(Unpooled.wrappedBuffer(wire), false));
            PalettedSection.readBlocks(Unpooled.wrappedBuffer(wire), (SectionPool) null);
            assertEquals(offers, SectionStore.offerCounter.sum());
        }
        long offers = SectionStore.offerCounter.sum();
        byte[] biome = biome(random, ProtocolVersion.MODEL);
        PalettedSection.readBiomes(Unpooled.wrappedBuffer(biome), 64);
        PalettedSection.readBiomeValues(Unpooled.wrappedBuffer(biome), 64);
        for (var version : List.of(ProtocolVersion.V26_3, ProtocolVersion.V26_4)) {
            byte[] wire = biome(random, version);
            PalettedSection.readBiomes(Unpooled.wrappedBuffer(wire), version, 64);
            PalettedSection.readCanonicalBiomes(
                            Unpooled.wrappedBuffer(wire), version, 64, IntUnaryOperator.identity(), 64)
                    .sharedValues();
        }
        assertEquals(offers, SectionStore.offerCounter.sum());
        assertEquals(0, SectionStore.size());
        // A 1.21.4 container whose word count the read discards leaves zeroed storage, which is never stored.
        byte[] discarded = lengthPrefixed(local(random, 4), 1);
        assertEquals(SectionStore.NOT_STORED, SectionStore.fingerprint(Unpooled.wrappedBuffer(discarded), true));
        assertEquals(0, SectionStore.size());
    }

    private static void offer(byte[] wire, ProtocolVersion version, IntUnaryOperator mapper, int target) {
        try {
            PalettedSection.readBlocks(Unpooled.wrappedBuffer(wire), version, SOURCE, mapper, target, null);
        } catch (RuntimeException rejected) {
            // A container the read rejects stores nothing.
        }
    }

    @SuppressWarnings("unchecked")
    static List<SectionStore.Entry> entries() {
        try {
            Field field = SectionStore.class.getDeclaredField("ENTRIES");
            field.setAccessible(true);
            var array = (AtomicReferenceArray<SectionStore.Entry>) field.get(null);
            var entries = new ArrayList<SectionStore.Entry>();
            for (int i = 0; i < array.length(); i++) if (array.get(i) != null) entries.add(array.get(i));
            return entries;
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    /** The entries held now, each with its written bytes and every field. */
    private record Held(List<SectionStore.Entry> entries, List<String> snapshot) {}

    private static Held held() {
        var entries = entries();
        return new Held(entries, snapshot(entries));
    }

    private static List<String> snapshot(List<SectionStore.Entry> entries) {
        var snapshot = new ArrayList<String>();
        for (var entry : entries)
            snapshot.add(entry.fingerprint() + ":" + hex(written(entry.section())) + ":" + fields(entry.section()));
        return snapshot;
    }

    /** The entries {@code before} held still hold the same contents and fields. */
    private static void assertUnchanged(Held before) {
        assertEquals(before.snapshot(), snapshot(before.entries()), "a stored section changed");
    }

    private static String fields(PalettedSection section) {
        var out = new StringBuilder();
        for (Field field : PalettedSection.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) continue;
            field.setAccessible(true);
            try {
                Object value = field.get(section);
                out.append(field.getName()).append('=');
                if (value instanceof int[] ints)
                    out.append(Arrays.toString(packed(section) ? Arrays.copyOf(ints, 1 << bits(section)) : ints));
                else if (value instanceof long[] longs) out.append(Arrays.toString(longs));
                else out.append(value);
                out.append(' ');
            } catch (IllegalAccessException failure) {
                throw new AssertionError(failure);
            }
        }
        return out.toString();
    }

    private static int[] values(PalettedSection section) {
        int[] values = new int[4096];
        for (int i = 0; i < values.length; i++) values[i] = section.get(i);
        return values;
    }

    /** A local container of model states as the model wire holds it, at width {@code bits}, 2+ distinct states. */
    private static byte[] local(SplittableRandom random, int bits) {
        return localOf(random, bits, STATES);
    }

    private static byte[] localOf(SplittableRandom random, int bits, int registry) {
        int[] values = new int[4096];
        int distinct = 2 + random.nextInt((1 << bits) - 1);
        int[] mix = new int[distinct];
        for (int i = 0; i < distinct; i++) mix[i] = random.nextInt(registry);
        for (int i = 0; i < values.length; i++) values[i] = i < distinct ? mix[i] : mix[random.nextInt(distinct)];
        var palette = new LinkedHashMap<Integer, Integer>();
        for (int value : values) palette.putIfAbsent(value, palette.size());
        int width = Math.max(bits, Math.max(4, 32 - Integer.numberOfLeadingZeros(palette.size() - 1)));
        if (width > 8) return localOf(random, bits, registry);
        ByteBuf out = Unpooled.buffer();
        try {
            out.writeByte(width);
            Wire.writeVarInt(out, palette.size());
            for (int value : palette.keySet()) Wire.writeVarInt(out, value);
            int perWord = 64 / width;
            long[] words = new long[(4096 + perWord - 1) / perWord];
            for (int i = 0; i < values.length; i++)
                words[i / perWord] |= (long) palette.get(values[i]) << (i % perWord * width);
            for (long word : words) out.writeLong(word);
            byte[] bytes = new byte[out.readableBytes()];
            out.readBytes(bytes);
            return bytes;
        } finally {
            out.release();
        }
    }

    /** A copy of a model wire container written with a word array length prefix of {@code extra} more words. */
    private static byte[] lengthPrefixed(byte[] wire, int extra) {
        var input = Unpooled.wrappedBuffer(wire);
        int bits = input.readByte();
        int entries = Wire.readVarInt(input);
        for (int i = 0; i < entries; i++) Wire.readVarInt(input);
        int wordsAt = input.readerIndex();
        int perWord = 64 / bits;
        ByteBuf out = Unpooled.buffer();
        try {
            out.writeBytes(wire, 0, wordsAt);
            Wire.writeVarInt(out, (4096 + perWord - 1) / perWord + extra);
            out.writeBytes(wire, wordsAt, wire.length - wordsAt);
            byte[] bytes = new byte[out.readableBytes()];
            out.readBytes(bytes);
            return bytes;
        } finally {
            out.release();
        }
    }

    private static byte[] global(SplittableRandom random) {
        ByteBuf out = Unpooled.buffer();
        try {
            int bits = 32 - Integer.numberOfLeadingZeros(STATES - 1);
            out.writeByte(bits);
            int perWord = 64 / bits;
            for (int word = 0, index = 0; word < (4096 + perWord - 1) / perWord; word++) {
                long value = 0;
                for (int slot = 0; slot < perWord && index < 4096; slot++, index++)
                    value |= (long) random.nextInt(STATES) << (slot * bits);
                out.writeLong(value);
            }
            byte[] bytes = new byte[out.readableBytes()];
            out.readBytes(bytes);
            return bytes;
        } finally {
            out.release();
        }
    }

    /** A two-bit biome container of {@code version}'s wire: a list palette of four entries and a code per cell. */
    private static byte[] biome(SplittableRandom random, ProtocolVersion version) {
        ByteBuf out = Unpooled.buffer();
        try {
            out.writeByte(2);
            Wire.writeVarInt(out, 4);
            for (int i = 0; i < 4; i++) Wire.writeVarInt(out, random.nextInt(64));
            for (int word = 0; word < PalettedSection.biomeCells(version) / 32; word++)
                out.writeLong(random.nextLong());
            byte[] bytes = new byte[out.readableBytes()];
            out.readBytes(bytes);
            return bytes;
        } finally {
            out.release();
        }
    }

    /**
     * {@code values} as a local container of width {@code bits} whose palette is the first-seen order of the values
     * followed by unused states up to {@code entries} entries.
     */
    private static byte[] written(int[] values, int bits, int entries) {
        var palette = new LinkedHashMap<Integer, Integer>();
        for (int value : values) palette.putIfAbsent(value, palette.size());
        for (int state = 1; palette.size() < entries; state++) palette.putIfAbsent(state, palette.size());
        ByteBuf out = Unpooled.buffer();
        try {
            out.writeByte(bits);
            Wire.writeVarInt(out, palette.size());
            for (int value : palette.keySet()) Wire.writeVarInt(out, value);
            int perWord = 64 / bits;
            long[] words = new long[(4096 + perWord - 1) / perWord];
            for (int i = 0; i < values.length; i++)
                words[i / perWord] |= (long) palette.get(values[i]) << (i % perWord * bits);
            for (long word : words) out.writeLong(word);
            byte[] bytes = new byte[out.readableBytes()];
            out.readBytes(bytes);
            return bytes;
        } finally {
            out.release();
        }
    }

    /** The stored wire itself, or a copy with one change: a byte, a truncation or trailing bytes. */
    private static byte[] variant(SplittableRandom random, byte[] wire, ProtocolVersion version, int round) {
        return switch (round % 6) {
            case 0, 1, 2 -> wire.clone();
            case 3 -> {
                byte[] changed = wire.clone();
                if (changed.length > 0) changed[random.nextInt(changed.length)] ^= (byte) (1 << random.nextInt(8));
                yield changed;
            }
            case 4 -> Arrays.copyOf(wire, random.nextInt(wire.length + 1));
            default -> {
                byte[] longer = Arrays.copyOf(wire, wire.length + 1 + random.nextInt(9));
                yield random.nextBoolean() ? longer : section(random, version, false);
            }
        };
    }

    /** The wire in a heap buffer, a direct buffer and a buffer of two parts, each read from a nonzero index. */
    private static List<ByteBuf> buffers(byte[] wire) {
        var buffers = new ArrayList<ByteBuf>();
        var heap = Unpooled.buffer(wire.length + 3);
        heap.writeBytes(new byte[3]).writeBytes(wire).skipBytes(3);
        buffers.add(heap);
        var direct = ByteBufAllocator.DEFAULT.directBuffer(wire.length + 5);
        direct.writeBytes(new byte[5]).writeBytes(wire);
        buffers.add(direct.skipBytes(5));
        int split = wire.length / 2;
        buffers.add(Unpooled.wrappedBuffer(
                Unpooled.wrappedBuffer(wire, 0, split), Unpooled.wrappedBuffer(wire, split, wire.length - split)));
        return buffers;
    }

    /** The section's written bytes, every value and every field but the sharing flags, or the failure. */
    private static String outcome(Supplier<PalettedSection> read) {
        try {
            var section = read.get();
            var values = new StringBuilder(hex(written(section)));
            for (int i = 0; i < 4096; i++) values.append(',').append(section.get(i));
            values.append(' ').append(observable(section));
            return values.toString();
        } catch (RuntimeException failure) {
            return failure.getClass().getName() + ": " + failure.getMessage();
        }
    }

    private static boolean packed(PalettedSection section) throws IllegalAccessException {
        return (boolean) field("packed").get(section);
    }

    private static int bits(PalettedSection section) throws IllegalAccessException {
        return (byte) field("bits").get(section);
    }

    private static Field field(String name) {
        try {
            Field field = PalettedSection.class.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (NoSuchFieldException failure) {
            throw new AssertionError(failure);
        }
    }

    /** Every field a reader of the section sees; storage sharing, its flags and the packed form are left out. */
    static String observable(PalettedSection section) {
        var out = new StringBuilder();
        for (Field field : PalettedSection.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) continue;
            String name = field.getName();
            if (name.equals("sharedStorage") || name.equals("sharedByPool") || name.equals("sharedByStore")) continue;
            if (name.equals("packed")) continue;
            if (name.equals("words")) {
                out.append("words=").append(Arrays.toString(Arrays.copyOf(section.plainWords(), section.wordCount())));
                out.append(' ');
                continue;
            }
            field.setAccessible(true);
            try {
                Object value = field.get(section);
                out.append(name).append('=');
                if (value instanceof int[] ints)
                    out.append(Arrays.toString(packed(section) ? Arrays.copyOf(ints, 1 << bits(section)) : ints));
                else if (value instanceof long[] longs) out.append(Arrays.toString(longs));
                else out.append(value);
                out.append(' ');
            } catch (IllegalAccessException failure) {
                throw new AssertionError(failure);
            }
        }
        return out.toString();
    }

    /** A block container with random width, palette (duplicates included) and stored codes. */
    private static byte[] section(SplittableRandom random, ProtocolVersion version, boolean malformed) {
        int wireBits = random.nextInt(10);
        boolean global = wireBits > 8;
        int bits = wireBits == 0 ? 0 : global ? 15 : Math.max(4, wireBits);
        int paletteSize = bits == 0 || global ? 1 : 1 + random.nextInt(1 << bits);
        int distinct = 1 + random.nextInt(Math.min(paletteSize, 40));
        ByteBuf output = Unpooled.buffer();
        try {
            output.writeByte(wireBits);
            int[] palette = new int[paletteSize];
            for (int i = 0; i < paletteSize; i++)
                palette[i] = i > 0 && random.nextInt(8) == 0 ? palette[random.nextInt(i)] : random.nextInt(SOURCE);
            if (!global) {
                if (bits == 0) Wire.writeVarInt(output, palette[0]);
                else {
                    Wire.writeVarInt(output, paletteSize);
                    for (int state : palette) Wire.writeVarInt(output, state);
                }
            }
            int perWord = bits == 0 ? 1 : 64 / bits;
            int words = bits == 0 ? 0 : (4096 + perWord - 1) / perWord;
            if (!version.atLeast(ProtocolVersion.V1_21_5))
                Wire.writeVarInt(output, malformed && random.nextBoolean() ? words + 1 : words);
            int range = global ? SOURCE : malformed ? 1 << bits : Math.min(paletteSize, 1 << bits);
            int[] codes = new int[distinct];
            for (int i = 0; i < distinct; i++) codes[i] = random.nextInt(Math.max(1, range));
            for (int word = 0, index = 0; word < words; word++) {
                long value = 0;
                for (int slot = 0; slot < perWord && index < 4096; slot++, index++)
                    value |= (long) codes[random.nextInt(distinct)] << (slot * bits);
                output.writeLong(value);
            }
            byte[] bytes = new byte[output.readableBytes()];
            output.readBytes(bytes);
            return bytes;
        } finally {
            output.release();
        }
    }

    static byte[] written(PalettedSection section) {
        ByteBuf output = Unpooled.buffer();
        try {
            section.write(output);
            byte[] bytes = new byte[output.readableBytes()];
            output.readBytes(bytes);
            return bytes;
        } finally {
            output.release();
        }
    }

    static String hex(byte[] bytes) {
        var text = new StringBuilder(bytes.length * 2);
        for (byte value : bytes)
            text.append(Character.forDigit(value >> 4 & 15, 16)).append(Character.forDigit(value & 15, 16));
        return text.toString();
    }
}
