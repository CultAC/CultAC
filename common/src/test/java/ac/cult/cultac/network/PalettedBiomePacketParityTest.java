package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.events.packets.worldreader.PacketWorldReaderTwentySix;
import ac.cult.cultac.network.codec.ModelRegistryNamesState;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.SectionSnapshot;
import ac.cult.cultac.network.packet.WorldPackets;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedChunk;
import ac.cult.cultac.utils.latency.PalettedSection;
import ac.cult.cultac.utils.latency.SectionStore;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

class PalettedBiomePacketParityTest {
    private static final int BIOMES = ModelRegistryNamesState.defaults().size("minecraft:worldgen/biome");
    private static final int SECTIONS = 24;

    @Test
    @SuppressWarnings("unchecked")
    void handleMapChunkAndHandleBiomesPreserveExactValuesForRawAndDecodedPaths() throws Exception {
        SectionStore.clear();
        var random = new SplittableRandom(0xC407L);
        byte[][] initialBiomeWires = biomeSectionWires(random);
        byte[][] updatedBiomeWires = biomeSectionWires(random);
        int[][] expectedInitial = expand(initialBiomeWires);
        int[][] expectedUpdated = expand(updatedBiomeWires);

        for (boolean decoded : new boolean[] {false, true}) {
            try (var services = new RecordConsumerServices();
                    var fixture = new RecordReceiveFixture(ProtocolVersion.MODEL, true)) {
                var player = fixture.player;
                var dimension = player.getWorldRegistries().dimension("minecraft:overworld");
                player.compensatedWorld.setLastClientboundDimension("minecraft:overworld", dimension.dimension());
                player.compensatedWorld.setDimension("minecraft:overworld", dimension);

                var reader = new PacketWorldReaderTwentySix();
                WorldPackets.Chunk chunkPacket = buildChunkPacket(3, -2, initialBiomeWires, decoded);
                var chunkType = (PacketType<WorldPackets.Chunk>)
                        fixture.registrar.runtime().typeForKey("clientbound.level_chunk_with_light");
                var chunkEvent = new PacketSendEvent<>(fixture.user, ConnectionPhase.PLAY, chunkType, chunkPacket, false);
                reader.handleMapChunk(player, chunkEvent, chunkPacket);
                chunkEvent.tasksAfter().forEach(Runnable::run);
                ackAll(fixture);

                var cached = player.compensatedWorld.getChunk(3, -2);
                assertNotNull(cached);
                assertTrue(cached.holdsBlockBiomes());
                assertChunkMatches(expectedInitial, cached);

                WorldPackets.ChunkBiomes biomesPacket = buildBiomesPacket(3, -2, updatedBiomeWires, decoded);
                var biomesType = (PacketType<WorldPackets.ChunkBiomes>)
                        fixture.registrar.runtime().typeForKey("clientbound.chunks_biomes");
                var biomesEvent =
                        new PacketSendEvent<>(fixture.user, ConnectionPhase.PLAY, biomesType, biomesPacket, false);
                reader.handleBiomes(player, biomesEvent, biomesPacket);
                biomesEvent.tasksAfter().forEach(Runnable::run);
                ackAll(fixture);

                assertChunkMatches(expectedUpdated, cached);
            }
        }
        assertTrue(SectionStore.biomeHitCounter.sum() > 0, "repeat chunk and biome packets share stored entries");
    }

