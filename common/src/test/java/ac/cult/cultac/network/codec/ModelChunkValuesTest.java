package ac.cult.cultac.network.codec;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;

import ac.cult.cultac.network.packet.WorldPackets;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.latency.CompensatedWorld.ClientboundDimensionData;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

/**
 * A model wire chunk read keeps its heightmap words and block entity list without copying them; the chunk equals the one
 * the copying constructor makes from the same values.
 */
class ModelChunkValuesTest {
    private static final String TICKER = "minecraft:potent_sulfur";

    @Test
    void aReadChunkEqualsTheCopiedOne() {
        var names = ModelRegistryNamesState.defaults();
        List<List<String>> columns = List.of(
                List.of(),
                List.of("minecraft:chest"),
                List.of(TICKER),
                List.of(TICKER, "minecraft:chest", TICKER, "minecraft:furnace"));
        var random = new SplittableRandom(7);
        for (var types : columns) {
            int x = random.nextInt(-100, 100), z = random.nextInt(-100, 100);
            long[] heights = random.longs(37).toArray();
            byte[] sections = new byte[1 + random.nextInt(64)];
            random.nextBytes(sections);
            var positions = new ArrayList<BlockPos>();
            ByteBuf body = Unpooled.buffer();
            try {
                body.writeInt(x);
                body.writeInt(z);
                Wire.writeVarInt(body, 1);
                Wire.writeVarInt(body, 4);
                Wire.writeVarInt(body, heights.length);
                for (long word : heights) body.writeLong(word);
                Wire.writeVarInt(body, sections.length);
                body.writeBytes(sections);
                Wire.writeVarInt(body, types.size());
                for (String type : types) {
                    int xz = random.nextInt(256), y = random.nextInt(-64, 320);
                    positions.add(new BlockPos((x << 4) + (xz >> 4), y, (z << 4) + (xz & 15)));
                    body.writeByte(xz);
                    body.writeShort(y);
                    Wire.writeVarInt(body, names.id("minecraft:block_entity_type", type));
                    body.writeByte(10);
                    body.writeByte(0);
                }
                for (int i = 0; i < 6; i++) body.writeByte(0);

                var read = ModelWorldValues.chunk(body, names, (ClientboundDimensionData) null);
                assertEquals(0, body.readableBytes());

                var tickers = new ArrayList<BlockPos>();
                var entities = new ArrayList<WorldPackets.BlockEntityUpdate>();
                for (int i = 0; i < types.size(); i++) {
                    if (types.get(i).equals(TICKER)) tickers.add(positions.get(i));
                    entities.add(read.blockEntities().get(i));
                }
                var copied = new WorldPackets.Chunk(x, z, ByteBuffer.wrap(sections), tickers, entities, heights);

                assertEquals(copied.x(), read.x());
                assertEquals(copied.z(), read.z());
                assertEquals(copied.sections(), read.sections());
                assertEquals(copied.tickerCandidates(), read.tickerCandidates());
                assertEquals(copied.blockEntities(), read.blockEntities());
                for (int i = 0; i < types.size(); i++) {
                    assertEquals(positions.get(i), read.blockEntities().get(i).position());
                    assertEquals(types.get(i), read.blockEntities().get(i).type());
                }
                assertNull(read.decodedSections());
                assertArrayEquals(heights, read.motionBlockingValues());
                assertArrayEquals(copied.motionBlockingValues(), read.motionBlockingValues());
                assertNotSame(heights, copied.motionBlockingValues());
                assertEquals(
                        copied,
                        new WorldPackets.Chunk(
                                read.x(),
                                read.z(),
                                read.sections(),
                                read.tickerCandidates(),
                                read.blockEntities(),
                                copied.motionBlockingValues(),
                                read.decodedSections()));
            } finally {
                body.release();
            }
        }
    }
}
