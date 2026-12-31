package ac.cult.cultac.cloud.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.cloud.intake.v3.ChunkHeader;
import ac.cult.cultac.cloud.intake.v3.SectionSummary;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedSection;
import com.google.protobuf.InvalidProtocolBufferException;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.zip.CRC32C;
import org.junit.jupiter.api.Test;

class ChunkHeadersTest {
    private static final int LEVEL_CHUNK = 44;
    private static final int FORGET = 37;

    @Test
    void aProtocol777ChunkGivesEachSectionsCountsAndBlockStateHash() throws InvalidProtocolBufferException {
        SyntheticTerrain terrain = new SyntheticTerrain();
        int x = 0;
        while (!holdsFluid(terrain.sections(x, -2))) assertTrue(++x < 256, "no column holds water");
        byte[] packet = terrain.levelChunk(LEVEL_CHUNK, x, -2);
        ByteBuf buffer = Unpooled.wrappedBuffer(packet);

        ChunkHeader header = ChunkHeader.parseFrom(new ChunkHeaders(777, () -> 64).read(buffer, false));

        assertEquals(x, header.getX());
        assertEquals(-2, header.getZ());
        assertFalse(header.getForget());
        CachedSection[] sections = terrain.sections(x, -2);
        assertEquals(sections.length, header.getSectionsCount());
        for (int i = 0; i < sections.length; i++) {
            SectionSummary summary = header.getSections(i);
            assertEquals(SyntheticTerrain.count(sections[i], false), summary.getNonAir(), "section " + i);
            assertEquals(SyntheticTerrain.count(sections[i], true), summary.getFluid(), "section " + i);
            assertEquals(crc(SectionBytes.of(sections[i])), summary.getStatesHash(), "section " + i);
        }
        assertEquals(0, buffer.readerIndex());
        assertEquals(packet.length, buffer.writerIndex());
    }

    @Test
    void aProtocol774ChunkHasNoFluidCounts() throws InvalidProtocolBufferException {
        Writer uniform = new Writer();
        uniform.u8(0);
        uniform.varInt(1);
        Writer mixed = new Writer();
        mixed.u8(4);
        mixed.varInt(2);
        mixed.varInt(0);
        mixed.varInt(1);
        for (int i = 0; i < 256; i++) mixed.int64(0x1111_0000_0000_1111L * (i + 1));
        Writer data = new Writer();
        data.int16(4096);
        data.bytes(uniform.toByteArray());
        data.u8(0);
        data.varInt(0);
        data.int16(1234);
        data.bytes(mixed.toByteArray());
        data.u8(0);
        data.varInt(0);
        Writer out = new Writer();
        out.varInt(LEVEL_CHUNK);
        out.int32(-7);
        out.int32(11);
        out.varInt(1);
        out.varInt(1);
        out.varInt(2);
        out.int64(1);
        out.int64(2);
        byte[] sections = data.toByteArray();
        out.varInt(sections.length);
        out.bytes(sections);
        out.varInt(0);
        for (int i = 0; i < 6; i++) out.u8(0);
        ByteBuf direct = Unpooled.directBuffer().writeBytes(out.toByteArray());

        try {
            ChunkHeader header = ChunkHeader.parseFrom(new ChunkHeaders(774, () -> 64).read(direct, false));

            assertEquals(-7, header.getX());
            assertEquals(11, header.getZ());
            assertEquals(2, header.getSectionsCount());
            assertEquals(4096, header.getSections(0).getNonAir());
            assertEquals(1234, header.getSections(1).getNonAir());
            assertEquals(0, header.getSections(1).getFluid());
            assertEquals(crc(uniform.toByteArray()), header.getSections(0).getStatesHash());
            assertEquals(crc(mixed.toByteArray()), header.getSections(1).getStatesHash());
        } finally {
            direct.release();
        }
    }

    @Test
    void aForgetCarriesItsColumn() throws InvalidProtocolBufferException {
        Writer out = new Writer();
        out.varInt(FORGET);
        out.int64((long) 9 << 32 | (-4 & 0xFFFFFFFFL));

        ChunkHeader header = ChunkHeader.parseFrom(
                new ChunkHeaders(777, () -> 64).read(Unpooled.wrappedBuffer(out.toByteArray()), true));

        assertTrue(header.getForget());
        assertEquals(-4, header.getX());
        assertEquals(9, header.getZ());
        assertEquals(0, header.getSectionsCount());
    }

    @Test
    void aChunkThatDoesNotReadGivesNone() {
        byte[] packet = new SyntheticTerrain().levelChunk(LEVEL_CHUNK, 0, 0);
        byte[] cut = Arrays.copyOf(packet, packet.length / 2);

        assertNull(new ChunkHeaders(777, () -> 64).read(Unpooled.wrappedBuffer(cut), false));
    }

    private static boolean holdsFluid(CachedSection[] sections) {
        for (CachedSection section : sections) {
            if (SyntheticTerrain.count(section, true) > 0) return true;
        }
        return false;
    }

    private static int crc(byte[] bytes) {
        CRC32C crc = new CRC32C();
        crc.update(bytes);
        return (int) crc.getValue();
    }

    private static final class Writer extends ByteArrayOutputStream {
        void u8(int value) {
            write(value);
        }

        void int16(int value) {
            write(value >>> 8);
            write(value);
        }

        void int32(int value) {
            int16(value >>> 16);
            int16(value);
        }

        void int64(long value) {
            int32((int) (value >>> 32));
            int32((int) value);
        }

        void varInt(int value) {
            while ((value & ~0x7F) != 0) {
                write(value & 0x7F | 0x80);
                value >>>= 7;
            }
            write(value);
        }

        void bytes(byte[] bytes) {
            write(bytes, 0, bytes.length);
        }
    }
}
