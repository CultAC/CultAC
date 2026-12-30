package ac.cult.cultac.cloud.capture;

import ac.cult.cultac.cloud.wire.IntakeWire;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import ac.cult.cultac.protocol.wire.NbtSkipper;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.latency.PalettedSection;
import io.netty.buffer.ByteBuf;
import java.util.function.IntSupplier;
import java.util.zip.CRC32C;

/**
 * Capture extension 1's {@code chunk_header} bodies, read in place from a clientbound {@code level_chunk_with_light} or
 * {@code forget_level_chunk} in the client's protocol. Only touched on the player's event loop.
 */
public final class ChunkHeaders {
    /** Sections one header holds at most: a dimension is at most 4064 blocks high. */
    static final int MAX_SECTIONS = 256;

    private static final int MAX_NBT_DEPTH = 512;

    private final ProtocolVersion version;
    /** The protocol's block-state count, read at the first chunk; -1 until then. */
    private int blockStates;

    private final IntSupplier biomes;
    private final CRC32C crc = new CRC32C();
    private final int[] nonAir = new int[MAX_SECTIONS];
    private final int[] fluid = new int[MAX_SECTIONS];
    private final int[] hash = new int[MAX_SECTIONS];
    private byte[] crcScratch;

    /**
     * The headers of client protocol {@code protocol}, its block states counted from the protocol's own registry.
     * {@code biomes} reads the size of the biome registry the client was sent, needed only for a global biome palette.
     */
    public ChunkHeaders(int protocol, IntSupplier biomes) {
        this.version = ProtocolVersion.of(protocol);
        this.blockStates = -1;
        this.biomes = biomes;
    }

    /**
     * The body of the packet in {@code packet}'s readable bytes, its id first, a forget when {@code forget}; null when it
     * does not read. {@code packet}'s indices and bytes are left as they are.
     */
    public byte[] read(ByteBuf packet, boolean forget) {
        ByteBuf input = packet.duplicate();
        try {
            Wire.readVarInt(input);
            if (forget) {
                long packed = input.readLong();
                return IntakeWire.chunkHeader((int) packed, (int) (packed >>> 32), true, 0, nonAir, fluid, hash);
            }
            int x = input.readInt();
            int z = input.readInt();
            skipHeightmaps(input);
            int size = Wire.readLength(input, input.readableBytes());
            ByteBuf data = input.slice(input.readerIndex(), size);
            if (blockStates < 0)
                blockStates = ModelRegistryData.load(version).blockStates().size();
            boolean fluids = version.atLeast(ProtocolVersion.V26_1);
            int biomeStates = -1;
            int count = 0;
            while (data.isReadable()) {
                if (count == MAX_SECTIONS) return null;
                nonAir[count] = data.readUnsignedShort();
                fluid[count] = fluids ? data.readUnsignedShort() : 0;
                int start = data.readerIndex();
                PalettedSection.skipBlocks(data, version, blockStates);
                hash[count] = crc(data, start, data.readerIndex() - start);
                if (biomeStates < 0) biomeStates = biomeStates();
                PalettedSection.skipBiomes(data, version, biomeStates);
                count++;
            }
            return IntakeWire.chunkHeader(x, z, false, count, nonAir, fluid, hash);
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    private void skipHeightmaps(ByteBuf input) {
        if (!version.atLeast(ProtocolVersion.V1_21_5)) {
            NbtSkipper.skip(input, MAX_NBT_DEPTH);
            return;
        }
        int count = Wire.readLength(input, input.readableBytes());
        for (int i = 0; i < count; i++) {
            Wire.readVarInt(input);
            int longs = Wire.readLength(input, input.readableBytes() / Long.BYTES);
            input.skipBytes(longs * Long.BYTES);
        }
    }

    /** The biome registry's size, 0 when unknown, which only a global biome palette needs. */
    private int biomeStates() {
        try {
            return biomes.getAsInt();
        } catch (RuntimeException unknown) {
            return 0;
        }
    }

    private int crc(ByteBuf data, int start, int length) {
        crc.reset();
        if (data.hasArray()) {
            crc.update(data.array(), data.arrayOffset() + start, length);
        } else {
            byte[] scratch = crcScratch;
            if (scratch == null) crcScratch = scratch = new byte[4096];
            int remaining = length;
            int pos = start;
            while (remaining > 0) {
                int chunk = Math.min(remaining, scratch.length);
                data.getBytes(pos, scratch, 0, chunk);
                crc.update(scratch, 0, chunk);
                pos += chunk;
                remaining -= chunk;
            }
        }
        return (int) crc.getValue();
    }
}