    @Test
    @SuppressWarnings("unchecked")
    void handleMapChunkAndHandleBiomesRejectInvalidBiomeCodesImmediately() throws Exception {
        byte[][] badWires = biomeSectionWires(new SplittableRandom(0xBADB10L));
        badWires[5] = invalidBiomeWire();

        for (boolean decoded : new boolean[] {false, true}) {
            try (var services = new RecordConsumerServices();
                    var fixture = new RecordReceiveFixture(ProtocolVersion.MODEL, true)) {
                var player = fixture.player;
                var dimension = player.getWorldRegistries().dimension("minecraft:overworld");
                player.compensatedWorld.setLastClientboundDimension("minecraft:overworld", dimension.dimension());
                player.compensatedWorld.setDimension("minecraft:overworld", dimension);

                var reader = new PacketWorldReaderTwentySix();
                WorldPackets.Chunk chunkPacket = buildChunkPacket(1, 1, badWires, decoded);
                var chunkType = (PacketType<WorldPackets.Chunk>)
                        fixture.registrar.runtime().typeForKey("clientbound.level_chunk_with_light");
                var chunkEvent = new PacketSendEvent<>(fixture.user, ConnectionPhase.PLAY, chunkType, chunkPacket, false);
                var chunkError = assertThrows(
                        IllegalStateException.class, () -> reader.handleMapChunk(player, chunkEvent, chunkPacket));
                assertEquals("Missing section palette entry 3", chunkError.getMessage());

                WorldPackets.ChunkBiomes biomesPacket = buildBiomesPacket(1, 1, badWires, decoded);
                var biomesType = (PacketType<WorldPackets.ChunkBiomes>)
                        fixture.registrar.runtime().typeForKey("clientbound.chunks_biomes");
                var biomesEvent =
                        new PacketSendEvent<>(fixture.user, ConnectionPhase.PLAY, biomesType, biomesPacket, false);
                var biomesError = assertThrows(
                        IllegalStateException.class, () -> reader.handleBiomes(player, biomesEvent, biomesPacket));
                assertEquals("Missing section palette entry 3", biomesError.getMessage());
            }
        }
    }

