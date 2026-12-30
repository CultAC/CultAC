package ac.cult.cultac.utils.latency;

import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.IntUnaryOperator;

/**
 * Block storage of local multi-entry containers that full reads produced, shared by content with later reads of the
 * same container on any connection. An entry is immutable and holds only primitive arrays; a read shares its storage
 * only when {@link PalettedSection#skipIfEncodes} finds that the container, read and remapped as the read would, equals
 * the entry in every field. The fingerprint only picks the set to compare. It also holds the value arrays of
 * multi-entry 64-cell sections, each shared only with a section whose every value equals it.
 */
public final class SectionStore {
    static final int SETS = 4096, WAYS = 4;
    static final long NOT_STORED = 0;
    private static final int FINGERPRINT_WORDS = 8;
    private static final AtomicReferenceArray<Entry> ENTRIES = new AtomicReferenceArray<>(SETS * WAYS);
    static final int VALUE_SETS = 2048;
    private static final AtomicReferenceArray<Values> VALUES = new AtomicReferenceArray<>(VALUE_SETS * WAYS);
    static final int BIOME_SETS = 1024;
    private static final AtomicReferenceArray<Entry> BIOMES = new AtomicReferenceArray<>(BIOME_SETS * WAYS);

    /** Containers whose fingerprint was looked up. */
    public static final LongAdder lookupCounter = new LongAdder();
    /** Entries compared with a looked-up container. */
    public static final LongAdder candidateCounter = new LongAdder();
    /** Looked-up containers that share an entry's storage. */
    public static final LongAdder hitCounter = new LongAdder();
    /** Full reads that became entries. */
    public static final LongAdder offerCounter = new LongAdder();
    /** Storage clones on a write that an unshared read would have written in place. */
    public static final LongAdder cloneCounter = new LongAdder();
    /** Multi-entry 64-cell sections whose values were looked up. */
    public static final LongAdder valueLookupCounter = new LongAdder();
    /** Looked-up sections given a stored array. */
    public static final LongAdder valueHitCounter = new LongAdder();
    /** Local multi-entry biome containers whose fingerprint was looked up. */
    public static final LongAdder biomeLookupCounter = new LongAdder();
    /** Looked-up biome containers that reuse a stored section. */
    public static final LongAdder biomeHitCounter = new LongAdder();
    /** Full biome reads that became stored entries. */
    public static final LongAdder biomeOfferCounter = new LongAdder();

    private SectionStore() {}

    /** One stored section and the fingerprint of the container it was read from. */
    record Entry(long fingerprint, PalettedSection section) {}

    /** The values of a 64-cell section, never written, and the fingerprint of the storage they were read from. */
    record Values(long fingerprint, int[] values) {}

    /**
     * A hash of the local multi-entry block container at the reader index, its word array length-prefixed when
     * {@code lengthPrefixed}; {@link #NOT_STORED} for any other container, a truncated one, and one whose words a read
     * would leave zeroed. The reader index is unchanged.
     */
    static long fingerprint(ByteBuf input, boolean lengthPrefixed) {
        return fingerprint(
                input,
                4096,
                4,
                8,
                lengthPrefixed,
                PalettedSection.BLOCK_STATES,
                IntUnaryOperator.identity(),
                PalettedSection.BLOCK_STATES);
    }

    /**
     * As {@link #fingerprint(ByteBuf, boolean)}, hashing the canonical bit width and mapped target palette IDs so
     * different client protocol framings of the same decoded section produce the same fingerprint.
     */
    static long fingerprint(
            ByteBuf input,
            boolean lengthPrefixed,
            int sourceRegistrySize,
            IntUnaryOperator mapper,
            int targetRegistrySize) {
        return fingerprint(input, 4096, 4, 8, lengthPrefixed, sourceRegistrySize, mapper, targetRegistrySize);
    }

    static long biomeFingerprint(ByteBuf input, int size, int maximumLocalBits, boolean lengthPrefixed) {
        return fingerprint(
                input,
                size,
                1,
                maximumLocalBits,
                lengthPrefixed,
                Integer.MAX_VALUE,
                IntUnaryOperator.identity(),
                Integer.MAX_VALUE);
    }

    static long biomeFingerprint(
            ByteBuf input,
            int size,
            int maximumLocalBits,
            boolean lengthPrefixed,
            int sourceRegistrySize,
            IntUnaryOperator mapper,
            int targetRegistrySize) {
        return fingerprint(
                input, size, 1, maximumLocalBits, lengthPrefixed, sourceRegistrySize, mapper, targetRegistrySize);
    }

