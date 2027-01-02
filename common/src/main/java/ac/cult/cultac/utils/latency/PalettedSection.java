/*
 * Palette growth and packed-long layout adapted from PacketEvents DataPalette
 * and BitStorage at 5da85d7ad888f69732e0726aad8dde8f0e0ef4c1.
 * Copyright (C) 2022 retrooper and contributors; GPL-3.0-or-later.
 * https://github.com/retrooper/packetevents
 */
package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedChunk;
import io.netty.buffer.ByteBuf;
import io.netty.util.concurrent.FastThreadLocal;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.ref.WeakReference;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.IntPredicate;
import java.util.function.IntUnaryOperator;
import org.jetbrains.annotations.ApiStatus;

/**
 * Model IDs whose storage a section pool or the {@link SectionStore} may share across connections; shared storage is
 * copied before mutation. A canonical section, which the canonical reads give for a single-entry container, is shared
 * between threads: it is never written, {@link #getAndSet} on it throws and {@link #copyOnWrite} gives an own copy.
 */
public final class PalettedSection {
    static final int BLOCK_STATES = DataTables.defaults().registry().stateCount();
    private static final AtomicReferenceArray<PalettedSection> BLOCK_SINGLES = new AtomicReferenceArray<>(BLOCK_STATES);
    private static final int BIOME_IDS = 1024, BIOME_WAYS = 8;
    private static final AtomicReferenceArray<PalettedSection> BIOME_SINGLES =
            new AtomicReferenceArray<>(BIOME_IDS * BIOME_WAYS);
    private static final int[] VALUES_PER_WORD = new int[33];
    private static final long[] WORD_RECIPROCALS = new long[33];
    private static final long ABSENT_CODE_WEIGHT = 1L << 50;
    private static final long[] NO_WORDS = new long[0];
    private static final VarHandle BIG_ENDIAN_LONGS =
            MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.BIG_ENDIAN);
    // Host-owned threads outlive a runtime generation, so their map holds only host-loaded types.
    private static final FastThreadLocal<WeakReference<byte[]>> WORD_BYTES = new FastThreadLocal<>();
    private static final FastThreadLocal<WeakReference<long[]>> CODE_WEIGHTS = new FastThreadLocal<>();
    private static final FastThreadLocal<WeakReference<long[]>> PLAIN_WORDS = new FastThreadLocal<>();
    private static final FastThreadLocal<WeakReference<byte[]>> CODES = new FastThreadLocal<>();
    private static final int SCRATCH_BYTES = 1024 * Long.BYTES;
    private static final int SCRATCH_CODES = 1 << 8;
    static final int MATCHED = -2;
    static final int NO_WORD_COPY = -1;
    private static final String STORED_WRITE = "A stored section is never written";

    static {
        for (int bits = 1; bits <= 32; bits++) {
            int perWord = 64 / bits;
            VALUES_PER_WORD[bits] = perWord;
            WORD_RECIPROCALS[bits] = ((1L << 32) + perWord - 1) / perWord;
        }
    }

    private final short size;
    private final byte minimumBits, maximumLocalBits;
    private byte bits;
    private int registrySize, paletteSize;
    private int[] palette;
    private Int2IntOpenHashMap indices;
    private long[] words;
    /**
     * Whether {@link #words} are {@link PackedCells}, which nothing writes, and {@link #palette} ends with its last
     * entry: {@link #ownStorage} unpacks both.
     */
    private boolean packed;

    private boolean sharedStorage;
    private boolean sharedByPool;
    private boolean canonical;
    /** Storage shared only with a {@link SectionStore} entry: an own read would hold it unshared. */
    private boolean sharedByStore;
    /** A {@link SectionStore} entry's section, which every thread reads and nothing writes. */
    private boolean stored;

    private PalettedSection(int size, int minimumBits, int maximumLocalBits, int registrySize, int initial) {
        this(size, minimumBits, maximumLocalBits, registrySize, 0, new int[] {initial}, 1, NO_WORDS, false);
    }

    private PalettedSection(
            int size,
            int minimumBits,
            int maximumLocalBits,
            int registrySize,
            int bits,
            int[] palette,
            int paletteSize,
            long[] words,
            boolean packed) {
        this.size = (short) size;
        this.minimumBits = (byte) minimumBits;
        this.maximumLocalBits = (byte) maximumLocalBits;
        this.registrySize = registrySize;
        this.bits = (byte) bits;
        this.palette = palette;
        this.paletteSize = paletteSize;
        this.words = words;
        this.packed = packed;
    }

    public static PalettedSection blocks() {
        return new PalettedSection(4096, 4, 8, BLOCK_STATES, 0);
    }

    /** Pinned 26.3 PalettedContainer.read: configuration chooses the in-memory width. */
    public static PalettedSection readBlocks(ByteBuf input) {
        return read(input, 4096, 4, 8, BLOCK_STATES, false);
    }

    /**
     * The biome cells of a section on {@code version}'s wire. LevelChunkSection holds a cell per block from 26.4
     * (Strategy#createForBiomes, four bits an axis), and the 4x4x4 noise cells before it.
     */
    public static int biomeCells(ProtocolVersion version) {
        return version.atLeast(ProtocolVersion.V26_4) ? 4096 : 64;
    }

    /**
     * The widest local palette of {@code version}'s biome container: linear to 4 bits and hashed to 8 from 26.4, each
     * at its own width, and linear to 3 bits before it; wider entries are global.
     */
    private static int biomeLocalBits(ProtocolVersion version) {
        return version.atLeast(ProtocolVersion.V26_4) ? 8 : 3;
    }

    /** A model wire biome container's value at every cell, {@link #biomeCells} of them. */
    public static int[] readBiomes(ByteBuf input, int registrySize) {
        return readCanonicalBiomes(input, registrySize).values();
    }

    /** {@link #readBiomes(ByteBuf, int)}'s values in {@link #sharedValues}' array, which no caller may write. */
    public static int[] readBiomeValues(ByteBuf input, int registrySize) {
        return readCanonicalBiomes(input, registrySize).sharedValues();
    }

    /** A block container in {@code version}'s framing; global entries use that version's registry size. */
    public static PalettedSection readBlocks(ByteBuf input, ProtocolVersion version, int registrySize) {
        return read(input, 4096, 4, 8, registrySize, !version.atLeast(ProtocolVersion.V1_21_5));
    }

    /** A biome container in {@code version}'s framing and cell count. */
    public static PalettedSection readBiomes(ByteBuf input, ProtocolVersion version, int registrySize) {
        return read(
                input,
                biomeCells(version),
                1,
                biomeLocalBits(version),
                registrySize,
                !version.atLeast(ProtocolVersion.V1_21_5));
    }

    /** Moves past a block container in {@code version}'s framing, as {@link #readBlocks} reads it, holding nothing. */
    public static void skipBlocks(ByteBuf input, ProtocolVersion version, int registrySize) {
        skip(input, 4096, 4, 8, registrySize, !version.atLeast(ProtocolVersion.V1_21_5));
    }

    /** Moves past a biome container in {@code version}'s framing, as {@link #readBiomes} reads it, holding nothing. */
    public static void skipBiomes(ByteBuf input, ProtocolVersion version, int registrySize) {
        skip(
                input,
                biomeCells(version),
                1,
                biomeLocalBits(version),
                registrySize,
                !version.atLeast(ProtocolVersion.V1_21_5));
    }

    private static void skip(
            ByteBuf input, int size, int minimumBits, int maximumLocalBits, int registrySize, boolean lengthPrefixed) {
        int requestedBits = input.readByte();
        boolean global = requestedBits < 0 || requestedBits > maximumLocalBits;
        if (global && registrySize <= 0) throw new IllegalArgumentException("Unknown global palette registry size");
        int bits = requestedBits == 0
                ? 0
                : global ? 32 - Integer.numberOfLeadingZeros(registrySize - 1) : Math.max(minimumBits, requestedBits);
        if (bits == 0 && !global) {
            Wire.readVarInt(input);
        } else if (!global) {
            int paletteSize = Wire.readLength(input, bits <= 4 ? 1 << bits : input.readableBytes());
            for (int i = 0; i < paletteSize; i++) Wire.readVarInt(input);
        }
        int words = bits == 0 ? 0 : (size + 64 / bits - 1) / (64 / bits);
        if (lengthPrefixed) words = Wire.readLength(input, input.readableBytes() / Long.BYTES);
        Wire.requireBytes(input, words * Long.BYTES);
        input.skipBytes(words * Long.BYTES);
    }

    /** {@link #readBlocks(ByteBuf, ProtocolVersion, int)} then {@link #remap}, remapping the read storage in place. */
    public static PalettedSection readBlocks(
            ByteBuf input, ProtocolVersion version, int registrySize, IntUnaryOperator mapper, int targetRegistrySize) {
        return readBlocks(input, version, registrySize).remap(mapper, targetRegistrySize, true);
    }

    /**
     * As {@link #readBlocks(ByteBuf, ProtocolVersion, int, IntUnaryOperator, int)}, sharing the storage of a section in
     * {@code pool} when the container holds exactly its contents. {@code mapper} must be pure and non-blocking: it runs
     * under the pool's lock, possibly once per pooled candidate.
     */
    public static PalettedSection readBlocks(
            ByteBuf input,
            ProtocolVersion version,
            int registrySize,
            IntUnaryOperator mapper,
            int targetRegistrySize,
            SectionPool pool) {
        return readBlocksPooled(input, version, registrySize, mapper, targetRegistrySize, pool)
                .states();
    }

    /**
     * A block container read; {@code pooledFluidCount} is the fluid count of the contents of the pooled section it shares
     * storage with, on a wire before 26.1, or -1.
     */
    public record PooledRead(PalettedSection states, int pooledFluidCount) {}

    /**
     * As {@link #readBlocks(ByteBuf, ProtocolVersion, int, IntUnaryOperator, int, SectionPool)}, also giving a matched
     * pooled section's fluid count by its contents, which wires before 26.1 do not carry.
     */
    public static PooledRead readBlocksPooled(
            ByteBuf input,
            ProtocolVersion version,
            int registrySize,
            IntUnaryOperator mapper,
            int targetRegistrySize,
            SectionPool pool) {
        return readBlocksPooled(input, version, registrySize, mapper, targetRegistrySize, pool, false);
    }

    /**
     * As {@link #readBlocksPooled(ByteBuf, ProtocolVersion, int, IntUnaryOperator, int, SectionPool)}; a single-entry
     * container gives a canonical section.
     */
    public static PooledRead readCanonicalBlocksPooled(
            ByteBuf input,
            ProtocolVersion version,
            int registrySize,
            IntUnaryOperator mapper,
            int targetRegistrySize,
            SectionPool pool) {
        return readBlocksPooled(input, version, registrySize, mapper, targetRegistrySize, pool, true);
    }

    private static PooledRead readBlocksPooled(
            ByteBuf input,
            ProtocolVersion version,
            int registrySize,
            IntUnaryOperator mapper,
            int targetRegistrySize,
            SectionPool pool,
            boolean canonical) {
        boolean lengthPrefixed = !version.atLeast(ProtocolVersion.V1_21_5);
        long fingerprint = SectionStore.fingerprint(input, lengthPrefixed, registrySize, mapper, targetRegistrySize);
        if (pool != null) {
            var shared = pool.sharedBlocks(
                    input,
                    lengthPrefixed,
                    fingerprint,
                    registrySize,
                    mapper,
                    targetRegistrySize,
                    !version.atLeast(ProtocolVersion.V26_1));
            if (shared != null) return shared;
        }
        var stored = SectionStore.shared(input, lengthPrefixed, fingerprint, registrySize, mapper, targetRegistrySize);
        if (stored != null) return new PooledRead(pool != null ? countedFullRead(stored) : stored, -1);
        var read = canonical
                ? readCanonical(input, 4096, 4, 8, registrySize, lengthPrefixed, true, mapper, targetRegistrySize)
                : readBlocks(input, version, registrySize, mapper, targetRegistrySize);
        SectionStore.offer(fingerprint, read);
        return new PooledRead(pool != null ? countedFullRead(read) : read, -1);
    }

    /** As {@link #readBlocks(ByteBuf)}, sharing the storage of a section in {@code pool} that the container holds. */
    public static PalettedSection readBlocks(ByteBuf input, SectionPool pool) {
        long fingerprint = SectionStore.fingerprint(input, false);
        if (pool != null) {
            var shared = pool.sharedBlocks(
                    input, false, fingerprint, BLOCK_STATES, IntUnaryOperator.identity(), BLOCK_STATES);
            if (shared != null) return shared.states();
        }
        var read =
                SectionStore.shared(input, false, fingerprint, BLOCK_STATES, IntUnaryOperator.identity(), BLOCK_STATES);
        if (read == null) {
            read = readBlocks(input);
            SectionStore.offer(fingerprint, read);
        }
        return pool != null ? countedFullRead(read) : read;
    }

    /**
     * As {@link #readBlocks(ByteBuf, SectionPool)}, its pool counts held in {@code counts}; a single-entry container
     * gives a canonical section.
     */
    public static PalettedSection readCanonicalBlocks(ByteBuf input, SectionPool pool, SectionPool.ReadCounts counts) {
        long fingerprint = SectionStore.fingerprint(input, false);
        if (pool != null) {
            var shared = pool.sharedBlocks(
                    input, false, fingerprint, BLOCK_STATES, IntUnaryOperator.identity(), BLOCK_STATES, counts);
            if (shared != null) return shared.states();
        }
        var read =
                SectionStore.shared(input, false, fingerprint, BLOCK_STATES, IntUnaryOperator.identity(), BLOCK_STATES);
        if (read == null) {
            read = readCanonical(input, 4096, 4, 8, BLOCK_STATES, false, false, null, BLOCK_STATES);
            SectionStore.offer(fingerprint, read);
        }
        if (pool != null && read.bits != 0) counts.fullRead();
        return read;
    }

    /** {@link #readBiomes(ByteBuf, int)}'s section; a single-entry container gives a canonical section. */
    public static PalettedSection readCanonicalBiomes(ByteBuf input, int registrySize) {
        return readCanonical(
                input,
                biomeCells(ProtocolVersion.MODEL),
                1,
                biomeLocalBits(ProtocolVersion.MODEL),
                registrySize,
                false,
                false,
                null,
                registrySize);
    }

    /**
     * As {@link #readCanonicalBiomes(ByteBuf, int)}, sharing immutable local multi-entry biome sections through
     * {@link SectionStore}. Callers must never mutate the returned section.
     */
    @ApiStatus.Internal
    public static PalettedSection readSharedBiomes(ByteBuf input, int registrySize) {
        return readSharedBiomes(
                input,
                biomeCells(ProtocolVersion.MODEL),
                biomeLocalBits(ProtocolVersion.MODEL),
                registrySize,
                false,
                false,
                null,
                registrySize);
    }

    private static PalettedSection countedFullRead(PalettedSection read) {
        if (read.bits != 0) SectionPool.multiValueFullReadCounter.increment();
        return read;
    }

    /** {@link #readBiomes(ByteBuf, ProtocolVersion, int)} then {@link #remap}, remapping the read storage in place. */
    public static PalettedSection readBiomes(
            ByteBuf input, ProtocolVersion version, int registrySize, IntUnaryOperator mapper, int targetRegistrySize) {
        return readBiomes(input, version, registrySize).remap(mapper, targetRegistrySize, true);
    }

    /**
     * As {@link #readBiomes(ByteBuf, ProtocolVersion, int, IntUnaryOperator, int)}; a single-entry container gives a
     * canonical section.
     */
    public static PalettedSection readCanonicalBiomes(
            ByteBuf input, ProtocolVersion version, int registrySize, IntUnaryOperator mapper, int targetRegistrySize) {
        return readCanonical(
                input,
                biomeCells(version),
                1,
                biomeLocalBits(version),
                registrySize,
                !version.atLeast(ProtocolVersion.V1_21_5),
                true,
                mapper,
                targetRegistrySize);
    }

    /**
     * As {@link #readCanonicalBiomes(ByteBuf, ProtocolVersion, int, IntUnaryOperator, int)}, sharing immutable local
     * multi-entry biome sections through {@link SectionStore}. Callers must never mutate the returned section.
     */
    @ApiStatus.Internal
    public static PalettedSection readSharedBiomes(
            ByteBuf input, ProtocolVersion version, int registrySize, IntUnaryOperator mapper, int targetRegistrySize) {
        return readSharedBiomes(
                input,
                biomeCells(version),
                biomeLocalBits(version),
                registrySize,
                !version.atLeast(ProtocolVersion.V1_21_5),
                true,
                mapper,
                targetRegistrySize);
    }

    private static PalettedSection readSharedBiomes(
            ByteBuf input,
            int size,
            int maximumLocalBits,
            int registrySize,
            boolean lengthPrefixed,
            boolean remap,
            IntUnaryOperator mapper,
            int targetRegistrySize) {
        if (!input.isReadable() || input.getByte(input.readerIndex()) == 0) {
            return readCanonical(
                    input, size, 1, maximumLocalBits, registrySize, lengthPrefixed, remap, mapper, targetRegistrySize);
        }
        IntUnaryOperator effectiveMapper = remap ? mapper : IntUnaryOperator.identity();
        long fingerprint = effectiveMapper == null
                ? SectionStore.NOT_STORED
                : SectionStore.biomeFingerprint(
                        input,
                        size,
                        maximumLocalBits,
                        lengthPrefixed,
                        registrySize,
                        effectiveMapper,
                        targetRegistrySize);
        if (fingerprint != SectionStore.NOT_STORED) {
            var stored = SectionStore.sharedBiome(
                    input,
                    size,
                    maximumLocalBits,
                    lengthPrefixed,
                    fingerprint,
                    registrySize,
                    effectiveMapper,
                    targetRegistrySize);
            if (stored != null) return stored;
        }
        var read = read(input, size, 1, maximumLocalBits, registrySize, lengthPrefixed);
        if (remap) read = read.remap(mapper, targetRegistrySize, true);
        var stored = SectionStore.offerBiome(fingerprint, read);
        return stored != null ? stored : read;
    }

    /**
     * {@link #read} then, when {@code remap} holds, {@link #remap} in place: the same reads, mapper calls and failures
     * in the same order. A single-entry container gives the canonical section for its entry.
     */
    private static PalettedSection readCanonical(
            ByteBuf input,
            int size,
            int minimumBits,
            int maximumLocalBits,
            int registrySize,
            boolean lengthPrefixed,
            boolean remap,
            IntUnaryOperator mapper,
            int targetRegistrySize) {
        if (!input.isReadable() || input.getByte(input.readerIndex()) != 0) {
            var section = read(input, size, minimumBits, maximumLocalBits, registrySize, lengthPrefixed);
            return remap ? section.remap(mapper, targetRegistrySize, true) : section;
        }
        input.skipBytes(1);
        int value = readId(input, registrySize);
        if (lengthPrefixed) {
            int length = Wire.readLength(input, input.readableBytes() / Long.BYTES);
            if (length != 0) input.skipBytes(length * Long.BYTES);
        }
        if (!remap) return single(size, minimumBits, maximumLocalBits, registrySize, value);
        return single(
                size, minimumBits, maximumLocalBits, targetRegistrySize, mapped(mapper, value, targetRegistrySize));
    }

    /** The canonical section holding {@code value} at every index; published whole, so any thread may read it. */
    private static PalettedSection single(
            int size, int minimumBits, int maximumLocalBits, int registrySize, int value) {
        // Only block containers start at four bits; a biome container of either cell count has its own slots.
        boolean blocks = minimumBits == 4;
        var singles = blocks ? BLOCK_SINGLES : BIOME_SINGLES;
        int slot = blocks
                ? value
                : value < BIOME_IDS ? value * BIOME_WAYS + (registrySize & 3) + (size == 64 ? 0 : 4) : -1;
        boolean cached = slot >= 0 && slot < singles.length();
        var held = cached ? singles.get(slot) : null;
        if (held != null
                && held.size == size
                && held.minimumBits == minimumBits
                && held.maximumLocalBits == maximumLocalBits
                && held.registrySize == registrySize) return held;
        var created = new PalettedSection(size, minimumBits, maximumLocalBits, registrySize, value);
        created.sharedStorage = true;
        created.canonical = true;
        if (cached) singles.set(slot, created);
        return created;
    }

    private static PalettedSection read(
            ByteBuf input, int size, int minimumBits, int maximumLocalBits, int registrySize, boolean lengthPrefixed) {
        var section =
                new PalettedSection(size, minimumBits, maximumLocalBits, registrySize, 0, null, 0, NO_WORDS, false);
        int wireBits = input.readByte();
        section.configure(wireBits);
        if (section.bits == 0 && !section.isGlobal()) {
            section.palette[0] = readId(input, registrySize);
            section.paletteSize = 1;
        } else if (!section.isGlobal()) {
            section.paletteSize =
                    Wire.readLength(input, section.bits <= 4 ? section.palette.length : input.readableBytes());
            if (section.paletteSize > section.palette.length) section.palette = new int[section.paletteSize];
            for (int i = 0; i < section.paletteSize; i++) section.palette[i] = readId(input, registrySize);
        }
        if (lengthPrefixed) {
            // 1.21.2-1.21.4 PalettedContainer.read discards readLongArray's result when its
            // length differs from the configured storage, which then stays zeroed.
            int length = Wire.readLength(input, input.readableBytes() / Long.BYTES);
            if (length != section.words.length) {
                input.skipBytes(length * Long.BYTES);
                return section;
            }
        }
        // Since 1.21.5 arrays have a fixed length derived from the configuration.
        int bytes = section.words.length * Long.BYTES;
        if (bytes > 0 && input.readableBytes() >= bytes) {
            readWords(input, section.words);
            input.skipBytes(bytes);
        } else {
            for (int i = 0; i < section.words.length; i++) section.words[i] = input.readLong();
        }
        return section;
    }

    private static void readWords(ByteBuf input, long[] words) {
        int index = input.readerIndex();
        byte[] array = input.hasArray() ? input.array() : copiedBytes(input, index, words.length * Long.BYTES);
        if (array == null) {
            for (int i = 0; i < words.length; i++) words[i] = input.getLong(index + i * Long.BYTES);
            return;
        }
        int offset = input.hasArray() ? input.arrayOffset() + index : 0;
        for (int i = 0; i < words.length; i++) words[i] = (long) BIG_ENDIAN_LONGS.get(array, offset + i * Long.BYTES);
    }

    /**
     * This thread's copy of the {@code length} bytes, a whole number of longs, at {@code index}, null when they exceed
     * the scratch; only the calling method reads it.
     */
    private static byte[] copiedBytes(ByteBuf input, int index, int length) {
        if (length > SCRATCH_BYTES) return null;
        byte[] bytes = heldBytes();
        if (bytes == null) {
            bytes = new byte[SCRATCH_BYTES];
            WORD_BYTES.set(new WeakReference<>(bytes));
        }
        // Without a memory address, a direct buffer's getBytes into an array allocates an NIO view per call.
        if (!input.isDirect() || input.hasMemoryAddress()) input.getBytes(index, bytes, 0, length);
        else for (int i = 0; i < length; i += Long.BYTES) BIG_ENDIAN_LONGS.set(bytes, i, input.getLong(index + i));
        return bytes;
    }

    private static byte[] heldBytes() {
        WeakReference<byte[]> reference = WORD_BYTES.get();
        return reference == null ? null : reference.get();
    }

    /** Pinned 26.3 PalettedContainer.write framing: bits, palette, fixed-length words. */
    public void write(ByteBuf output) {
        long[] plain = plainWords();
        output.writeByte(bits);
        if (!isGlobal()) {
            if (bits == 0) Wire.writeVarInt(output, palette[0]);
            else {
                Wire.writeVarInt(output, paletteSize);
                for (int i = 0; i < paletteSize; i++) Wire.writeVarInt(output, palette[i]);
            }
        }
        for (int i = 0, length = wordCount(); i < length; i++) output.writeLong(plain[i]);
    }

    /** The bytes {@link #write(ByteBuf)} writes. */
    public int writtenBytes() {
        int bytes = 1 + wordCount() * Long.BYTES;
        if (isGlobal()) return bytes;
        if (bits == 0) return bytes + varIntBytes(palette[0]);
        bytes += varIntBytes(paletteSize);
        for (int i = 0; i < paletteSize; i++) bytes += varIntBytes(palette[i]);
        return bytes;
    }

    /**
     * As {@link #write(ByteBuf)}, the {@link #writtenBytes} bytes into {@code into} from {@code offset}; returns the
     * index past the last one.
     */
    public int write(byte[] into, int offset) {
        int at = offset;
        into[at++] = (byte) bits;
        if (!isGlobal()) {
            if (bits == 0) at = putVarInt(into, at, palette[0]);
            else {
                at = putVarInt(into, at, paletteSize);
                for (int i = 0; i < paletteSize; i++) at = putVarInt(into, at, palette[i]);
            }
        }
        long[] plain = plainWords();
        for (int i = 0, length = wordCount(); i < length; i++) {
            BIG_ENDIAN_LONGS.set(into, at, plain[i]);
            at += Long.BYTES;
        }
        return at;
    }

    /** The bytes {@link Wire#writeVarInt} writes for {@code value}. */
    private static int varIntBytes(int value) {
        return value == 0 ? 1 : (31 - Integer.numberOfLeadingZeros(value)) / 7 + 1;
    }

    private static int putVarInt(byte[] into, int at, int value) {
        while ((value & ~0x7f) != 0) {
            into[at++] = (byte) ((value & 0x7f) | 0x80);
            value >>>= 7;
        }
        into[at++] = (byte) value;
        return at;
    }

    /**
     * The same entries under another registry's IDs. Local palettes keep their layout; a global
     * container is repacked at the target registry's width.
     */
    public PalettedSection remap(IntUnaryOperator mapper, int targetRegistrySize) {
        return remap(mapper, targetRegistrySize, false);
    }

    private PalettedSection remap(IntUnaryOperator mapper, int targetRegistrySize, boolean reuseStorage) {
        if (isGlobal()) {
            int targetBits = 32 - Integer.numberOfLeadingZeros(targetRegistrySize - 1);
            if (reuseStorage && !sharedStorage && targetBits > maximumLocalBits && targetBits == bits)
                return remapGlobalWords(mapper, targetRegistrySize);
            var result = new PalettedSection(
                    size,
                    minimumBits,
                    maximumLocalBits,
                    targetRegistrySize,
                    mapped(mapper, get(0), targetRegistrySize));
            if (targetBits > maximumLocalBits) result.configure(-1);
            // A smaller target registry is a local configuration on the wire; grow into it.
            for (int i = 0; i < size; i++) {
                int id = mapped(mapper, get(i), targetRegistrySize);
                if (result.isGlobal()) result.setCode(i, id);
                else result.getAndSet(i, id);
            }
            return result;
        }
        var result = reuseStorage && !canonical && !sharedStorage
                ? this
                : new PalettedSection(
                        size,
                        minimumBits,
                        maximumLocalBits,
                        targetRegistrySize,
                        bits,
                        palette.clone(),
                        paletteSize,
                        words.clone(),
                        packed);
        for (int i = 0; i < paletteSize; i++) result.palette[i] = mapped(mapper, palette[i], targetRegistrySize);
        result.registrySize = targetRegistrySize;
        return result;
    }

    /**
     * {@link #remap}'s global repack written into this section's own words, for a target of this width: the same
     * mapper calls and failures in the same order, and unused bits cleared.
     */
    private PalettedSection remapGlobalWords(IntUnaryOperator mapper, int targetRegistrySize) {
        mapped(mapper, get(0), targetRegistrySize);
        int perWord = 64 / bits;
        long mask = (1L << bits) - 1;
        for (int word = 0, index = 0; word < words.length; word++) {
            long source = words[word], packed = 0;
            int end = Math.min(perWord, size - index) * bits;
            for (int shift = 0; shift < end; shift += bits, index++) {
                int code = (int) (source >>> shift & mask);
                if (code >= registrySize) throw new IllegalStateException("Missing section registry ID " + code);
                packed |= (long) mapped(mapper, code, targetRegistrySize) << shift;
            }
            words[word] = packed;
        }
        registrySize = targetRegistrySize;
        return this;
    }

    private static int mapped(IntUnaryOperator mapper, int id, int registrySize) {
        int result = mapper.applyAsInt(id);
        if (result < 0 || result >= registrySize)
            throw new IllegalArgumentException("Unknown section registry ID " + id + " -> " + result);
        return result;
    }

    private static int readId(ByteBuf input, int registrySize) {
        int id = Wire.readVarInt(input);
        if (id < 0 || id >= registrySize) throw new IllegalArgumentException("Unknown section registry ID " + id);
        return id;
    }

    private void configure(int requestedBits) {
        bits = (byte)
                (requestedBits == 0
                        ? 0
                        : requestedBits >= 1 && requestedBits <= maximumLocalBits
                                ? Math.max(minimumBits, requestedBits)
                                : 32 - Integer.numberOfLeadingZeros(registrySize - 1));
        boolean global = requestedBits < 0 || requestedBits > maximumLocalBits;
        palette = global ? null : new int[1 << bits];
        paletteSize = 0;
        indices = null;
        words = bits == 0 ? NO_WORDS : new long[(size + 64 / bits - 1) / (64 / bits)];
    }

    private boolean isGlobal() {
        return palette == null;
    }

    private void indexPalette() {
        if (bits <= 4 || isGlobal()) return;
        indices = new Int2IntOpenHashMap(paletteSize);
        indices.defaultReturnValue(-1);
        for (int i = 0; i < paletteSize; i++) indices.putIfAbsent(palette[i], i);
    }

    private int codeAt(int index) {
        if (bits == 0) return 0;
        if (packed) return PackedCells.code(words, bits, index);
        int word = wordIndex(index, bits);
        return (int) (words[word] >>> ((index - word * VALUES_PER_WORD[bits]) * bits) & ((1L << bits) - 1));
    }

    /** {@code index / (64 / bits)}, exact for {@code 0 <= index < 65536}. */
    static int wordIndex(int index, int bits) {
        return (int) (index * WORD_RECIPROCALS[bits] >>> 32);
    }

    private void setCode(int index, int code) {
        if (bits == 0) return;
        int perWord = 64 / bits, shift = (index % perWord) * bits;
        long mask = (1L << bits) - 1;
        if (code < 0 || code > mask)
            throw new IllegalArgumentException("Section palette index does not fit " + bits + " bits");
        words[index / perWord] = words[index / perWord] & ~(mask << shift) | ((long) code & mask) << shift;
    }

    public int get(int index) {
        int code = codeAt(index);
        if (isGlobal()) {
            if (code >= registrySize) throw new IllegalStateException("Missing section registry ID " + code);
            return code;
        }
        if (code >= paletteSize) throw new IllegalStateException("Missing section palette entry " + code);
        return palette[code];
    }

    public int getAndSet(int index, int state) {
        if (sharedStorage || packed) ownStorage();
        int code = idFor(state);
        int previous = get(index);
        setCode(index, code);
        return previous;
    }

    private int idFor(int state) {
        if (isGlobal()) return state;
        if (indices == null) indexPalette();
        int existing = -1;
        if (indices != null) existing = indices.get(state);
        else
            for (int i = 0; i < paletteSize; i++)
                if (palette[i] == state) {
                    existing = i;
                    break;
                }
        if (existing >= 0) return existing;
        if (paletteSize < 1 << bits) {
            int added = paletteSize++;
            palette[added] = state;
            if (indices != null) indices.put(state, added);
            return added;
        }
        int[] oldPalette = palette;
        long[] oldWords = words;
        int oldBits = bits;
        configure(bits + 1);
        if (bits > 4 && !isGlobal()) indexPalette();
        // Repack in storage order, preserving the client's palette assignment order.
        for (int i = 0; i < size; i++) {
            int oldCode = oldBits == 0
                    ? 0
                    : (int) (oldWords[i / (64 / oldBits)] >>> ((i % (64 / oldBits)) * oldBits) & ((1L << oldBits) - 1));
            setCode(i, idFor(oldPalette[oldCode]));
        }
        return idFor(state);
    }

    public PalettedSection copy() {
        return new PalettedSection(
                size,
                minimumBits,
                maximumLocalBits,
                registrySize,
                bits,
                palette == null ? null : palette.clone(),
                paletteSize,
                packed ? words : words.clone(),
                packed);
    }

    /** As {@link #copy}, sharing this section's storage until either section is next written. */
    public PalettedSection copyOnWrite() {
        if (canonical) return owned();
        if (stored) throw new IllegalStateException(STORED_WRITE);
        var result = new PalettedSection(
                size, minimumBits, maximumLocalBits, registrySize, bits, palette, paletteSize, words, packed);
        result.sharedStorage = true;
        sharedStorage = true;
        sharedByPool = false;
        sharedByStore = false;
        return result;
    }

    /** As {@link #copyOnWrite}, for a pooled section whose storage a wire read shares. */
    PalettedSection copyOnWriteFromPool() {
        if (canonical) return owned();
        boolean byPool = sharedByPool || !sharedStorage || sharedByStore;
        var result = copyOnWrite();
        result.sharedByPool = true;
        sharedByPool = byPool;
        return result;
    }

    /** Whether this is a canonical section, which every thread shares and nothing writes. */
    public boolean isCanonical() {
        return canonical;
    }

    /** This section, or an own copy of a canonical one. */
    PalettedSection owned() {
        return canonical ? new PalettedSection(size, minimumBits, maximumLocalBits, registrySize, palette[0]) : this;
    }

    /** Whether this section holds exactly what {@code single}, a single-entry section, holds, in every field. */
    boolean sameSingle(PalettedSection single) {
        return bits == 0
                && !isGlobal()
                && paletteSize == 1
                && palette.length == 1
                && words.length == 0
                && size == single.size
                && minimumBits == single.minimumBits
                && maximumLocalBits == single.maximumLocalBits
                && registrySize == single.registrySize
                && palette[0] == single.singleValue();
    }

    /** The entry {@link #forEachCount} reports for all {@link #size()} indices, or -1 when it reports others. */
    int loneEntry() {
        return paletteSize == 1 ? palette[0] : -1;
    }

    /** The number of cells. */
    public int size() {
        return size;
    }

    /**
     * A {@link SectionStore} entry over this own, unpublished read's storage, which this section then shares; null
     * for a section the store does not hold: a single-entry, global or empty palette, or a short word array.
     */
    PalettedSection storeTwin() {
        if (canonical
                || stored
                || sharedStorage
                || size != 4096
                || minimumBits != 4
                || maximumLocalBits != 8
                || isGlobal()
                || bits == 0
                || paletteSize == 0
                || paletteSize > 1 << bits
                || palette.length > 1 << maximumLocalBits
                || wordCount() != (size + 64 / bits - 1) / (64 / bits)) return null;
        var twin = new PalettedSection(
                size, minimumBits, maximumLocalBits, registrySize, bits, palette, paletteSize, words, packed);
        twin.sharedStorage = true;
        twin.stored = true;
        sharedStorage = true;
        sharedByStore = true;
        return twin;
    }

    /** A section over a {@link SectionStore} entry's storage, as an own read of the same container holds it. */
    PalettedSection storeView() {
        var view = new PalettedSection(
                size, minimumBits, maximumLocalBits, registrySize, bits, palette, paletteSize, words, packed);
        view.sharedStorage = true;
        view.sharedByStore = true;
        return view;
    }

    /**
     * Marks this own, unpublished, valid local multi-entry biome section as a shared {@link SectionStore} entry; null
     * when it does not qualify.
     */
    PalettedSection biomeStoreEntry() {
        if (canonical
                || stored
                || sharedStorage
                || minimumBits != 1
                || isGlobal()
                || bits == 0
                || paletteSize == 0
                || paletteSize > 1 << bits
                || palette.length > 1 << maximumLocalBits
                || words.length != (size + 64 / bits - 1) / (64 / bits)
                || firstInvalidCode() >= 0) return null;
        sharedStorage = true;
        stored = true;
        return this;
    }

    /** Whether this biome section is canonical or stored in {@link SectionStore} and therefore immutable. */
    boolean isImmutableBiome() {
        return canonical || stored;
    }

    /** Fails exactly as reading every cell in order fails when any cell holds a code without an entry. */
    @ApiStatus.Internal
    public void validateCodes() {
        if (minimumBits == 1 && isImmutableBiome()) return;
        int invalid = firstInvalidCode();
        if (invalid >= 0) {
            throw new IllegalStateException(
                    (isGlobal() ? "Missing section registry ID " : "Missing section palette entry ") + invalid);
        }
    }

    /** Returns the first out-of-range code in index order, or -1 when every cell's code has an entry. */
    private int firstInvalidCode() {
        if (size == 0) return -1;
        int limit = isGlobal() ? registrySize : paletteSize;
        if (bits == 0) return limit <= 0 ? 0 : -1;
        if (bits <= 30 && limit >= 1 << bits) return -1;
        int perWord = VALUES_PER_WORD[bits];
        if (words.length < (size + perWord - 1) / perWord) {
            for (int i = 0; i < size; i++) {
                int code = codeAt(i);
                if (code >= limit) return code;
            }
            return -1;
        }
        long mask = (1L << bits) - 1;
        int full = size / perWord;
        for (int wordIndex = 0; wordIndex < full; wordIndex++) {
            long word = words[wordIndex];
            for (int slot = 0; slot < perWord; slot++, word >>>= bits) {
                int code = (int) (word & mask);
                if (code >= limit) return code;
            }
        }
        if (full * perWord < size) {
            long word = words[full];
            for (int index = full * perWord; index < size; index++, word >>>= bits) {
                int code = (int) (word & mask);
                if (code >= limit) return code;
            }
        }
        return -1;
    }

    /** The words a container of this width holds them in: {@link #words} themselves unless packed. */
    int wordCount() {
        return packed ? (size + VALUES_PER_WORD[bits] - 1) / VALUES_PER_WORD[bits] : words.length;
    }

    /**
     * The first {@link #wordCount} elements are this section's words, which the caller only reads; of a packed section
     * they are this thread's scratch until its next call.
     */
    long[] plainWords() {
        if (!packed) return words;
        return unpacked(scratchWords());
    }

    private static byte[] scratchCodes() {
        WeakReference<byte[]> reference = CODES.get();
        byte[] scratch = reference == null ? null : reference.get();
        if (scratch == null) {
            scratch = new byte[PackedCells.SCRATCH_CODES];
            CODES.set(new WeakReference<>(scratch));
        }
        return scratch;
    }

    private static long[] scratchWords() {
        WeakReference<long[]> reference = PLAIN_WORDS.get();
        long[] scratch = reference == null ? null : reference.get();
        if (scratch == null) {
            scratch = new long[PackedCells.SCRATCH_WORDS];
            PLAIN_WORDS.set(new WeakReference<>(scratch));
        }
        return scratch;
    }

    private long[] unpacked(long[] into) {
        PackedCells.unpack(words, bits, into, bits == 4 ? null : scratchCodes());
        return into;
    }

    private boolean sameWords(PalettedSection other) {
        if (packed && other.packed) return Arrays.equals(words, other.words);
        int length = wordCount();
        return length == other.wordCount() && Arrays.equals(plainWords(), 0, length, other.plainWords(), 0, length);
    }

    /**
     * Packs the words of this block section, which no other thread and no other section reads yet, when that makes them
     * clearly smaller. Every read gives the same as before, and the next write unpacks them.
     */
    void pack() {
        if (packed
                || sharedStorage
                || size != 4096
                || minimumBits != 4
                || isGlobal()
                || bits == 0
                || palette.length != 1 << bits
                || words.length != (size + VALUES_PER_WORD[bits] - 1) / VALUES_PER_WORD[bits]) return;
        long[] smaller = PackedCells.pack(words, bits, bits == 4 ? null : scratchCodes(), scratchWords());
        if (smaller == null) return;
        words = smaller;
        palette = Arrays.copyOf(palette, paletteSize);
        packed = true;
        indices = null;
    }

    private void ownStorage() {
        if (canonical) throw new IllegalStateException("A canonical section is never written");
        if (stored) throw new IllegalStateException(STORED_WRITE);
        if (sharedByPool) {
            SectionPool.sharedCloneCounter.increment();
            sharedByPool = false;
        }
        if (sharedByStore) {
            SectionStore.cloneCounter.increment();
            sharedByStore = false;
        }
        if (palette != null) palette = packed ? Arrays.copyOf(palette, 1 << bits) : palette.clone();
        words = packed ? unpacked(new long[wordCount()]) : words.clone();
        packed = false;
        sharedStorage = false;
    }

    public PalettedSection translated(IntUnaryOperator mapper) {
        var changes = new Int2IntOpenHashMap();
        forEachCount((id, count) -> changes.put(id, mapper.applyAsInt(id)));
        if (changes.int2IntEntrySet().stream().allMatch(entry -> entry.getIntKey() == entry.getIntValue())) return this;
        var result =
                new PalettedSection(size, minimumBits, maximumLocalBits, registrySize, isGlobal() ? 0 : palette[0]);
        for (int i = 0; i < size; i++) result.getAndSet(i, changes.get(get(i)));
        return result;
    }

    /** The value at every index of a single-entry local palette; -1 for any other section. */
    public int singleValue() {
        return bits == 0 && !isGlobal() && paletteSize > 0 ? palette[0] : -1;
    }

    /**
     * The value at every index of this biome section in an array no caller may write: {@link CachedChunk#uniformBiomes}'s
     * for a single-entry palette, else for 64 cells the {@link SectionStore}'s array of exactly these values, both shared
     * between threads, and for a cell per block an array of its own. Fails as reading every index in order fails.
     */
    @ApiStatus.Internal
    public int[] sharedValues() {
        if (minimumBits != 1) throw new IllegalStateException("Only a biome section shares its values");
        int single = singleValue();
        if (single >= 0) return CachedChunk.uniformBiomes(single, size);
        return size == 64 ? SectionStore.values(this, valuesFingerprint()) : values();
    }

    /** A hash of the storage; sections holding the same values may still differ in it. */
    long valuesFingerprint() {
        long hash = SectionStore.mix(bits | (isGlobal() ? 1L << 8 : 0) | (long) paletteSize << 16);
        if (!isGlobal()) for (int i = 0; i < paletteSize; i++) hash = SectionStore.mix(hash ^ palette[i]);
        for (long word : words) hash = SectionStore.mix(hash ^ word);
        return hash;
    }

    /** Whether the value at every index equals {@code values}', reading indices in order until one differs. */
    boolean holdsValues(int[] values) {
        for (int i = 0; i < size; i++) if (get(i) != values[i]) return false;
        return true;
    }

    /** A new array of the value at every index, read in order. */
    int[] values() {
        int[] values = new int[size];
        for (int i = 0; i < size; i++) values[i] = get(i);
        return values;
    }

    /** False for a global palette, whose entries are only known after reading every index. */
    public boolean localPaletteWithin(int limit) {
        if (isGlobal()) return false;
        for (int i = 0; i < paletteSize; i++) if (palette[i] < 0 || palette[i] >= limit) return false;
        return true;
    }

    public boolean maybeHas(IntPredicate predicate) {
        if (isGlobal()) return true;
        for (int i = 0; i < paletteSize; i++) if (predicate.test(palette[i])) return true;
        return false;
    }

    @FunctionalInterface
    public interface CountConsumer {
        void accept(int state, int count);
    }

    public void forEachCount(CountConsumer consumer) {
        if (paletteSize == 1) {
            consumer.accept(palette[0], size);
            return;
        }
        var counts = new Int2IntOpenHashMap();
        for (int i = 0; i < size; i++) counts.addTo(codeAt(i), 1);
        counts.int2IntEntrySet().forEach(entry -> {
            int code = entry.getIntKey();
            if (code >= (isGlobal() ? registrySize : paletteSize))
                throw new IllegalStateException("Missing section palette entry " + code);
            consumer.accept(isGlobal() ? code : palette[code], entry.getIntValue());
        });
    }

    /**
     * As {@link #forEachCount}, in palette order, when the palette is local with every entry in [0, {@code limit})
     * and every stored code has an entry; any other section takes {@link #forEachCount} itself.
     */
    public void forEachCountWithin(int limit, CountConsumer consumer) {
        int perWord = bits == 0 ? 0 : 64 / bits;
        if (paletteSize == 1
                || bits == 0
                || !localPaletteWithin(limit)
                || wordCount() != (size + perWord - 1) / perWord) {
            forEachCount(consumer);
            return;
        }
        int[] counts = new int[1 << bits];
        long mask = (1L << bits) - 1;
        int index = 0;
        long[] plain = plainWords();
        for (int i = 0, length = wordCount(); i < length; i++) {
            long word = plain[i];
            for (int shift = 0; shift < perWord * bits && index < size; shift += bits, index++)
                counts[(int) (word >>> shift & mask)]++;
        }
        int entries = Math.min(paletteSize, counts.length);
        for (int code = entries; code < counts.length; code++) {
            if (counts[code] != 0) {
                forEachCount(consumer);
                return;
            }
        }
        for (int code = 0; code < entries; code++) if (counts[code] != 0) consumer.accept(palette[code], counts[code]);
    }

    /**
     * The sum of {@code weightByState} over every stored state, when the palette is local with every entry inside the
     * table, every stored code has an entry and every weight is in [0, 2^38); -1 for any other section.
     */
    public long weightSumWithin(long[] weightByState) {
        int perWord = bits == 0 ? 0 : 64 / bits;
        if (paletteSize == 1
                || bits == 0
                || !localPaletteWithin(weightByState.length)
                || wordCount() != (size + perWord - 1) / perWord) return -1;
        long[] weights = codeWeights(1 << bits);
        for (int code = 0, entries = Math.min(paletteSize, 1 << bits); code < entries; code++) {
            long weight = weightByState[palette[code]];
            if (weight < 0 || weight >= ABSENT_CODE_WEIGHT / 4096) return -1;
            weights[code] = weight;
        }
        long sum;
        long[] plain = plainWords();
        int length = wordCount();
        if (size != length * perWord) sum = packedSum(plain, length, weights, perWord);
        else if (bits == 4) sum = nibbleSum(plain, length, weights);
        else if (bits == 8) sum = byteSum(plain, length, weights);
        else sum = packedSum(plain, length, weights, perWord);
        return sum >= ABSENT_CODE_WEIGHT ? -1 : sum;
    }

    /** This thread's code weight table, its first {@code codes} entries absent; only the calling method reads it. */
    private static long[] codeWeights(int codes) {
        WeakReference<long[]> reference = CODE_WEIGHTS.get();
        long[] weights = reference == null ? null : reference.get();
        if (codes > SCRATCH_CODES) weights = new long[codes];
        else if (weights == null) {
            weights = new long[SCRATCH_CODES];
            CODE_WEIGHTS.set(new WeakReference<>(weights));
        }
        Arrays.fill(weights, 0, codes, ABSENT_CODE_WEIGHT);
        return weights;
    }

    private static long nibbleSum(long[] words, int length, long[] weights) {
        long even = 0, odd = 0;
        for (int i = 0; i < length; i++) {
            long word = words[i];
            for (int shift = 0; shift < 64; shift += 8) {
                even += weights[(int) (word >>> shift) & 15];
                odd += weights[(int) (word >>> (shift + 4)) & 15];
            }
        }
        return even + odd;
    }

    private static long byteSum(long[] words, int length, long[] weights) {
        long even = 0, odd = 0;
        for (int i = 0; i < length; i++) {
            long word = words[i];
            for (int shift = 0; shift < 64; shift += 16) {
                even += weights[(int) (word >>> shift) & 255];
                odd += weights[(int) (word >>> (shift + 8)) & 255];
            }
        }
        return even + odd;
    }

    private long packedSum(long[] words, int length, long[] weights, int perWord) {
        long mask = (1L << bits) - 1, sum = 0;
        int full = size / perWord;
        for (int index = 0; index < full; index++) {
            long word = words[index];
            for (int slot = 0; slot < perWord; slot++, word >>>= bits) sum += weights[(int) (word & mask)];
        }
        if (full < length) {
            long word = words[full];
            for (int slot = full * perWord; slot < size; slot++, word >>>= bits) sum += weights[(int) (word & mask)];
        }
        return sum;
    }

    boolean isUniform() {
        if (bits == 0) return true;
        if (packed) return PackedCells.uniform(words);
        int first = codeAt(0), perWord = 64 / bits, full = size / perWord;
        if (words.length != (size + perWord - 1) / perWord) {
            for (int i = 1; i < size; i++) if (codeAt(i) != first) return false;
            return true;
        }
        long pattern = 0;
        for (int slot = 0; slot < perWord; slot++) pattern |= (long) first << (slot * bits);
        long used = perWord * bits == 64 ? -1L : (1L << (perWord * bits)) - 1;
        for (int index = 0; index < full; index++) if ((words[index] & used) != pattern) return false;
        if (full == words.length) return true;
        long tail = (1L << ((size - full * perWord) * bits)) - 1;
        return (words[full] & tail) == (pattern & tail);
    }

    int contentHash() {
        int hash = 31 * (31 + bits) + size;
        hash = 31 * hash + wordsHash(plainWords(), wordCount());
        hash = 31 * hash + (isGlobal() ? 3 : bits == 0 ? 0 : bits <= 4 ? 1 : 2);
        if (!isGlobal()) {
            hash = 31 * hash + paletteSize;
            for (int i = 0; i < paletteSize; i++) hash = 31 * hash + palette[i];
        }
        return hash;
    }

    static int wordsHash(long[] words) {
        return wordsHash(words, words.length);
    }

    /** {@link Arrays#hashCode(long[])} of the first {@code length} words, in four independent lanes of 31^4 steps. */
    private static int wordsHash(long[] words, int length) {
        int lane0 = 0, lane1 = 0, lane2 = 0, lane3 = 1;
        int full = length & ~3;
        for (int i = 0; i < full; i += 4) {
            lane0 = 923521 * lane0 + Long.hashCode(words[i]);
            lane1 = 923521 * lane1 + Long.hashCode(words[i + 1]);
            lane2 = 923521 * lane2 + Long.hashCode(words[i + 2]);
            lane3 = 923521 * lane3 + Long.hashCode(words[i + 3]);
        }
        int hash = 31 * (31 * (31 * lane0 + lane1) + lane2) + lane3;
        for (int i = full; i < length; i++) hash = 31 * hash + Long.hashCode(words[i]);
        return hash;
    }

    /**
     * Whether the block container at the reader index, read as {@link #read} then remapped by {@code mapper} into
     * {@code targetRegistrySize} IDs, would equal this local section in every field; the reader index is then past the
     * container, and otherwise unchanged. A container that read would reject never matches.
     *
     * <p>{@code copiedAt} is the reader index of the words this thread's scratch holds from an earlier call on the same
     * container, or {@link #NO_WORD_COPY}; the result is {@link #MATCHED}, or the value to pass to the next such call.
     */
    int skipIfEncodes(
            ByteBuf input,
            boolean lengthPrefixed,
            int sourceRegistrySize,
            IntUnaryOperator mapper,
            int targetRegistrySize,
            int copiedAt) {
        return skipIfEncodes(
                input, 4096, 4, 8, lengthPrefixed, sourceRegistrySize, mapper, targetRegistrySize, copiedAt);
    }

    int skipIfEncodesBiome(
            ByteBuf input,
            int expectedSize,
            int expectedMaximumLocalBits,
            boolean lengthPrefixed,
            int sourceRegistrySize,
            IntUnaryOperator mapper,
            int targetRegistrySize,
            int copiedAt) {
        return skipIfEncodes(
                input,
                expectedSize,
                1,
                expectedMaximumLocalBits,
                lengthPrefixed,
                sourceRegistrySize,
                mapper,
                targetRegistrySize,
                copiedAt);
    }

    private int skipIfEncodes(
            ByteBuf input,
            int expectedSize,
            int expectedMinimumBits,
            int expectedMaximumLocalBits,
            boolean lengthPrefixed,
            int sourceRegistrySize,
            IntUnaryOperator mapper,
            int targetRegistrySize,
            int copiedAt) {
        int start = input.readerIndex();
        int result = NO_WORD_COPY;
        try {
            result = encodedAt(
                    input,
                    expectedSize,
                    expectedMinimumBits,
                    expectedMaximumLocalBits,
                    lengthPrefixed,
                    sourceRegistrySize,
                    mapper,
                    targetRegistrySize,
                    copiedAt);
            if (result == MATCHED) return MATCHED;
        } catch (RuntimeException rejected) {
            // The full read that follows raises the same failure from the same reader index.
        }
        input.readerIndex(start);
        return result;
    }

    private int encodedAt(
            ByteBuf input,
            int expectedSize,
            int expectedMinimumBits,
            int expectedMaximumLocalBits,
            boolean lengthPrefixed,
            int sourceRegistrySize,
            IntUnaryOperator mapper,
            int targetRegistrySize,
            int copiedAt) {
        if (size != expectedSize
                || minimumBits != expectedMinimumBits
                || maximumLocalBits != expectedMaximumLocalBits
                || registrySize != targetRegistrySize
                || isGlobal()
                || bits == 0
                || paletteSize == 0) return copiedAt;
        int wireBits = input.readByte();
        if (wireBits < 1 || wireBits > maximumLocalBits || Math.max(minimumBits, wireBits) != bits) return copiedAt;
        int capacity = 1 << bits;
        int entries = Wire.readLength(input, bits <= 4 ? capacity : input.readableBytes());
        if (entries != paletteSize || (packed ? capacity : palette.length) != Math.max(capacity, entries))
            return copiedAt;
        for (int i = 0; i < entries; i++) {
            int id = Wire.readVarInt(input);
            if (id < 0 || id >= sourceRegistrySize) return copiedAt;
            int mapped = mapper.applyAsInt(id);
            if (mapped != palette[i] || mapped < 0 || mapped >= targetRegistrySize) return copiedAt;
        }
        int perWord = 64 / bits, length = (size + perWord - 1) / perWord;
        if (wordCount() != length) return copiedAt;
        if (lengthPrefixed && Wire.readLength(input, input.readableBytes() / Long.BYTES) != length) return copiedAt;
        int bytes = length * Long.BYTES;
        if (input.readableBytes() < bytes) return copiedAt;
        long[] words = plainWords();
        int index = input.readerIndex();
        int held = copiedAt;
        byte[] array = input.hasArray() ? input.array() : index == copiedAt ? heldBytes() : null;
        if (array == null && !input.hasArray()) {
            array = copiedBytes(input, index, bytes);
            if (array != null) held = index;
        }
        if (array == null) {
            for (int i = 0; i < length; i++) if (input.getLong(index + i * Long.BYTES) != words[i]) return held;
        } else {
            int offset = input.hasArray() ? input.arrayOffset() + index : 0;
            for (int i = 0; i < length; i++)
                if ((long) BIG_ENDIAN_LONGS.get(array, offset + i * Long.BYTES) != words[i]) return held;
        }
        input.skipBytes(bytes);
        return MATCHED;
    }

    /**
     * The canonical wire fingerprint of this block section, matching {@link SectionStore#fingerprint} for any wire
     * container encoding its exact palette and words; {@link SectionStore#NOT_STORED} otherwise.
     */
    long wireFingerprint() {
        if (size != 4096
                || minimumBits != 4
                || maximumLocalBits != 8
                || isGlobal()
                || bits == 0
                || paletteSize == 0
                || paletteSize > 1 << bits
                || wordCount() != (size + 64 / bits - 1) / (64 / bits)) return SectionStore.NOT_STORED;
        return SectionStore.sectionFingerprint(size, bits, palette, paletteSize, plainWords(), wordCount());
    }

    boolean sameContents(PalettedSection other) {
        return bits == other.bits
                && isGlobal() == other.isGlobal()
                && sameWords(other)
                && (isGlobal()
                        || paletteSize == other.paletteSize
                                && Arrays.equals(palette, 0, paletteSize, other.palette, 0, other.paletteSize));
    }
}