    private static void assertChunkMatches(int[][] expected, CachedChunk cached) {
        for (int s = 0; s < expected.length; s++) {
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        assertEquals(expected[s][(y << 8) | (z << 4) | x], cached.blockBiomeAt(s, x, y, z));
                    }
                }
            }
            for (int qy = 0; qy < 4; qy++) {
                for (int qz = 0; qz < 4; qz++) {
                    for (int qx = 0; qx < 4; qx++) {
                        assertEquals(
                                expected[s][(qy << 10) | (qz << 6) | (qx << 2)],
                                cached.biomeAt(s, qx, qy, qz));
                    }
                }
            }
        }
    }

    private static void ackAll(RecordReceiveFixture fixture) {
        var player = fixture.player;
        for (int id = player.lastTransactionReceived.get() + 1; id <= player.lastTransactionSent.get(); id++) {
            player.lastTransactionReceived.set(id);
            player.latencyUtils.handleNettySyncTransaction(id);
        }
    }

    private static WorldPackets.Chunk buildChunkPacket(int x, int z, byte[][] biomeWires, boolean decoded) {
        ByteBuf raw = Unpooled.buffer();
        try {
            for (byte[] biomeWire : biomeWires) {
                raw.writeShort(0);
                raw.writeShort(0);
                raw.writeByte(0);
                Wire.writeVarInt(raw, 0);
                raw.writeBytes(biomeWire);
            }
            byte[] bytes = ByteBufUtil.getBytes(raw);
            if (!decoded) {
                return new WorldPackets.Chunk(x, z, ByteBuffer.wrap(bytes), List.of(), List.of(), null);
            }
            var snapshots = new ArrayList<SectionSnapshot>(biomeWires.length);
            ByteBuf input = Unpooled.wrappedBuffer(bytes);
            try {
                for (int i = 0; i < biomeWires.length; i++) {
                    snapshots.add(SectionSnapshot.read(
                            input,
                            ProtocolVersion.MODEL,
                            100,
                            100,
                            BIOMES,
                            BIOMES,
                            IntUnaryOperator.identity(),
                            IntUnaryOperator.identity()));
                }
            } finally {
                input.release();
            }
            return new WorldPackets.Chunk(x, z, null, List.of(), List.of(), null, snapshots);
        } finally {
            raw.release();
        }
    }

    private static WorldPackets.ChunkBiomes buildBiomesPacket(int x, int z, byte[][] biomeWires, boolean decoded) {
        ByteBuf raw = Unpooled.buffer();
        try {
            for (byte[] biomeWire : biomeWires) raw.writeBytes(biomeWire);
            byte[] bytes = ByteBufUtil.getBytes(raw);
            if (!decoded) {
                return new WorldPackets.ChunkBiomes(
                        List.of(new WorldPackets.BiomeChunk(x, z, ByteBuffer.wrap(bytes))));
            }
            var snapshots = new ArrayList<SectionSnapshot>(biomeWires.length);
            ByteBuf input = Unpooled.wrappedBuffer(bytes);
            try {
                for (int i = 0; i < biomeWires.length; i++) {
                    snapshots.add(SectionSnapshot.readBiomes(
                            input, ProtocolVersion.MODEL, BIOMES, BIOMES, IntUnaryOperator.identity()));
                }
            } finally {
                input.release();
            }
            return new WorldPackets.ChunkBiomes(List.of(new WorldPackets.BiomeChunk(x, z, null, snapshots)));
        } finally {
            raw.release();
        }
    }

    private static byte[][] biomeSectionWires(SplittableRandom random) {
        byte[][] wires = new byte[SECTIONS][];
        for (int s = 0; s < SECTIONS; s++) {
            int kind = s % 4;
            if (kind == 0) {
                ByteBuf out = Unpooled.buffer();
                out.writeByte(0);
                Wire.writeVarInt(out, random.nextInt(BIOMES));
                wires[s] = drained(out);
            } else if (kind == 1 || kind == 2) {
                int bits = kind == 1 ? 2 : 4;
                int entries = Math.min(1 << bits, BIOMES);
                ByteBuf out = Unpooled.buffer();
                out.writeByte(bits);
                Wire.writeVarInt(out, entries);
                for (int i = 0; i < entries; i++) Wire.writeVarInt(out, (i * 5 + s) % BIOMES);
                int perWord = 64 / bits;
                int words = (4096 + perWord - 1) / perWord;
                for (int w = 0, idx = 0; w < words; w++) {
                    long packed = 0;
                    for (int slot = 0; slot < perWord && idx < 4096; slot++, idx++) {
                        packed |= (long) random.nextInt(entries) << (slot * bits);
                    }
                    out.writeLong(packed);
                }
                wires[s] = drained(out);
            } else {
                int bits = 32 - Integer.numberOfLeadingZeros(BIOMES - 1);
                ByteBuf out = Unpooled.buffer();
                out.writeByte(9);
                int perWord = 64 / bits;
                int words = (4096 + perWord - 1) / perWord;
                for (int w = 0, idx = 0; w < words; w++) {
                    long packed = 0;
                    for (int slot = 0; slot < perWord && idx < 4096; slot++, idx++) {
                        packed |= (long) random.nextInt(BIOMES) << (slot * bits);
                    }
                    out.writeLong(packed);
                }
                wires[s] = drained(out);
            }
        }
        return wires;
    }

    private static byte[] invalidBiomeWire() {
        ByteBuf out = Unpooled.buffer();
        out.writeByte(2);
        Wire.writeVarInt(out, 3);
        for (int i = 0; i < 3; i++) Wire.writeVarInt(out, i);
        for (int w = 0; w < 128; w++) out.writeLong(w == 10 ? 3L : 0L);
        return drained(out);
    }

    private static int[][] expand(byte[][] wires) {
        int[][] expanded = new int[wires.length][];
        for (int i = 0; i < wires.length; i++) {
            ByteBuf buf = Unpooled.wrappedBuffer(wires[i]);
            try {
                expanded[i] = PalettedSection.readBiomes(buf, BIOMES);
            } finally {
                buf.release();
            }
        }
        return expanded;
    }

    private static byte[] drained(ByteBuf out) {
        try {
            return ByteBufUtil.getBytes(out);
        } finally {
            out.release();
        }
    }
}