    static long sectionFingerprint(int size, int bits, int[] palette, int paletteSize, long[] words) {
        long header = bits | (long) paletteSize << 16;
        if (size != 4096) header |= 1L << 9;
        long hash = mix(header);
        for (int i = 0; i < paletteSize; i++) hash = mix(hash ^ (palette[i] & 0xFFFFFFFFL));
        int length = words.length;
        int samples = Math.min(FINGERPRINT_WORDS, length);
        if (samples == 1) {
            hash = mix(hash ^ words[0]);
        } else {
            for (int i = 0; i < samples; i++) {
                int word = i * (length - 1) / (samples - 1);
                hash = mix(hash ^ words[word]);
            }
        }
        return hash == NOT_STORED ? 1 : hash;
    }

    private static long fingerprint(
            ByteBuf input,
            int size,
            int minimumBits,
            int maximumLocalBits,
            boolean lengthPrefixed,
            int sourceRegistrySize,
            IntUnaryOperator mapper,
            int targetRegistrySize) {
        int start = input.readerIndex();
        if (!input.isReadable()) return NOT_STORED;
        int wireBits = input.getByte(start);
        if (wireBits < 1 || wireBits > maximumLocalBits) return NOT_STORED;
        try {
            input.skipBytes(1);
            int bits = Math.max(minimumBits, wireBits);
            int entries = Wire.readLength(input, bits <= 4 ? 1 << bits : input.readableBytes());
            if (entries == 0 || entries > 1 << bits) return NOT_STORED;
            long header = bits | (long) entries << 16;
            if (size != 4096) header |= 1L << 9;
            long hash = mix(header);
            for (int i = 0; i < entries; i++) {
                int id = Wire.readVarInt(input);
                if (id < 0 || id >= sourceRegistrySize) return NOT_STORED;
                int mapped = mapper == null ? id : mapper.applyAsInt(id);
                if (mapped < 0 || mapped >= targetRegistrySize) return NOT_STORED;
                hash = mix(hash ^ (mapped & 0xFFFFFFFFL));
            }
            int perWord = 64 / bits, length = (size + perWord - 1) / perWord;
            if (lengthPrefixed && Wire.readLength(input, input.readableBytes() / Long.BYTES) != length)
                return NOT_STORED;
            if (input.readableBytes() < length * Long.BYTES) return NOT_STORED;
            int words = input.readerIndex();
            int samples = Math.min(FINGERPRINT_WORDS, length);
            if (samples == 1) {
                hash = mix(hash ^ input.getLong(words));
            } else {
                for (int i = 0; i < samples; i++) {
                    int word = i * (length - 1) / (samples - 1);
                    hash = mix(hash ^ input.getLong(words + word * Long.BYTES));
                }
            }
            return hash == NOT_STORED ? 1 : hash;
        } catch (RuntimeException malformed) {
            return NOT_STORED;
        } finally {
            input.readerIndex(start);
        }
    }

    static long mix(long value) {
        long mixed = value * 0x9E3779B97F4A7C15L;
        return mixed ^ mixed >>> 29;
    }

    /**
     * A section sharing the storage of the entry that the container at the reader index, with {@code fingerprint},
     * holds exactly, read past that container; null, with the reader index unchanged, when no entry does.
     * {@code mapper} must be pure and non-blocking.
     */
    static PalettedSection shared(
            ByteBuf input,
            boolean lengthPrefixed,
            long fingerprint,
            int sourceRegistrySize,
            IntUnaryOperator mapper,
            int targetRegistrySize) {
        if (fingerprint == NOT_STORED) return null;
        lookupCounter.increment();
        int set = set(fingerprint);
        for (int way = 0; way < WAYS; way++) {
            Entry entry = ENTRIES.get(set + way);
            if (entry == null || entry.fingerprint() != fingerprint) continue;
            candidateCounter.increment();
            var section = entry.section();
            int result = section.skipIfEncodes(
                    input,
                    lengthPrefixed,
                    sourceRegistrySize,
                    mapper,
                    targetRegistrySize,
                    PalettedSection.NO_WORD_COPY);
            if (result == PalettedSection.MATCHED) {
                hitCounter.increment();
                return section.storeView();
            }
        }
        return null;
    }

    /**
     * Stores {@code read}, the calling thread's own full read of the container with {@code fingerprint}, which then
     * shares its storage with the entry; nothing for {@link #NOT_STORED} or a section the store does not hold.
     */
    static void offer(long fingerprint, PalettedSection read) {
        if (fingerprint == NOT_STORED) return;
        var twin = read.storeTwin();
        if (twin == null) return;
        int set = set(fingerprint);
        for (int way = WAYS - 1; way > 0; way--) {
            Entry previous = ENTRIES.get(set + way - 1);
            if (previous != null) ENTRIES.set(set + way, previous);
        }
        ENTRIES.set(set, new Entry(fingerprint, twin));
        offerCounter.increment();
    }

    private static int set(long fingerprint) {
        return (int) (fingerprint >>> 40 & SETS - 1) * WAYS;
    }

    private static int biomeSet(long fingerprint) {
        return (int) (fingerprint >>> 40 & BIOME_SETS - 1) * WAYS;
    }

    /**
     * An immutable stored biome section matching the container at the reader index, read past that container; null,
     * with the reader index unchanged, when no entry matches.
     */
    static PalettedSection sharedBiome(
            ByteBuf input,
            int size,
            int maximumLocalBits,
            boolean lengthPrefixed,
            long fingerprint,
            int sourceRegistrySize,
            IntUnaryOperator mapper,
            int targetRegistrySize) {
        if (fingerprint == NOT_STORED) return null;
        biomeLookupCounter.increment();
        int set = biomeSet(fingerprint);
        for (int way = 0; way < WAYS; way++) {
            Entry entry = BIOMES.get(set + way);
            if (entry == null || entry.fingerprint() != fingerprint) continue;
            var section = entry.section();
            int result = section.skipIfEncodesBiome(
                    input,
                    size,
                    maximumLocalBits,
                    lengthPrefixed,
                    sourceRegistrySize,
                    mapper,
                    targetRegistrySize,
                    PalettedSection.NO_WORD_COPY);
            if (result == PalettedSection.MATCHED) {
                biomeHitCounter.increment();
                return section;
            }
        }
        return null;
    }

    /**
     * Stores {@code read} as an immutable biome entry when it qualifies and returns it; null when not stored.
     */
    static PalettedSection offerBiome(long fingerprint, PalettedSection read) {
        if (fingerprint == NOT_STORED) return null;
        var entry = read.biomeStoreEntry();
        if (entry == null) return null;
        int set = biomeSet(fingerprint);
        for (int way = WAYS - 1; way > 0; way--) {
            Entry previous = BIOMES.get(set + way - 1);
            if (previous != null) BIOMES.set(set + way, previous);
        }
        BIOMES.set(set, new Entry(fingerprint, entry));
        biomeOfferCounter.increment();
        return entry;
    }

    /**
     * The stored array that holds exactly {@code section}'s values, compared index by index; otherwise a new array of
     * them, which then becomes the newest entry of its set. {@code fingerprint} only picks the set and the candidates.
     */
    static int[] values(PalettedSection section, long fingerprint) {
        valueLookupCounter.increment();
        int set = (int) (fingerprint >>> 40 & VALUE_SETS - 1) * WAYS;
        for (int way = 0; way < WAYS; way++) {
            Values entry = VALUES.get(set + way);
            if (entry != null && entry.fingerprint() == fingerprint && section.holdsValues(entry.values())) {
                valueHitCounter.increment();
                return entry.values();
            }
        }
        int[] values = section.values();
        for (int way = WAYS - 1; way > 0; way--) {
            Values previous = VALUES.get(set + way - 1);
            if (previous != null) VALUES.set(set + way, previous);
        }
        VALUES.set(set, new Values(fingerprint, values));
        return values;
    }

    /** Drops every entry; reads after it share nothing until new full reads are stored. */
    public static void clear() {
        for (int i = 0; i < ENTRIES.length(); i++) ENTRIES.set(i, null);
        for (int i = 0; i < VALUES.length(); i++) VALUES.set(i, null);
        for (int i = 0; i < BIOMES.length(); i++) BIOMES.set(i, null);
    }

    /** Entries held now. */
    public static int size() {
        int held = 0;
        for (int i = 0; i < ENTRIES.length(); i++) if (ENTRIES.get(i) != null) held++;
        return held;
    }

    /** Biome section entries held now. */
    public static int biomeSize() {
        int held = 0;
        for (int i = 0; i < BIOMES.length(); i++) if (BIOMES.get(i) != null) held++;
        return held;
    }
}
